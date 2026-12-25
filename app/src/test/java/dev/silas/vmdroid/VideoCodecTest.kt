package dev.silas.vmdroid

import dev.silas.vmdroid.link.Protocol
import dev.silas.vmdroid.stream.CodecChoice
import dev.silas.vmdroid.stream.CodecState
import dev.silas.vmdroid.stream.VideoCodec
import dev.silas.vmdroid.stream.VideoCodec.AV1
import dev.silas.vmdroid.stream.VideoCodec.H264
import dev.silas.vmdroid.stream.VideoCodec.HEVC
import dev.silas.vmdroid.stream.VideoCodec.VP9
import dev.silas.vmdroid.stream.VideoSdp
import dev.silas.vmdroid.stream.chooseCodec
import dev.silas.vmdroid.stream.codecState
import dev.silas.vmdroid.stream.softwareEncoderName
import dev.silas.vmdroid.stream.videoFallback
import dev.silas.vmdroid.ui.Wording
import dev.silas.vmdroid.vm.SettingsStore
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private val ALL = VideoCodec.entries.toSet()

class CodecChoiceTest {
    private val noH264 = "This phone offers no hardware H.264 encoder."
    private val cannotShow = "This browser cannot show the phone's H.264 video."

    @Test
    fun `the chosen codec is used when the phone and the browser have it`() {
        for (codec in ALL) assertEquals(CodecChoice(codec), chooseCodec(codec, ALL, ALL))
        // Also on a phone without H.264, and to a browser without it.
        assertEquals(CodecChoice(AV1), chooseCodec(AV1, setOf(AV1), setOf(AV1)))
    }

    @Test
    fun `a browser without the chosen codec gets H264, and is told which was wanted`() {
        for (codec in listOf(AV1, HEVC, VP9)) {
            assertEquals(CodecChoice(H264, notice = codec), chooseCodec(codec, ALL, setOf(H264)))
        }
    }

    @Test
    fun `a browser without the chosen codec and without H264 gets the error of today`() {
        assertEquals(CodecChoice(H264, error = cannotShow), chooseCodec(AV1, ALL, setOf(VP9)))
        assertEquals(CodecChoice(H264, error = cannotShow), chooseCodec(H264, ALL, setOf(VP9, AV1)))
        assertEquals(CodecChoice(H264, error = cannotShow), chooseCodec(H264, ALL, emptySet()))
    }

    @Test
    fun `a chosen codec that the phone cannot encode is an error, never another codec`() {
        assertEquals(CodecChoice(H264, error = noH264), chooseCodec(H264, setOf(AV1), ALL))
        assertEquals(CodecChoice(H264, error = noH264), chooseCodec(H264, emptySet(), emptySet()))
        assertEquals(
            CodecChoice(HEVC, error = "This phone offers no hardware HEVC (H.265) encoder."),
            chooseCodec(HEVC, setOf(H264), ALL),
        )
    }

    @Test
    fun `the fallback needs the phone's H264 too`() {
        assertEquals(CodecChoice(H264, error = noH264), chooseCodec(AV1, setOf(AV1), setOf(H264)))
    }
}

class CodecStateTest {
    @Test
    fun `only a codec with a hardware encoder and in the library can be chosen`() {
        assertEquals(CodecState.AVAILABLE, codecState(AV1, setOf(AV1)))
        assertEquals(CodecState.NO_HARDWARE, codecState(AV1, setOf(H264)))
        assertEquals(CodecState.NOT_IN_LIBRARY, codecState(AV1, setOf(AV1), library = setOf(H264)))
        assertEquals(CodecState.NOT_IN_LIBRARY, codecState(AV1, emptySet(), library = setOf(H264)))
    }

    @Test
    fun `software encoders are known by their names`() {
        for (name in listOf("c2.android.av1.encoder", "OMX.google.h264.encoder")) assertTrue(name, softwareEncoderName(name))
        for (name in listOf("c2.exynos.h264.encoder", "c2.google.av1.encoder", "OMX.qcom.video.encoder.avc")) {
            assertFalse(name, softwareEncoderName(name))
        }
    }

    @Test
    fun `the page is told the wanted codec in one byte`() {
        assertEquals(43, Protocol.VIDEO_FALLBACK)
        for ((codec, number) in listOf(AV1 to 1, HEVC to 2, VP9 to 3)) {
            assertArrayEquals(byteArrayOf(43, 0, 0, 0, 1, number.toByte()), videoFallback(codec))
        }
    }

    @Test
    fun `the codec is stored, and H264 if nothing or nonsense is`() {
        assertEquals(H264, SettingsStore.read(preferences(emptyMap())).videoCodec)
        assertEquals(H264, SettingsStore.read(preferences(mapOf("video codec" to "MJPEG"))).videoCodec)
        assertEquals(HEVC, SettingsStore.read(preferences(mapOf("video codec" to "HEVC"))).videoCodec)
        assertEquals(SettingsStore.read(preferences(emptyMap())).vm, SettingsStore.read(preferences(mapOf("video codec" to "VP9"))).vm)
    }
}

/** Offers cut down to what matters, with the lines as Chrome and Firefox write them. */
private object Offers {
    private fun sdp(vararg lines: String) = lines.joinToString("") { "$it\r\n" }

    val chrome = sdp(
        "v=0", "o=- 1 2 IN IP4 127.0.0.1", "s=-", "t=0 0", "a=group:BUNDLE 0 1",
        "m=video 9 UDP/TLS/RTP/SAVPF 96 97 102 103 106 107 45 46 98 99 100 101 49 50 116 117 118 119",
        "c=IN IP4 0.0.0.0", "a=mid:0", "a=recvonly", "a=rtcp-mux",
        "a=rtpmap:96 VP8/90000", "a=rtcp-fb:96 nack pli", "a=rtpmap:97 rtx/90000", "a=fmtp:97 apt=96",
        "a=rtpmap:102 H264/90000", "a=rtcp-fb:102 goog-remb", "a=rtcp-fb:102 nack",
        "a=fmtp:102 level-asymmetry-allowed=1;packetization-mode=1;profile-level-id=42001f",
        "a=rtpmap:103 rtx/90000", "a=fmtp:103 apt=102",
        "a=rtpmap:106 H264/90000", "a=fmtp:106 level-asymmetry-allowed=1;packetization-mode=1;profile-level-id=64001f",
        "a=rtpmap:107 rtx/90000", "a=fmtp:107 apt=106",
        "a=rtpmap:45 AV1/90000", "a=rtcp-fb:45 transport-cc", "a=fmtp:45 level-idx=5;profile=0;tier=0",
        "a=rtpmap:46 rtx/90000", "a=fmtp:46 apt=45",
        "a=rtpmap:98 VP9/90000", "a=fmtp:98 profile-id=0", "a=rtpmap:99 rtx/90000", "a=fmtp:99 apt=98",
        "a=rtpmap:100 VP9/90000", "a=fmtp:100 profile-id=2", "a=rtpmap:101 rtx/90000", "a=fmtp:101 apt=100",
        "a=rtpmap:49 H265/90000", "a=fmtp:49 level-id=180;profile-id=1;tier-flag=0;tx-mode=SRST",
        "a=rtpmap:50 rtx/90000", "a=fmtp:50 apt=49",
        "a=rtpmap:116 red/90000", "a=rtpmap:117 rtx/90000", "a=fmtp:117 apt=116", "a=rtpmap:118 ulpfec/90000",
        "a=rtpmap:119 flexfec-03/90000", "a=fmtp:119 repair-window=10000000",
        "m=audio 9 UDP/TLS/RTP/SAVPF 111 45", "a=mid:1", "a=rtpmap:111 opus/48000/2", "a=fmtp:111 minptime=10",
        "a=rtpmap:45 telephone-event/8000",
    )

    /** Firefox puts the `fmtp` lines first, and offers no H265. */
    val firefox = sdp(
        "v=0", "o=mozilla...THIS_IS_SDPARTA-99.0 1 0 IN IP4 0.0.0.0", "s=-", "t=0 0",
        "m=video 9 UDP/TLS/RTP/SAVPF 120 124 121 125 126 127 99 100 123 122 119",
        "c=IN IP4 0.0.0.0", "a=recvonly",
        "a=fmtp:126 profile-level-id=42e01f;level-asymmetry-allowed=1;packetization-mode=1",
        "a=fmtp:120 max-fs=12288;max-fr=60", "a=fmtp:124 apt=120", "a=fmtp:121 max-fs=12288;max-fr=60",
        "a=fmtp:125 apt=121", "a=fmtp:127 apt=126", "a=fmtp:100 apt=99", "a=fmtp:119 apt=122",
        "a=mid:0", "a=rtcp-fb:120 nack", "a=rtcp-fb:121 nack", "a=rtcp-fb:126 nack", "a=rtcp-fb:99 nack",
        "a=rtpmap:120 VP8/90000", "a=rtpmap:124 rtx/90000", "a=rtpmap:121 VP9/90000", "a=rtpmap:125 rtx/90000",
        "a=rtpmap:126 H264/90000", "a=rtpmap:127 rtx/90000", "a=rtpmap:99 AV1/90000", "a=rtpmap:100 rtx/90000",
        "a=rtpmap:123 ulpfec/90000", "a=rtpmap:122 red/90000", "a=rtpmap:119 rtx/90000",
    )
}

class VideoSdpTest {
    /** What is left after the payloads [gone] are taken out of the video section, and nothing else is touched. */
    private fun without(sdp: String, gone: Set<String>): String {
        var video = false
        return sdp.split("\r\n").mapNotNull { line ->
            if (line.startsWith("m=")) video = line.startsWith("m=video")
            when {
                !video -> line
                line.startsWith("m=") -> line.split(' ').filterIndexed { i, part -> i < 3 || part !in gone }.joinToString(" ")
                Regex("a=(rtpmap|fmtp|rtcp-fb):(\\d+) .*").matchEntire(line)?.groupValues?.get(2) in gone -> null
                else -> line
            }
        }.joinToString("\r\n")
    }

    private fun payloads(vararg numbers: Int) = numbers.map(Int::toString).toSet()

    @Test
    fun `reads the codecs that a browser offers`() {
        assertEquals(ALL, VideoSdp.offered(Offers.chrome))
        assertEquals(setOf(H264, VP9, AV1), VideoSdp.offered(Offers.firefox))
        assertEquals(emptySet<VideoCodec>(), VideoSdp.offered("v=0\r\n"))
        assertEquals(emptySet<VideoCodec>(), VideoSdp.offered(Offers.chrome.replace("m=video 9", "m=video 0")))
        // Not what another section names, and not a payload that the m= line leaves out.
        assertEquals(emptySet<VideoCodec>(), VideoSdp.offered("m=audio 9 RTP 1\r\na=rtpmap:1 H264/90000\r\n"))
        assertEquals(emptySet<VideoCodec>(), VideoSdp.offered("m=video 9 RTP 2\r\na=rtpmap:1 H264/90000\r\n"))
        assertEquals(setOf(H264), VideoSdp.offered("m=video 9 RTP 1\na=rtpmap:1 h264/90000\n"))
    }

    /** A video section with the one codec [name] in the given form, and H.264. */
    private fun only(name: String, fmtp: String?) = "m=video 9 UDP/TLS/RTP/SAVPF 40 102\r\na=rtpmap:40 $name/90000\r\n" +
        fmtp?.let { "a=fmtp:40 $it\r\n" }.orEmpty() + "a=rtpmap:102 H264/90000\r\n"

    private fun fallsBack(codec: VideoCodec, offer: String) {
        assertEquals(offer, setOf(H264), VideoSdp.offered(offer))
        assertEquals(offer, CodecChoice(H264, notice = codec), chooseCodec(codec, ALL, VideoSdp.offered(offer)))
    }

    private fun counts(codec: VideoCodec, offer: String) = assertEquals(offer, setOf(codec, H264), VideoSdp.offered(offer))

    @Test
    fun `VP9 counts only in profile 0`() {
        for (other in listOf("profile-id=1", "profile-id=2", "x=1;profile-id=3")) fallsBack(VP9, only("VP9", other))
        for (base in listOf(null, "profile-id=0", "x=1; profile-id=0")) counts(VP9, only("VP9", base))
    }

    @Test
    fun `AV1 counts only in the Main profile`() {
        for (other in listOf("level-idx=5;profile=1;tier=0", "profile=2")) fallsBack(AV1, only("AV1", other))
        for (base in listOf(null, "level-idx=5;profile=0;tier=0", "level-idx=5")) counts(AV1, only("AV1", base))
    }

    @Test
    fun `HEVC counts only in the Main profile and tier, sent in one stream`() {
        for (other in listOf("level-id=180;profile-id=2;tier-flag=0;tx-mode=SRST", "profile-id=1;tier-flag=1", "tx-mode=MRST")) {
            fallsBack(HEVC, only("H265", other))
        }
        for (base in listOf(null, "level-id=93", "level-id=180;profile-id=1;tier-flag=0;tx-mode=SRST")) counts(HEVC, only("H265", base))
    }

    @Test
    fun `H264 counts by its name, and libwebrtc matches its profile as it always did`() {
        val high = "m=video 9 RTP 1\r\na=rtpmap:1 H264/90000\r\na=fmtp:1 profile-level-id=64001f\r\n"
        assertEquals(setOf(H264), VideoSdp.offered(high))
    }

    @Test
    fun `one payload in the base profile is enough`() {
        val offer = "m=video 9 RTP 1 2\r\na=rtpmap:1 VP9/90000\r\na=fmtp:1 profile-id=2\r\n" +
            "a=rtpmap:2 VP9/90000\r\na=fmtp:2 profile-id=0\r\n"
        assertEquals(setOf(VP9), VideoSdp.offered(offer))
    }

    @Test
    fun `leaves Chrome's offer the chosen codec, its retransmissions and the error protection`() {
        val others = mapOf(
            H264 to payloads(96, 97, 45, 46, 98, 99, 100, 101, 49, 50),
            AV1 to payloads(96, 97, 102, 103, 106, 107, 98, 99, 100, 101, 49, 50),
            VP9 to payloads(96, 97, 102, 103, 106, 107, 45, 46, 49, 50),
            HEVC to payloads(96, 97, 102, 103, 106, 107, 45, 46, 98, 99, 100, 101),
        )
        for ((codec, gone) in others) assertEquals(codec.name, without(Offers.chrome, gone), VideoSdp.only(Offers.chrome, codec))
        assertTrue(VideoSdp.only(Offers.chrome, AV1).contains("m=video 9 UDP/TLS/RTP/SAVPF 45 46 116 117 118 119\r\n"))
    }

    @Test
    fun `does the same with Firefox's offer`() {
        val others = mapOf(
            H264 to payloads(120, 124, 121, 125, 99, 100),
            AV1 to payloads(120, 124, 121, 125, 126, 127),
            VP9 to payloads(120, 124, 126, 127, 99, 100),
        )
        for ((codec, gone) in others) assertEquals(codec.name, without(Offers.firefox, gone), VideoSdp.only(Offers.firefox, codec))
    }

    @Test
    fun `changes nothing in an offer without the codec`() {
        assertEquals(Offers.firefox, VideoSdp.only(Offers.firefox, HEVC))
        assertEquals("v=0\r\n", VideoSdp.only("v=0\r\n", H264))
        assertEquals("nonsense m=video", VideoSdp.only("nonsense m=video", H264))
    }
}

class CodecRowTest {
    @Test
    fun `each choice says why it cannot be chosen, or nothing`() {
        assertEquals("Applies when a browser connects next.", Wording.VIDEO_CODEC_APPLIES)
        assertNull(Wording.videoCodec(CodecState.AVAILABLE))
        assertEquals("No hardware encoder on this phone.", Wording.videoCodec(CodecState.NO_HARDWARE))
        assertEquals("Not supported by this app's video library.", Wording.videoCodec(CodecState.NOT_IN_LIBRARY))
    }

    @Test
    fun `the choices are in this order and have these names`() {
        assertEquals(listOf("H.264", "AV1", "HEVC (H.265)", "VP9"), VideoCodec.entries.map { it.label })
    }
}
