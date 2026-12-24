package dev.silas.vmdroid.vm

import dev.silas.vmdroid.avf.HUGE_PAGES_FAILED
import dev.silas.vmdroid.avf.VmSwitch
import dev.silas.vmdroid.avf.passedOnLine

/*
 * What [VmController] logs because of the experimental VM switches. Apart from it, because it needs nothing of Android.
 */

/** The switches that these settings turn on. */
private val VmSettings.switches: List<VmSwitch>
    get() = listOfNotNull(VmSwitch.CPU_PRIORITY.takeIf { cpuPriority }, VmSwitch.HUGE_PAGES.takeIf { hugePages })

/**
 * Logs what the system log has about one boot. [read] gets it, and is to keep crosvm's arguments if its argument is
 * true: with a switch on, they say whether crosvm got it.
 */
internal fun logSystemLines(settings: VmSettings, read: (Boolean) -> List<String>, log: (String) -> Unit) {
    val switches = settings.switches
    val system = read(switches.isNotEmpty())
    system.forEach { log("system: $it") }
    switches.forEach { switch -> passedOnLine(switch, system)?.let(log) }
}

/** What the Log says for a boot that failed before Linux was up, or null. */
internal fun notUpLine(settings: VmSettings): String? =
    HUGE_PAGES_FAILED.takeIf { VmSwitch.HUGE_PAGES in settings.switches }
