package dev.silas.vmdroid.stream

import dev.silas.vmdroid.link.Protocol

/**
 * What the picture can be encoded in. [label] is for people, [sdpName] is what libwebrtc and SDP call it. [wire] is
 * its number in the VIDEO_FALLBACK message, see web/src/codec.ts.
 */
enum class VideoCodec(val label: String, val sdpName: String, val wire: Int) {
    // Never wanted by that message: it is what the message says is used instead.
    H264("H.264", "H264", 0),
    AV1("AV1", "AV1", 1),
    HEVC("HEVC (H.265)", "H265", 2),
    VP9("VP9", "VP9", 3),
}

/**
 * What a connection does about the codec. [notice] is the codec that was wanted and that the browser does not offer,
 * so that [codec] stands in for it. With an [error] there is no stream.
 */
internal data class CodecChoice(val codec: VideoCodec, val notice: VideoCodec? = null, val error: String? = null)

/**
 * For the setting [chosen], the codecs the [phone] has hardware encoders for, and those in the browser's offer. H.264
 * is the only codec that ever stands in for another, and the browser and the log are then told.
 */
internal fun chooseCodec(chosen: VideoCodec, phone: Set<VideoCodec>, offered: Set<VideoCodec>): CodecChoice {
    fun noEncoder(codec: VideoCodec) = CodecChoice(codec, error = "This phone offers no hardware ${codec.label} encoder.")
    val h264 = VideoCodec.H264
    return when {
        chosen !in phone -> noEncoder(chosen)
        chosen in offered -> CodecChoice(chosen)
        chosen != h264 && h264 !in phone -> noEncoder(h264)
        h264 !in offered -> CodecChoice(h264, error = "This browser cannot show the phone's H.264 video.")
        else -> CodecChoice(h264, notice = chosen)
    }
}

/** Whether the settings offer a codec, and if not why not. */
internal enum class CodecState { AVAILABLE, NO_HARDWARE, NOT_IN_LIBRARY }

/**
 * [library] is what the video library can drive. That is all of them with libwebrtc 150.7871.10; a choice stays in
 * [VideoCodec] also if a library should not have it.
 */
internal fun codecState(codec: VideoCodec, phone: Set<VideoCodec>, library: Set<VideoCodec> = VideoCodec.entries.toSet()) =
    when (codec) {
        !in library -> CodecState.NOT_IN_LIBRARY
        !in phone -> CodecState.NO_HARDWARE
        else -> CodecState.AVAILABLE
    }

/** Android's own software encoders. */
internal fun softwareEncoderName(name: String) = name.startsWith("c2.android.") || name.startsWith("OMX.google.")

/** The message that tells the page that H.264 stands in for [wanted]. */
internal fun videoFallback(wanted: VideoCodec): ByteArray =
    Protocol.encode(Protocol.VIDEO_FALLBACK, byteArrayOf(wanted.wire.toByte()))
