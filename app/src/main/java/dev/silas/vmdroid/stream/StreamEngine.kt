package dev.silas.vmdroid.stream

import android.content.Context
import org.webrtc.EglBase
import org.webrtc.PeerConnectionFactory
import org.webrtc.audio.JavaAudioDeviceModule

/** The parts of libwebrtc that outlive a single connection. */
internal class StreamEngine(context: Context, sound: GuestAudio, log: (String) -> Unit) : AutoCloseable {
    init {
        // Once per process would do, but again does no harm.
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions(),
        )
    }

    /**
     * Asks [sound] for what libwebrtc believes to be recorded. With the recording switched off it never
     * opens the microphone, and needs no permission for it: its thread only calls back, without a pause
     * of its own, so [GuestAudio.read] sets the pace.
     */
    private val recorder = JavaAudioDeviceModule.builder(context)
        .setInputSampleRate(GuestAudio.SAMPLE_RATE)
        .setUseStereoInput(true)
        .setUseHardwareAcousticEchoCanceler(false)
        .setUseHardwareNoiseSuppressor(false)
        .setEnableVolumeLogger(false)
        .setAudioBufferCallback { buffer, _, _, _, _, _ ->
            sound.read(buffer)
            System.nanoTime()
        }
        .createAudioDeviceModule()
        .apply {
            setAudioRecordEnabled(false)
            // Nothing is played at all, see Connection.accept. Should it ever be, it is silence: the browser's
            // microphone must not come out of the phone.
            setSpeakerMute(true)
        }

    /** Shared by the capturer, which makes textures, and the encoder, which draws them. */
    val egl: EglBase = EglBase.create()
    val encoders: HardwareH264
    val factory: PeerConnectionFactory

    init {
        try {
            encoders = HardwareH264(egl.eglBaseContext, log)
            factory = PeerConnectionFactory.builder()
                .setOptions(
                    PeerConnectionFactory.Options().apply {
                        networkIgnoreMask = PeerConnectionFactory.Options.ADAPTER_TYPE_LOOPBACK
                        // It knows only the networks that the phone itself uses. While it runs, libwebrtc
                        // ignores all other interfaces: USB tethering and the phone's own hotspot.
                        disableNetworkMonitor = true
                    },
                )
                .setAudioDeviceModule(recorder)
                .setVideoEncoderFactory(encoders)
                .createPeerConnectionFactory()
        } catch (e: RuntimeException) {
            recorder.release()
            egl.release()
            throw e
        } catch (e: LinkageError) {
            recorder.release()
            egl.release()
            throw e
        }
    }

    override fun close() {
        factory.dispose()
        recorder.release()
        egl.release()
    }
}
