package dev.silas.vmdroid.vm

import dev.silas.vmdroid.avf.isCrosvmArguments
import java.util.concurrent.TimeUnit

/**
 * The VM monitor (crosvm) and its manager (virtmgr) explain failures only in Android's system log.
 * They run under this app's user ID, and an app may read the entries of its own user ID.
 */
object SystemLog {
    private val TAGS = Regex("crosvm|virtmgr|virtualization|rutabaga|virgl|gfxstream|^libc$|^DEBUG$", RegexOption.IGNORE_CASE)
    private val LINE = Regex("""^([VDIWEF])/(.+?)\s*(?:\(\s*\d+\))?: (.*)$""")
    private val NOISE = Regex("""^    [ x]|^esr|_enabled_keys|tagged_addr_ctrl|^\*\*\*|unknown partition|VIRGL_FORMAT_|Graphics API Extensions|vk_common_operations|^    at |^dontcache|renderer\.cpp\(\d+\)\]     |SharedLibrary::open|^Cmdline|^$""")
    private const val LIMIT = 70

    /** Messages of the VM's processes since [sinceMillis], see [select]. Never throws. */
    fun read(sinceMillis: Long, keepArguments: Boolean): List<String> = try {
        val since = "%d.%03d".format(sinceMillis / 1000, sinceMillis % 1000)
        val process = ProcessBuilder("logcat", "-d", "-b", "main,system,crash", "-v", "brief", "-T", since)
            .redirectErrorStream(true).start()
        val lines = process.inputStream.bufferedReader().readLines()
        process.waitFor(5, TimeUnit.SECONDS)
        select(lines, keepArguments).ifEmpty { listOf("no entries from the VM monitor (${lines.size} lines read)") }
    } catch (e: Exception) {
        listOf("not readable: ${e.message}")
    }

    /**
     * The last messages of the VM's processes in [lines]. With [keepArguments], the one that says what crosvm was
     * started with is kept also when it is not among them.
     */
    fun select(lines: List<String>, keepArguments: Boolean = false): List<String> {
        val ofTheVm = lines.mapNotNull { line ->
            val (level, tag, message) = LINE.find(line)?.destructured ?: return@mapNotNull null
            "$level $tag: ${message.take(4000)}".takeIf { TAGS.containsMatchIn(tag) && !NOISE.containsMatchIn(message) }
        }
        val last = ofTheVm.takeLast(LIMIT)
        // What crosvm was started with comes early.
        val arguments = if (keepArguments) ofTheVm.lastOrNull(::isCrosvmArguments) else null
        return if (arguments == null || arguments in last) last else listOf(arguments) + last
    }
}
