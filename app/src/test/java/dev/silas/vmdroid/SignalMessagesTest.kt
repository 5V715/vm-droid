package dev.silas.vmdroid

import dev.silas.vmdroid.stream.Signal
import dev.silas.vmdroid.stream.SignalMessages
import dev.silas.vmdroid.stream.VideoCodec
import dev.silas.vmdroid.stream.VideoSdp
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalMessagesTest {
    private fun parse(text: String) = SignalMessages.parse(text)

    @Test
    fun parsesOfferAnswerCandidate() {
        assertEquals(Signal.Offer("v=0\r\n"), parse("""{"type":"offer","sdp":"v=0\r\n"}"""))
        assertEquals(Signal.Answer("v=0\r\n"), parse("""{"type":"answer","sdp":"v=0\r\n"}"""))
        assertEquals(
            Signal.Candidate("candidate:1 1 udp 1 abc.local 9 typ host", "0", 2),
            parse("""{"type":"candidate","candidate":"candidate:1 1 udp 1 abc.local 9 typ host","sdpMid":"0","sdpMLineIndex":2}"""),
        )
        // How some browsers say that there are no more.
        assertEquals(Signal.Candidate("", "0", 0), parse("""{"type":"candidate","candidate":"","sdpMid":"0","sdpMLineIndex":0}"""))
    }

    @Test
    fun ignoresMalformedSignals() {
        val bad = listOf(
            "", "{", "null", "[]", "7", "\"offer\"", "{}", "[".repeat(60_000),
            """{"type":"offer"}""",
            """{"type":"offer","sdp":""}""",
            """{"type":"offer","sdp":7}""",
            """{"type":"offer","sdp":null}""",
            """{"type":["offer"],"sdp":"v=0"}""",
            """{"type":"unknown","sdp":"v=0"}""",
            """{"type":"error","message":"no"}""",
            """{"type":"candidate","candidate":"c","sdpMid":"0"}""",
            """{"type":"candidate","candidate":"c","sdpMLineIndex":0}""",
            """{"type":"candidate","candidate":"c","sdpMid":null,"sdpMLineIndex":0}""",
            """{"type":"candidate","candidate":"c","sdpMid":"0","sdpMLineIndex":-1}""",
            """{"type":"candidate","candidate":"c","sdpMid":"0","sdpMLineIndex":99999999999}""",
            """{"type":"candidate","candidate":"c","sdpMid":"0","sdpMLineIndex":"0"}""",
            """{"type":"candidate","sdpMid":"0","sdpMLineIndex":0}""",
            "a".repeat(1_000_000),
            """{"type":"offer","sdp":"${"a".repeat(1_000_000)}"}""",
        )
        for (text in bad) assertNull(text.take(80), parse(text))
    }

    @Test
    fun writesWhatThePageReads() {
        val answer = JSONObject(SignalMessages.answer("v=0\r\na=\"x\"\r\n"))
        assertEquals("answer", answer.getString("type"))
        assertEquals("v=0\r\na=\"x\"\r\n", answer.getString("sdp"))
        val candidate = JSONObject(SignalMessages.candidate("candidate:1", "0", 1))
        assertEquals(setOf("type", "candidate", "sdpMid", "sdpMLineIndex"), candidate.keys().asSequence().toSet())
        assertEquals(Signal.Candidate("candidate:1", "0", 1), parse(candidate.toString()))
        val error = JSONObject(SignalMessages.error("No."))
        assertEquals("error", error.getString("type"))
        assertEquals("No.", error.getString("message"))
    }

    @Test
    fun recognisesAnAnswerThatSendsTheCodec() {
        val audio = "m=audio 9 UDP/TLS/RTP/SAVPF 111\r\na=inactive\r\na=rtpmap:111 opus/48000/2\r\n"
        val video = "m=video 9 UDP/TLS/RTP/SAVPF 102\r\na=sendonly\r\na=rtpmap:102 H264/90000\r\n"
        fun sends(sdp: String, codec: VideoCodec = VideoCodec.H264) = VideoSdp.answers("v=0\r\n$sdp", codec)
        assertTrue(sends(audio + video))
        assertTrue(sends(video + audio))
        assertFalse(sends(""))
        assertFalse(sends(audio))
        assertFalse(sends(video.replace("m=video 9", "m=video 0")))
        assertFalse(sends(video.replace("H264", "VP8")))
        assertFalse(sends(video.replace("sendonly", "inactive")))
        // Only the codec that was asked about, by the name it has in SDP.
        assertFalse(sends(video, VideoCodec.VP9))
        assertTrue(sends(video.replace("H264", "H265"), VideoCodec.HEVC))
        assertTrue(sends(video.replace("H264", "av1"), VideoCodec.AV1))
        assertFalse(sends(video.replace("H264", "H265")))
        // Besides the codec only what protects it: nothing else, whatever the order.
        fun with(payloads: String, more: String) = video.replace("SAVPF 102", "SAVPF $payloads") + more
        val protection = "a=rtpmap:103 rtx/90000\r\na=rtpmap:116 red/90000\r\na=rtpmap:118 ulpfec/90000\r\n" +
            "a=rtpmap:119 flexfec-03/90000\r\n"
        assertTrue(sends(with("102 103 116 118 119", protection)))
        val vp8 = "a=rtpmap:96 VP8/90000\r\n"
        assertFalse(sends(with("102 96", vp8)))
        assertFalse(sends(with("96 102", vp8)))
        // A payload that nothing names, and protection without the codec.
        assertFalse(sends(with("102 96", "")))
        assertFalse(sends(with("103 116", protection)))
        // Named, but not in the m= line.
        assertFalse(sends(with("116", protection)))
        // Nor in a second section that sends.
        assertFalse(sends(video + video.replace("H264", "VP8")))
        assertTrue(sends(video + video.replace("H264", "VP8").replace("m=video 9", "m=video 0")))
        // Not what another section says.
        assertFalse(sends(video.replace("sendonly", "inactive") + audio.replace("inactive", "sendonly")))
    }
}
