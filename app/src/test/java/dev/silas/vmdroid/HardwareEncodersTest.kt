package dev.silas.vmdroid

import dev.silas.vmdroid.stream.HardwareEncoders
import dev.silas.vmdroid.stream.VideoCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.webrtc.VideoCodecStatus
import org.webrtc.VideoCodecInfo
import org.webrtc.VideoEncoder
import org.webrtc.VideoEncoderFactory
import org.webrtc.VideoFrame

class HardwareEncodersTest {
    /** A library that makes no encoder of anything. */
    private val none = object : VideoEncoderFactory {
        override fun createEncoder(info: VideoCodecInfo): VideoEncoder? = null
        override fun getSupportedCodecs() = emptyArray<VideoCodecInfo>()
    }
    private val lines = mutableListOf<String>()
    private var failures = 0
    private val encoders = HardwareEncoders(none, emptyArray()) { lines += it }.apply { onFailure = { failures++ } }

    private fun info(codec: VideoCodec) = VideoCodecInfo(codec.sdpName, emptyMap(), emptyList())

    @Test
    fun `an encoder that cannot be made is a failure, for H264 like for the others`() {
        for (codec in VideoCodec.entries) {
            failures = 0
            encoders.expect(codec)
            assertNull(codec.name, encoders.createEncoder(info(codec)))
            assertEquals(codec.name, 1, failures)
        }
        assertEquals(emptyList<String>(), lines)
    }

    @Test
    fun `no encoder is made for another codec than the connection's`() {
        encoders.expect(VideoCodec.AV1)
        assertNull(encoders.createEncoder(info(VideoCodec.H264)))
        assertEquals(0, failures)
    }

    /** An encoder that takes every rate. */
    private class Rates : VideoEncoder {
        val told = mutableListOf<VideoEncoder.RateControlParameters>()
        override fun initEncode(settings: VideoEncoder.Settings, callback: VideoEncoder.Callback) = VideoCodecStatus.OK
        override fun release() = VideoCodecStatus.OK
        override fun encode(frame: VideoFrame, info: VideoEncoder.EncodeInfo) = VideoCodecStatus.OK
        override fun setRateAllocation(allocation: VideoEncoder.BitrateAllocation, framerate: Int) = VideoCodecStatus.OK
        override fun setRates(parameters: VideoEncoder.RateControlParameters): VideoCodecStatus {
            told += parameters
            return VideoCodecStatus.OK
        }
        override fun getScalingSettings(): VideoEncoder.ScalingSettings = VideoEncoder.ScalingSettings.OFF
        override fun getImplementationName() = "rates"
    }

    @Test
    fun `the frame rate that libwebrtc tells the encoder is kept for the connection`() {
        val rates = Rates()
        val library = object : VideoEncoderFactory {
            override fun createEncoder(info: VideoCodecInfo): VideoEncoder = rates
            override fun getSupportedCodecs() = emptyArray<VideoCodecInfo>()
        }
        val encoders = HardwareEncoders(library, emptyArray()) {}
        val encoder = checkNotNull(encoders.createEncoder(info(VideoCodec.H264)))
        fun tell(fps: Double) =
            encoder.setRates(VideoEncoder.RateControlParameters(VideoEncoder.BitrateAllocation(arrayOf(intArrayOf(1))), fps))
        assertNull("nothing told yet", encoders.askedFps)
        assertEquals(VideoCodecStatus.OK, tell(47.6))
        assertEquals(48, encoders.askedFps)
        assertEquals("passed on", 47.6, rates.told.single().framerateFps, 0.0)
        for (none in listOf(0.0, -1.0, Double.NaN)) {
            tell(none)
            assertNull("$none", encoders.askedFps)
        }
        tell(30.0)
        encoders.expect(VideoCodec.H264)
        assertNull("the next connection's is not known yet", encoders.askedFps)
    }
}
