package dev.silas.vmdroid.stream

import android.media.MediaCodecInfo
import org.webrtc.EglBase
import org.webrtc.HardwareVideoEncoderFactory
import org.webrtc.Predicate
import org.webrtc.VideoCodecInfo
import org.webrtc.VideoCodecStatus
import org.webrtc.VideoEncoder
import org.webrtc.VideoEncoderFactory
import org.webrtc.VideoFrame
import kotlin.math.roundToInt

/**
 * The phone's hardware encoders for the codecs of [VideoCodec] and nothing else: no software encoder, and none to
 * fall back to. Which of them a connection uses is up to its offer, see [VideoSdp]; this then makes no other.
 */
internal class HardwareEncoders(
    private val hardware: VideoEncoderFactory,
    private val codecs: Array<VideoCodecInfo>,
    private val log: (String) -> Unit,
) : VideoEncoderFactory {
    // What the phone offers is asked for here, so that a failure shows as libwebrtc not starting, and not inside one of
    // its calls.
    constructor(eglContext: EglBase.Context, log: (String) -> Unit) : this(factory(eglContext), supported, log)

    /** Told, on libwebrtc's thread, when an encoder made after this was set does not work. */
    @Volatile
    var onFailure: () -> Unit = {}

    /** The connection's codec, and whether its encoder has been named in the log. */
    @Volatile
    private var codec = VideoCodec.H264

    @Volatile
    private var named = false

    /**
     * The frame rate that libwebrtc last told the connection's encoder, with its bit rate. Null before it has told
     * one that is above 0. Written on libwebrtc's thread.
     */
    @Volatile
    var askedFps: Int? = null
        private set

    /** To be called before each connection. */
    fun expect(codec: VideoCodec) {
        this.codec = codec
        named = false
        askedFps = null
    }

    // All of them, whatever the setting is: libwebrtc asks once, and the setting can change while the app runs.
    override fun getSupportedCodecs(): Array<VideoCodecInfo> = codecs

    override fun createEncoder(info: VideoCodecInfo): VideoEncoder? {
        if (info.name != codec.sdpName) return null
        val encoder = hardware.createEncoder(info)
        if (encoder == null) {
            // Otherwise there would be no picture, and nobody would know why.
            onFailure()
            return null
        }
        if (!named) log("Video encoder: ${encoder.implementationName}")
        named = true
        return Watched(encoder, onFailure) { askedFps = if (it.isFinite()) it.roundToInt().takeIf { fps -> fps > 0 } else null }
    }

    /**
     * Without this nobody would learn that the encoder failed: it asks libwebrtc for a software encoder,
     * finds none, and sends no picture. Every method is passed on by hand, because Kotlin's `by` leaves
     * out those that have a default.
     */
    private class Watched(
        private val encoder: VideoEncoder,
        private val onFailure: () -> Unit,
        private val onFrameRate: (Double) -> Unit,
    ) : VideoEncoder {
        private fun watch(status: VideoCodecStatus): VideoCodecStatus {
            if (status == VideoCodecStatus.FALLBACK_SOFTWARE) onFailure()
            return status
        }

        override fun initEncode(settings: VideoEncoder.Settings, callback: VideoEncoder.Callback) =
            watch(encoder.initEncode(settings, callback))

        // Also starts the encoder again when the size changes.
        override fun encode(frame: VideoFrame, info: VideoEncoder.EncodeInfo) = watch(encoder.encode(frame, info))

        override fun release(): VideoCodecStatus = encoder.release()
        override fun isHardwareEncoder() = encoder.isHardwareEncoder
        override fun setRateAllocation(allocation: VideoEncoder.BitrateAllocation, framerate: Int): VideoCodecStatus =
            encoder.setRateAllocation(allocation, framerate)
        override fun setRates(parameters: VideoEncoder.RateControlParameters): VideoCodecStatus {
            onFrameRate(parameters.framerateFps)
            return encoder.setRates(parameters)
        }
        override fun getScalingSettings(): VideoEncoder.ScalingSettings = encoder.scalingSettings
        override fun getResolutionBitrateLimits(): Array<VideoEncoder.ResolutionBitrateLimits> = encoder.resolutionBitrateLimits
        override fun getImplementationName(): String = encoder.implementationName
        override fun getEncoderInfo(): VideoEncoder.EncoderInfo = encoder.encoderInfo
    }

    companion object {
        /**
         * The library takes an encoder that Android calls hardware accelerated, whatever its name. Android's own
         * software encoders are not to be taken even if one of them were called that.
         */
        private fun factory(eglContext: EglBase.Context?) = HardwareVideoEncoderFactory(
            eglContext, false, true,
            Predicate<MediaCodecInfo> { !it.isSoftwareOnly && !softwareEncoderName(it.name) },
        )

        /** What the library's factory offers on this phone. Needs no native code, and is asked once. */
        private val supported: Array<VideoCodecInfo> by lazy {
            factory(null).supportedCodecs.filter { info -> VideoCodec.entries.any { it.sdpName == info.name } }.toTypedArray()
        }

        /** The codecs that the phone has a hardware encoder for. */
        val available: Set<VideoCodec> by lazy {
            VideoCodec.entries.filterTo(mutableSetOf()) { codec -> supported.any { it.name == codec.sdpName } }
        }
    }
}
