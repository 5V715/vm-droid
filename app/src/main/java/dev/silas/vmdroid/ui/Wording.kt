package dev.silas.vmdroid.ui

import dev.silas.vmdroid.link.DiskLink
import dev.silas.vmdroid.stream.CodecState
import dev.silas.vmdroid.stream.StreamStats
import dev.silas.vmdroid.web.login.SessionView
import java.util.Locale

/** A way on after a failed start, next to trying again. */
enum class Offer { INSTALL_AGAIN, RECOVERY_KEY }

/** What the screens say and offer, apart from them because it needs nothing of Android. */
object Wording {
    fun code(digits: String) = digits.chunked(3).joinToString(" ")

    /** Both in milliseconds. A code may be a moment late to be replaced. */
    fun secondsLeft(validUntil: Long, now: Long): Int = ((validUntil - now + 999) / 1000).coerceAtLeast(0).toInt()

    /**
     * Only for a disk that never held anything of the person's may the way on be to erase it. A
     * damaged disk gets no offer: their files may still be there.
     */
    fun offerAfter(problem: String?, installed: Boolean): Offer? = when (problem) {
        DiskLink.UNFINISHED -> Offer.INSTALL_AGAIN.takeIf { !installed }
        DiskLink.WRONG_KEY, DiskLink.WRONG_RECOVERY_KEY -> Offer.RECOVERY_KEY.takeIf { installed }
        else -> null
    }

    /** [progress] is a percentage, and only there while something is copied. */
    fun opening(progress: Int?, installed: Boolean) = when {
        progress == null -> "Opening the disk…"
        installed -> "Updating Linux… $progress %"
        else -> "Installing Linux… $progress %"
    }

    fun browser(session: SessionView?) = when {
        session == null -> "No browser is logged in."
        session.connected -> "Connected: ${session.summary}"
        else -> "Logged in, not connected: ${session.summary}"
    }

    fun stats(stats: StreamStats): String {
        if (stats.width == 0 || stats.height == 0) return "Waiting for the first picture"
        val rate = if (stats.kbps < 1000) "${stats.kbps} kbit/s" else "%.1f Mbit/s".format(Locale.ROOT, stats.kbps / 1000.0)
        val encode = stats.encodeMs?.let { ", %.1f ms to encode".format(Locale.ROOT, it) }.orEmpty()
        return "${stats.width} × ${stats.height}, ${stats.fps} fps, $rate$encode"
    }

    const val SCREEN_KEPT_ON = "The screen stays on while a browser is connected. The phone does not lock meanwhile."

    /** The line under the setting that keeps the screen on. */
    const val KEEP_SCREEN_ON = "Android may run Linux faster while the phone's screen is on. " +
        "The screen is black and at its lowest brightness. The phone does not lock meanwhile. Uses more battery."

    /** Under the title of the video codec setting. */
    const val VIDEO_CODEC_APPLIES = "Applies when a browser connects next."

    /** Why a video codec cannot be chosen, or null. */
    internal fun videoCodec(state: CodecState): String? = when (state) {
        CodecState.AVAILABLE -> null
        CodecState.NO_HARDWARE -> "No hardware encoder on this phone."
        CodecState.NOT_IN_LIBRARY -> "Not supported by this app's video library."
    }

    /** On the black surface, see [ScreenMode]. */
    const val SCREEN_BLACK = "Screen kept on. The phone is not locked. Touch to show VM Droid."

    /** The text of the notification: the connected [browser], or how to get the screen kept on. */
    fun notification(browser: String?, keepScreenOn: Boolean, inFront: Boolean): String? =
        if (browser != null && keepScreenOn && !inFront) "Open VM Droid to keep the screen on" else browser

    fun confirmsErase(typed: String) = typed.trim().equals("erase", ignoreCase = true)
}
