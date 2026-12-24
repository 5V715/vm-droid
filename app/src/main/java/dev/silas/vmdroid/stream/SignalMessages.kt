package dev.silas.vmdroid.stream

import org.json.JSONException
import org.json.JSONObject

/** What the browser says on the signalling socket. */
sealed interface Signal {
    data class Offer(val sdp: String) : Signal
    data class Answer(val sdp: String) : Signal

    /** [candidate] is empty when the browser has no more. */
    data class Candidate(val candidate: String, val sdpMid: String, val sdpMLineIndex: Int) : Signal
}

/** The JSON objects on the signalling socket, one per text message. */
object SignalMessages {
    /** The server's limit for one message, checked again because the parser is only as good as its input. */
    private const val MAX_LENGTH = 64 * 1024

    /** Null for anything that is not exactly one of the known messages. */
    fun parse(text: String): Signal? {
        if (text.length > MAX_LENGTH) return null
        val json = try {
            JSONObject(text)
        } catch (e: JSONException) {
            return null
        } catch (e: StackOverflowError) {
            // Android's parser calls itself for every bracket, and 64 KiB hold many.
            return null
        }
        return when (json.opt("type")) {
            "offer" -> json.sdp()?.let(Signal::Offer)
            "answer" -> json.sdp()?.let(Signal::Answer)
            "candidate" -> Signal.Candidate(
                json.opt("candidate") as? String ?: return null,
                json.opt("sdpMid") as? String ?: return null,
                (json.opt("sdpMLineIndex") as? Int)?.takeIf { it >= 0 } ?: return null,
            )
            else -> null
        }
    }

    // Not getString, which would turn numbers into text.
    private fun JSONObject.sdp() = (opt("sdp") as? String)?.takeIf { it.isNotEmpty() }

    fun answer(sdp: String): String = JSONObject().put("type", "answer").put("sdp", sdp).toString()

    fun candidate(candidate: String, sdpMid: String, sdpMLineIndex: Int): String = JSONObject()
        .put("type", "candidate")
        .put("candidate", candidate)
        .put("sdpMid", sdpMid)
        .put("sdpMLineIndex", sdpMLineIndex)
        .toString()

    fun error(message: String): String = JSONObject().put("type", "error").put("message", message).toString()

    /** Whether the phone's own answer [sdp] has a picture to send, and in [codec]. */
    fun sends(sdp: String, codec: VideoCodec): Boolean {
        val rtpmap = Regex("a=rtpmap:\\d+ ${codec.sdpName}/90000", RegexOption.IGNORE_CASE)
        return sdp.split(SECTION).any { section ->
            val lines = section.lines()
            lines[0].startsWith("m=video ") && !lines[0].startsWith("m=video 0 ") &&
                ("a=sendonly" in lines || "a=sendrecv" in lines) && lines.any(rtpmap::matches)
        }
    }

    private val SECTION = Regex("(?m)^(?=m=)")
}
