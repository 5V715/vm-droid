package dev.silas.vmdroid.stream

import android.os.Handler
import android.os.SystemClock
import dev.silas.vmdroid.display.SharedFramebuffer
import dev.silas.vmdroid.link.Backlog
import dev.silas.vmdroid.web.LocalNetwork
import kotlinx.coroutines.flow.StateFlow
import org.webrtc.AudioTrackSink
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.RtpParameters
import org.webrtc.RtpSender
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import java.nio.ByteBuffer

private const val MAX_BUFFERED = 8L * 1024 * 1024

/** Whether the data channel, with [buffered] bytes still to go out, takes [size] more. */
internal fun channelTakes(buffered: Long, size: Int) = buffered + size <= MAX_BUFFERED

/**
 * One WebRTC connection, from the browser's offer to [close].
 *
 * Everything runs on [handler]'s thread. libwebrtc calls back on its own threads, where nothing is done
 * but to hand the event over: by the time it is handled, the connection may be closed, and then it is
 * dropped. So no event ever touches a disposed object.
 */
internal class Connection(
    private val engine: StreamEngine,
    private val framebuffer: StateFlow<SharedFramebuffer?>,
    mic: AudioTrackSink,
    private val stopDisplay: () -> Unit,
    audio: GuestAudio,
    private val bridge: ControlBridge,
    network: LocalNetwork,
    private val handler: Handler,
    private val send: (String) -> Unit,
    private val log: (String) -> Unit,
    private val showStats: (StreamStats?) -> Unit,
    /** The connection is of no more use and wants to be closed. The text, if any, is for the browser. */
    private val onEnd: (Connection, String?) -> Unit,
) : AutoCloseable {
    // A screen, not a camera: libwebrtc then never trades sharpness for smoothness. The frames'
    // time stamps are already on its clock.
    private val source = engine.factory.createVideoSource(true, false)
    private val track = engine.factory.createVideoTrack("screen", source)
    private val sound = SoundTrack(engine, audio, mic, ::onThread, log)
    private val peer: PeerConnection = engine.factory.createPeerConnection(
        // No servers: only addresses of this phone are found, and not all of them offered, see LocalCandidates.
        PeerConnection.RTCConfiguration(emptyList()),
        Events(),
    ) ?: run {
        sound.close()
        track.dispose()
        source.dispose()
        error("libwebrtc made no connection")
    }

    private val route = RouteReport(SystemClock::elapsedRealtime, network::hiding)

    // Not read anew for each candidate: that can fail, and then the candidate would be lost.
    private val local = LocalCandidates(network::isLocal)
    private var closed = false

    /** Set by [accept], before anything that reads it. */
    private var choice = CodecChoice(VideoCodec.H264)
    private var channel: DataChannel? = null
    private var channelOpen = false
    private val micWanted = MicWanted(::onThread) { deliver(listOf(it)) }
    private val guestText = GuestText(::onThread) { deliver(ClipboardParts.forBrowser(it)) }
    private var capturer: FramebufferCapturer? = null
    private val watch = PictureWatch()
    private var stoppedBefore = false
    private val meter = StatsMeter()
    private val handedIn = HandedIn()
    private val report = StreamReport()
    private val stageMeter = StageMeter()
    private val path = StreamPath(SystemClock::elapsedRealtime, network::known)
    private val health = StreamHealth(SystemClock::elapsedRealtime)
    private val tick = Runnable { guarded { everySecond() } }
    private val retry = Runnable {
        guarded {
            watch.retrying()
            capturer?.restart()
        }
    }

    /** Candidates that came before the offer was taken in; null afterwards. */
    private var early: MutableList<IceCandidate>? = mutableListOf()
    private var candidates = 0

    private val backlog = Backlog(MAX_BACKLOG)

    @Volatile
    private var flooded = false

    fun accept(offer: String, choice: CodecChoice) = guarded {
        this.choice = choice
        // Before anything can be received. libwebrtc should then open no output at all, and still hand the browser's
        // microphone to its sink: a timer of its own asks for the sound every 10 ms instead of the speaker. That is
        // read from its code and not confirmed on a phone; docs/phone-checklist.md has the check with dumpsys.
        peer.setAudioPlayout(false)
        val codec = choice.codec.label
        engine.encoders.expect(choice.codec)
        engine.encoders.onFailure = {
            onThread {
                log("Video encoder for $codec failed")
                onEnd(this, "The phone's hardware $codec encoder failed.")
            }
        }
        val taken = Description(onSet = ::answer, failure = "The browser's offer could not be used.")
        // With an error the offer goes in as it came, so that what else is wrong with it is said first.
        val sdp = if (choice.error == null) VideoSdp.only(offer, choice.codec) else offer
        peer.setRemoteDescription(taken, SessionDescription(SessionDescription.Type.OFFER, sdp))
    }

    fun add(candidate: Signal.Candidate) = guarded {
        // Each one costs a look-up of its name and a stream of checks.
        if (candidate.candidate.isEmpty() || ++candidates > MAX_CANDIDATES) return@guarded
        val ice = IceCandidate(candidate.sdpMid, candidate.sdpMLineIndex, candidate.candidate)
        early?.add(ice) ?: peer.addIceCandidate(ice)
    }

    private fun answer() {
        early?.forEach(peer::addIceCandidate)
        early = null
        // Asked for once: asking again disposes these.
        val transceivers = peer.transceivers
        val video = transceivers.firstOrNull { it.mediaType == MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO }
            ?: return onEnd(this, "The browser asked for no picture.")
        choice.error?.let { return onEnd(this, it) }
        video.sender.setTrack(track, false)
        // Must differ from the sound's, or browsers hold the picture back to match it, see StreamIds.
        video.sender.streams = listOf(StreamIds.PICTURE)
        video.direction = RtpTransceiver.RtpTransceiverDirection.SEND_ONLY
        transceivers.firstOrNull { it.mediaType == MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO }?.let(sound::attach)
        val parameters = video.sender.parameters
        parameters.degradationPreference = RtpParameters.DegradationPreference.MAINTAIN_RESOLUTION
        if (!video.sender.setParameters(parameters)) log("libwebrtc refused to keep the resolution")
        if (!peer.setBitrate(MIN_BITRATE, START_BITRATE, MAX_BITRATE)) log("libwebrtc refused the bitrates")
        peer.createAnswer(Description(onCreated = { apply(it, video.sender) }), MediaConstraints())
    }

    /**
     * Only once the answer is applied: before, the sender has no encodings to set anything on, and
     * libwebrtc would silently keep its own maximum of 2.5 Mbit/s. [PeerConnection.setBitrate] does not
     * lift that, it only bounds the estimate of what the network can take.
     */
    private fun limit(sender: RtpSender) {
        val parameters = sender.parameters
        parameters.degradationPreference = RtpParameters.DegradationPreference.MAINTAIN_RESOLUTION
        for (encoding in parameters.encodings) {
            encoding.minBitrateBps = MIN_BITRATE
            encoding.maxBitrateBps = MAX_BITRATE
            encoding.maxFramerate = FPS
        }
        if (parameters.encodings.isEmpty() || !sender.setParameters(parameters)) {
            log("libwebrtc did not take the video's bitrate and frame rate")
        }
    }

    // The sender is handed on because asking for the transceivers again disposes it.
    private fun apply(answer: SessionDescription, sender: RtpSender) {
        if (!VideoSdp.answers(answer.description, choice.codec)) {
            log("Video codec: the answer did not match the choice")
            return onEnd(this, "This browser cannot show the phone's ${choice.codec.label} video.")
        }
        // First, because applying it starts the search for candidates, which must come later.
        send(SignalMessages.answer(local.filter(answer.description)))
        peer.setLocalDescription(Description(onSet = { applied(sender) }), answer)
    }

    private fun applied(video: RtpSender) {
        limit(video)
        sound.start()
    }

    private fun stateChanged(state: PeerConnection.PeerConnectionState) {
        log("Browser connection: ${state.name.lowercase()}")
        handler.removeCallbacks(tick)
        when (state) {
            PeerConnection.PeerConnectionState.CONNECTED -> {
                route.connected()
                health.connected()
                stageMeter.connected()
                everySecond()
            }
            PeerConnection.PeerConnectionState.FAILED, PeerConnection.PeerConnectionState.CLOSED -> {
                iceChanged(peer.iceConnectionState())
                onEnd(this, null)
            }
            else -> showStats(null)
        }
    }

    private fun iceChanged(state: PeerConnection.IceConnectionState) {
        when (state) {
            PeerConnection.IceConnectionState.CONNECTED, PeerConnection.IceConnectionState.COMPLETED -> route.iceConnected()
            PeerConnection.IceConnectionState.FAILED -> route.failed()?.let(log)
            else -> Unit
        }
    }

    /** Only while connected. */
    private fun everySecond() {
        handler.postDelayed(tick, TICK_MS)
        micWanted.retry()
        guestText.retry()
        // Not before the connection is up: the picture of a still desktop comes once, and would be lost.
        val capturer = capturer ?: FramebufferCapturer(engine.egl.eglBaseContext, source.capturerObserver, ::presenterFailed)
            .also { capturer = it }
        // The memory appears with the first start of the VM.
        if (!capturer.started) framebuffer.value?.let(capturer::start)
        val posted = capturer.posted
        if (watch.isStill(posted)) capturer.repeat()
        val offered = handedIn.perSecond(posted, SystemClock.elapsedRealtime())
        peer.getStats { all ->
            val entries = all.statsMap.mapValues { (_, entry) -> StatsEntry(entry.type, entry.members) }
            val video = all.statsMap.values.firstOrNull { it.type == "outbound-rtp" && it.members["kind"] == "video" }
            onThread {
                if (peer.connectionState() != PeerConnection.PeerConnectionState.CONNECTED) return@onThread
                report.selectedPair(entries)?.let(path::update)?.let(log)
                if (video != null) read(video.members, video.timestampUs, entries, offered)
            }
        }
    }

    private fun read(members: Map<String, Any?>, timestampUs: Double, all: Map<String, StatsEntry>, offered: Int?) {
        val stats = meter.update(members, timestampUs)
        // Read here, so that the longest read that is taken is always part of the line made with it.
        val app = AppCounts(
            atMs = SystemClock.elapsedRealtime(),
            linux = framebuffer.value?.published,
            pickedUp = capturer?.posted,
            toEncoder = capturer?.handedOn,
            reads = capturer?.takeReads(),
        )
        val sender = senderCounts(StatsEntry("outbound-rtp", members), timestampUs)
        val line = stageMeter.line(StageCounts(app, sender), engine.encoders.askedFps)
        health.update(report.reading(all, timestampUs, stats.kbps, offered).copy(stages = line)).forEach(log)
        showStats(stats)
        // One that does not fit is no loss: the next comes in a second.
        deliver(listOf(PhoneStats.message(stats)))
        (members["framesEncoded"] as? Number)?.let { watch.encoded(it.toLong()) }
    }

    /** On the presenter's thread. */
    private fun presenterFailed(problem: String) = onThread {
        // Once: a surface that works only now and then would fill the log.
        if (!stoppedBefore) log("The picture stopped: $problem")
        stoppedBefore = true
        when (watch.failed()) {
            PictureWatch.Failure.RETRY -> handler.postDelayed(retry, TICK_MS)
            PictureWatch.Failure.ALREADY_DUE -> Unit
            PictureWatch.Failure.GIVE_UP -> onEnd(this, "The phone cannot read Linux's screen.")
        }
    }

    private fun offered(offered: DataChannel) {
        if (closed || channel != null || offered.label() != "control") {
            if (!closed) offered.close()
            offered.dispose()
            return
        }
        channel = offered
        offered.registerObserver(ChannelEvents())
        // It may have opened before anyone listened.
        channelChanged()
    }

    private fun channelChanged() {
        when (channel?.state()) {
            DataChannel.State.OPEN -> if (!channelOpen) {
                channelOpen = true
                bridge.onOpen(micWanted::set, guestText::set)
                // Nothing else waits yet, so it is taken.
                choice.notice?.let { deliver(listOf(videoFallback(it))) }
            }
            // The page is gone; the connection itself would notice only seconds later.
            DataChannel.State.CLOSING, DataChannel.State.CLOSED -> onEnd(this, null)
            else -> Unit
        }
    }

    /**
     * Sends all of [messages], or nothing and returns false if too much is waiting already: libwebrtc would close
     * the channel when its own buffer is full. Without an open channel there is nobody to miss them.
     */
    private fun deliver(messages: List<ByteArray>): Boolean {
        val open = channel?.takeIf { it.state() == DataChannel.State.OPEN } ?: return true
        if (!channelTakes(open.bufferedAmount(), messages.sumOf { it.size })) return false
        for (message in messages) open.send(DataChannel.Buffer(ByteBuffer.wrap(message), true))
        return true
    }

    /** Hands [event] over to the connection's thread, which drops it if the connection is closed by then. */
    private fun onThread(event: () -> Unit) {
        handler.post { if (!closed) guarded(event) }
    }

    private fun guarded(event: () -> Unit) {
        try {
            event()
        } catch (e: RuntimeException) {
            // Only the class: the message may quote what the browser sent.
            log("Browser connection failed: ${e.javaClass.simpleName}")
            if (!closed) onEnd(this, "The connection failed.")
        } catch (e: LinkageError) {
            // A part of libwebrtc that is first used here. Its message only names what is missing.
            log("libwebrtc failed: ${e.javaClass.simpleName}: ${e.message}")
            if (!closed) onEnd(this, STREAM_NOT_STARTED)
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        route.closed()?.let(log)
        handler.removeCallbacks(tick)
        handler.removeCallbacks(retry)
        engine.encoders.onFailure = {}
        // Each on its own, so that one that fails does not keep the others alive.
        step { capturer?.close() }
        step {
            channel?.unregisterObserver()
            channel?.dispose()
        }
        step { sound.stop() }
        // Waits for callbacks that are running, and disposes the senders and transceivers too.
        step { peer.dispose() }
        step { track.dispose() }
        step { source.dispose() }
        step { sound.close() }
        step { showStats(null) }
        // The bridge first: until then a delayed change of size could switch the display on again.
        step { bridge.onClose() }
        step { stopDisplay() }
    }

    private fun step(action: () -> Unit) {
        try {
            action()
        } catch (e: RuntimeException) {
            log("Closing the browser connection: ${e.javaClass.simpleName}")
        } catch (e: LinkageError) {
            log("Closing the browser connection: ${e.javaClass.simpleName}")
        }
    }

    private inner class Description(
        private val onCreated: (SessionDescription) -> Unit = {},
        private val onSet: () -> Unit = {},
        private val failure: String = "The connection failed.",
    ) : SdpObserver {
        override fun onCreateSuccess(description: SessionDescription) = onThread { onCreated(description) }
        override fun onSetSuccess() = onThread(onSet)
        override fun onCreateFailure(error: String?) = failed()
        override fun onSetFailure(error: String?) = failed()

        // Without libwebrtc's words, which may quote the offer.
        private fun failed() = onThread {
            log("Browser connection failed: $failure")
            onEnd(this@Connection, failure)
        }
    }

    private inner class ChannelEvents : DataChannel.Observer {
        override fun onBufferedAmountChange(previous: Long) = Unit
        override fun onStateChange() = onThread(::channelChanged)

        override fun onMessage(buffer: DataChannel.Buffer) {
            val size = buffer.data.remaining()
            if (!buffer.binary || size > MAX_MESSAGE || flooded) return
            if (!backlog.add(size)) {
                flooded = true
                // Not just dropped: a key's release could be among them.
                return onThread {
                    log("The browser sends faster than Linux takes it")
                    onEnd(this@Connection, "The connection failed.")
                }
            }
            // The buffer is only valid during this call.
            val data = ByteArray(size).also(buffer.data::get)
            onThread {
                backlog.remove(size)
                if (channelOpen) bridge.onMessage(data)
            }
        }
    }

    private inner class Events : PeerConnection.Observer {
        override fun onConnectionChange(state: PeerConnection.PeerConnectionState) = onThread { stateChanged(state) }
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) = onThread { iceChanged(state) }
        override fun onIceCandidate(candidate: IceCandidate) = onThread {
            if (!local.allows(candidate.sdp)) {
                route.keptBack(candidate.sdp)?.let(log)
                return@onThread
            }
            route.offered(candidate.sdp)?.let(log)
            send(SignalMessages.candidate(candidate.sdp, candidate.sdpMid, candidate.sdpMLineIndex))
        }

        // Also when closed: the object is ours to dispose.
        override fun onDataChannel(channel: DataChannel) {
            handler.post { guarded { offered(channel) } }
        }

        override fun onSignalingChange(state: PeerConnection.SignalingState?) = Unit
        override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) = Unit
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) = Unit
        override fun onAddStream(stream: MediaStream?) = Unit
        override fun onRemoveStream(stream: MediaStream?) = Unit
        override fun onRenegotiationNeeded() = Unit
    }

    private companion object {
        const val MIN_BITRATE = 2_000_000
        const val START_BITRATE = 8_000_000
        const val MAX_BITRATE = 20_000_000
        const val FPS = 60
        const val TICK_MS = 1_000L
        const val MAX_CANDIDATES = 256
        const val MAX_MESSAGE = 64 * 1024
        const val MAX_BACKLOG = 4L * 1024 * 1024
    }
}
