package dev.silas.vmdroid.stream

/**
 * The video codecs of a browser's offer. The offer is not trusted: it is only read line by line, and what this does not
 * understand stays as it is, for libwebrtc to judge.
 *
 * The codec of a connection is chosen by taking the others out of the offer, so that libwebrtc's answer, which is left
 * as it is, can only name that one.
 */
internal object VideoSdp {
    /**
     * The codecs that a video section of [sdp] offers in a form that the phone's encoder sends: VP9 in profile 0, AV1 in
     * the Main profile, HEVC in the Main profile and tier, sent in one stream. A browser without that is as good as one
     * without the codec. H.264 goes by its name: libwebrtc matches its profiles, as it did before there was a choice.
     */
    fun offered(sdp: String): Set<VideoCodec> = sections(sdp).filter(::isVideo).flatMapTo(mutableSetOf()) { section ->
        val names = names(section)
        payloads(section[0]).mapNotNull { payload ->
            VideoCodec.entries.find { it.sdpName.equals(names[payload], true) }
                ?.takeIf { codec -> parameters(section, payload).let { sends(codec, it) } }
        }
    }

    /** Whether the phone sends [codec] as these `fmtp` parameters ask. One that is left out means the base. */
    private fun sends(codec: VideoCodec, parameters: Map<String, String>): Boolean {
        fun base(name: String, value: String) = (parameters[name] ?: value).equals(value, true)
        return when (codec) {
            VideoCodec.H264 -> true
            VideoCodec.VP9 -> base("profile-id", "0")
            VideoCodec.AV1 -> base("profile", "0")
            VideoCodec.HEVC -> base("profile-id", "1") && base("tier-flag", "0") && base("tx-mode", "SRST")
        }
    }

    private fun parameters(section: List<String>, payload: String): Map<String, String> {
        val start = "a=fmtp:$payload "
        return section.filter { it.startsWith(start) }.flatMap { it.substring(start.length).trimEnd().split(';') }
            .associate { it.substringBefore('=').trim() to it.substringAfter('=', "").trim() }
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
            !name.equals(codec.sdpName, true) && !goesWithAny(name)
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

    /** Retransmissions and error protection, which are no codecs. */
    private fun goesWithAny(name: String) = name.equals(RTX, true) || PROTECTION.any { it.equals(name, true) }

    /**
     * Whether the phone's own answer [sdp] has a picture to send, in [codec] and nothing else: every video section that
     * sends names [codec] and, besides it, only retransmissions and error protection.
     */
    fun answers(sdp: String, codec: VideoCodec): Boolean {
        val sending = sections(sdp).filter { section ->
            isVideo(section) && section.any { it.trimEnd() == "a=sendonly" || it.trimEnd() == "a=sendrecv" }
        }
        return sending.isNotEmpty() && sending.all { section ->
            val names = names(section)
            val named = payloads(section[0]).map { names[it] }
            named.any { codec.sdpName.equals(it, true) } &&
                named.all { it != null && (codec.sdpName.equals(it, true) || goesWithAny(it)) }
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
