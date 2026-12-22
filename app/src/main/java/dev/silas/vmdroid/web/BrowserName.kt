package dev.silas.vmdroid.web

/** The first match counts: most browsers also claim to be Chrome, and all of those to be Safari. */
private val BROWSERS = listOf(
    "Edg/" to "Edge", "EdgA/" to "Edge", "EdgiOS/" to "Edge", "Edge/" to "Edge",
    "OPR/" to "Opera", "OPiOS/" to "Opera", "OPT/" to "Opera",
    "SamsungBrowser/" to "Samsung Internet",
    "Firefox/" to "Firefox", "FxiOS/" to "Firefox",
    "Chrome/" to "Chrome", "CriOS/" to "Chrome",
    "Safari/" to "Safari",
)

/** Android also says Linux, and iPhones "like Mac OS X". An iPad often claims to be a Mac. */
private val SYSTEMS = listOf(
    "Windows" to "Windows", "Android" to "Android", "iPad" to "iPadOS", "iPhone" to "iOS", "iPod" to "iOS",
    "CrOS" to "ChromeOS", "Mac OS X" to "macOS", "Macintosh" to "macOS", "Linux" to "Linux",
)

/**
 * A name such as "Firefox on Linux" from a browser's `User-Agent`. The browser can claim anything
 * there, and this goes on the phone's screen, so nothing of the text itself is used.
 */
internal fun browserName(userAgent: String?): String {
    fun find(names: List<Pair<String, String>>) = names.firstOrNull { (mark, _) -> userAgent != null && mark in userAgent }?.second
    return "${find(BROWSERS) ?: "Browser"} on ${find(SYSTEMS) ?: "unknown system"}"
}
