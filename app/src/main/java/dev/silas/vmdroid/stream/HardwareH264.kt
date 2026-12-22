package dev.silas.vmdroid.stream

import org.webrtc.EglBase
import org.webrtc.HardwareVideoEncoderFactory
import org.webrtc.VideoCodecInfo
import org.webrtc.VideoCodecStatus
import org.webrtc.VideoEncoder
import org.webrtc.VideoEncoderFactory
import org.webrtc.VideoFrame

/** The phone's hardware H.264 encoder and nothing else: no other codec, and no software to fall back to. */
internal class HardwareH264(eglContext: EglBase.Context, private val log: (String) -> Unit) : VideoEncoderFactory {
    private val hardware = HardwareVideoEncoderFactory(eglContext, false, true)
    private val codecs = hardware.supportedCodecs.filter { it.name == H264 }.toTypedArray()

    /** Told, on libwebrtc's thread, when an encoder made after this was set does not work. */
    @Volatile
    var onFailure: () -> Unit = {}

    @Volatile
    private var named = false

    val available get() = codecs.isNotEmpty()

    override fun getSupportedCodecs(): Array<VideoCodecInfo> = codecs

    override fun createEncoder(info: VideoCodecInfo): VideoEncoder? {
        if (info.name != H264) return null
        val encoder = hardware.createEncoder(info) ?: return null
        if (!named) log("Video encoder: ${encoder.implementationName}")
        named = true
        return Watched(encoder, onFailure)
    }

    /**
     * Without this nobody would learn that the encoder failed: it asks libwebrtc for a software encoder,
     * finds none, and sends no picture. Every method is passed on by hand, because Kotlin's `by` leaves
     * out those that have a default.
     */
    private class Watched(private val encoder: VideoEncoder, private val onFailure: () -> Unit) : VideoEncoder {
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
        override fun setRates(parameters: VideoEncoder.RateControlParameters): VideoCodecStatus = encoder.setRates(parameters)
        override fun getScalingSettings(): VideoEncoder.ScalingSettings = encoder.scalingSettings
        override fun getResolutionBitrateLimits(): Array<VideoEncoder.ResolutionBitrateLimits> = encoder.resolutionBitrateLimits
        override fun getImplementationName(): String = encoder.implementationName
        override fun getEncoderInfo(): VideoEncoder.EncoderInfo = encoder.encoderInfo
    }

    private companion object {
        const val H264 = "H264"
    }
}
