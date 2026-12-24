package dev.silas.vmdroid.stream

/**
 * The video codecs of a browser's offer. The offer is not trusted: it is only read line by line, and what this does not
 * understand stays as it is, for libwebrtc to judge.
 *
 * The codec of a connection is chosen by taking the others out of the offer, so that libwebrtc's answer, which is left
 * as it is, can only name that one.
 */
internal object VideoSdp {
    /** The codecs that a video section of [sdp] offers. */
    fun offered(sdp: String): Set<VideoCodec> = sections(sdp).filter(::isVideo).flatMapTo(mutableSetOf()) { section ->
        val names = names(section)
        payloads(section[0]).mapNotNull { payload -> VideoCodec.entries.find { it.sdpName.equals(names[payload], true) } }
    }

    /**
     * [sdp] with the video sections that offer [codec] cut down to it, the retransmissions of what is left, and the
     * error protection, which is no codec and goes with any. Everything else stays, character for character.
     */
    fun only(sdp: String, codec: VideoCodec): String = sections(sdp).joinToString("") { section ->
        val names = names(section)
        val offered = isVideo(section) && payloads(section[0]).any { codec.sdpName.equals(names[it], true) }
        (if (offered) cut(section, names, codec) else section).joinToString("")
    }

    private fun cut(section: List<String>, names: Map<String, String>, codec: VideoCodec): List<String> {
        val others = names.filterValues { name ->
            !name.equals(codec.sdpName, true) && !name.equals(RTX, true) && PROTECTION.none { it.equals(name, true) }
        }.keys
        val retransmitted = section.mapNotNull { APT.find(it)?.destructured }
            .filter { (_, of) -> of in others }.map { (payload, _) -> payload }
        val gone = others + retransmitted.filter { names[it].equals(RTX, true) }
        return section.mapIndexedNotNull { index, line ->
            when {
                index == 0 -> line.dropLastWhile { it == '\r' || it == '\n' }.split(' ')
                    .filterIndexed { field, value -> field < FIXED_FIELDS || value !in gone }
                    .joinToString(" ") + line.takeLastWhile { it == '\r' || it == '\n' }
                OF_PAYLOAD.find(line)?.groupValues?.get(1) in gone -> null
                else -> line
            }
        }
    }

    /** The lines, each with its end, in groups that each begin with an `m=` line, after the session's own. */
    private fun sections(sdp: String): List<List<String>> {
        val sections = mutableListOf(mutableListOf<String>())
        for (line in sdp.splitToSequence(AFTER_LINE_END).filter(String::isNotEmpty)) {
            if (line.startsWith("m=")) sections += mutableListOf<String>()
            sections.last() += line
        }
        return sections.filter { it.isNotEmpty() }
    }

    /** And not rejected, which port 0 says. */
    private fun isVideo(section: List<String>) = section[0].startsWith("m=video ") && !section[0].startsWith("m=video 0 ")

    private fun payloads(media: String) = media.trimEnd().split(' ').drop(FIXED_FIELDS).toSet()

    /** What each payload number of a section stands for. */
    private fun names(section: List<String>) =
        section.mapNotNull { RTPMAP.find(it)?.destructured }.associate { (payload, name) -> payload to name }

    /** `m=video`, the port and the protocol. */
    private const val FIXED_FIELDS = 3
    private const val RTX = "rtx"
    private val PROTECTION = listOf("red", "ulpfec", "flexfec-03")
    private val AFTER_LINE_END = Regex("(?<=\n)")
    private val RTPMAP = Regex("^a=rtpmap:(\\d+) ([^/\\s]+)/")
    private val APT = Regex("^a=fmtp:(\\d+) (?:[^\r\n]*;)?apt=(\\d+)")
    private val OF_PAYLOAD = Regex("^a=(?:rtpmap|fmtp|rtcp-fb):(\\d+) ")
}
