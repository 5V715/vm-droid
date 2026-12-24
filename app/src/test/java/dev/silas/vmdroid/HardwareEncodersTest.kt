package dev.silas.vmdroid

import dev.silas.vmdroid.stream.HardwareEncoders
import dev.silas.vmdroid.stream.VideoCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.webrtc.VideoCodecInfo
import org.webrtc.VideoEncoder
import org.webrtc.VideoEncoderFactory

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
}
