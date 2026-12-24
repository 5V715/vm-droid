package dev.silas.vmdroid

import dev.silas.vmdroid.ui.ScreenKeeper
import dev.silas.vmdroid.ui.ScreenMode
import dev.silas.vmdroid.ui.Wording
import dev.silas.vmdroid.ui.screenMode
import dev.silas.vmdroid.vm.SettingsStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenModeTest {
    @Test
    fun `the screen is left alone unless the setting, a browser and the app in front come together`() {
        val both = listOf(false, true)
        for (setting in both) for (connected in both) for (inFront in both) for (touched in both) {
            val expected = when {
                !(setting && connected && inFront) -> ScreenMode.SYSTEM
                touched -> ScreenMode.BRIGHT
                else -> ScreenMode.DIMMED
            }
            assertEquals("$setting $connected $inFront $touched", expected, screenMode(setting, connected, inFront, touched))
        }
    }
}

class ScreenBlackTest {
    @Test
    fun `the black surface is there only while the screen is kept on and dimmed`() {
        val both = listOf(false, true)
        for (setting in both) for (connected in both) for (inFront in both) for (touched in both) {
            val mode = screenMode(setting, connected, inFront, touched)
            val active = setting && connected && inFront
            val inputs = "$setting $connected $inFront $touched"
            assertEquals(inputs, active && !touched, mode.black)
            assertEquals(inputs, active && !touched, mode.dimmed)
            assertEquals(inputs, active, mode.keptOn)
        }
    }
}

class ScreenKeeperTest {
    private var now = 1_000L
    private var again: Long? = null
    private val shown = mutableListOf<ScreenMode>()
    private val lines = mutableListOf<String>()
    private val keeper = ScreenKeeper({ now }, { again = it }, { shown += it }, { lines += it })

    private fun active() {
        keeper.keepOn = true
        keeper.inFront = true
        keeper.connected = true
    }

    /** Lets the time pass after which the keeper wanted to be asked again. */
    private fun wake() {
        now += checkNotNull(again)
        again = null
        keeper.refresh()
    }

    @Test
    fun `nothing is shown or said while the screen is left alone`() {
        keeper.keepOn = true
        keeper.inFront = true
        keeper.touch(begins = true)
        keeper.refresh()
        assertEquals(emptyList<ScreenMode>(), shown)
        assertEquals(emptyList<String>(), lines)
    }

    @Test
    fun `a touch on the black screen is only for waking it, the next one reaches the app`() {
        active()
        assertTrue(keeper.touch(begins = true))
        assertEquals(ScreenMode.BRIGHT, shown.last())
        // The rest of that gesture too.
        assertTrue(keeper.touch(begins = false))
        assertFalse(keeper.touch(begins = true))
        assertFalse(keeper.touch(begins = false))
    }

    @Test
    fun `touches reach the app while the screen is left alone`() {
        assertFalse(keeper.touch(begins = true))
        assertFalse(keeper.touch(begins = false))
    }

    @Test
    fun `a gesture that goes on keeps the screen bright, and dimming in its middle does not take it away`() {
        active()
        keeper.touch(begins = true)
        keeper.touch(begins = true)
        now += 9_000
        keeper.touch(begins = false)
        now += 9_000
        keeper.refresh()
        assertEquals(ScreenMode.BRIGHT, shown.last())
        wake()
        assertEquals(ScreenMode.DIMMED, shown.last())
        assertFalse(keeper.touch(begins = false))
    }

    @Test
    fun `dims when a browser connects and lets go when it leaves`() {
        active()
        keeper.connected = false
        assertEquals(listOf(ScreenMode.DIMMED, ScreenMode.SYSTEM), shown)
        assertEquals(listOf("Screen: kept on (dimmed)", "Screen: no longer kept on"), lines)
    }

    @Test
    fun `lets go when the app is not in front, and when the setting is turned off`() {
        active()
        keeper.inFront = false
        keeper.inFront = true
        keeper.keepOn = false
        assertEquals(listOf(ScreenMode.DIMMED, ScreenMode.SYSTEM, ScreenMode.DIMMED, ScreenMode.SYSTEM), shown)
        assertEquals(4, lines.size)
    }

    @Test
    fun `a touch gives normal brightness for 10 seconds`() {
        active()
        keeper.touch(begins = true)
        assertEquals(ScreenMode.BRIGHT, shown.last())
        assertEquals(10_000L, again)
        wake()
        assertEquals(listOf(ScreenMode.DIMMED, ScreenMode.BRIGHT, ScreenMode.DIMMED), shown)
        // Brightness is no change of whether the screen is kept on.
        assertEquals(listOf("Screen: kept on (dimmed)"), lines)
    }

    @Test
    fun `the 10 seconds count from the last touch`() {
        active()
        keeper.touch(begins = true)
        now += 6_000
        keeper.touch(begins = true)
        now += 4_000
        keeper.refresh()
        assertEquals(ScreenMode.BRIGHT, shown.last())
        assertEquals(6_000L, again)
        wake()
        assertEquals(ScreenMode.DIMMED, shown.last())
    }

    @Test
    fun `a browser that connects right after a touch finds the screen bright for the rest of the time`() {
        keeper.touch(begins = true)
        now += 3_000
        active()
        assertEquals(listOf(ScreenMode.BRIGHT), shown)
        assertEquals(7_000L, again)
        assertEquals(listOf("Screen: kept on (dimmed)"), lines)
    }
}

class ScreenWordsTest {
    private val hint = "Open VM Droid to keep the screen on"

    @Test
    fun `the notification asks to open the app only when that would keep the screen on`() {
        val browser = "Firefox on Linux, 192.168.1.2"
        assertEquals(hint, Wording.notification(browser, keepScreenOn = true, inFront = false))
        assertEquals(browser, Wording.notification(browser, keepScreenOn = true, inFront = true))
        assertEquals(browser, Wording.notification(browser, keepScreenOn = false, inFront = false))
        assertEquals(null, Wording.notification(null, keepScreenOn = true, inFront = false))
    }
}

class StoredKeepScreenOnTest {
    @Test
    fun `settings stored before the switch existed are read, with it off`() {
        assertFalse(SettingsStore.read(preferences(mapOf("memory" to 4096))).keepScreenOn)
        assertTrue(SettingsStore.read(preferences(mapOf("keep screen on" to true))).keepScreenOn)
    }

    @Test
    fun `it is no setting of the VM`() {
        val off = SettingsStore.read(preferences(emptyMap()))
        assertEquals(off.vm, off.copy(keepScreenOn = true).vm)
    }
}
