package dev.silas.vmdroid

import dev.silas.vmdroid.link.DiskLink
import dev.silas.vmdroid.stream.StreamStats
import dev.silas.vmdroid.ui.Offer
import dev.silas.vmdroid.ui.Wording
import dev.silas.vmdroid.web.login.SessionView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WordingTest {
    @Test
    fun theCodeIsGrouped() {
        assertEquals("123 456", Wording.code("123456"))
        assertEquals("000 007", Wording.code("000007"))
    }

    @Test
    fun secondsAreRoundedUpAndStayInRange() {
        assertEquals(60, Wording.secondsLeft(70_000, 10_000))
        assertEquals(1, Wording.secondsLeft(10_001, 10_000))
        assertEquals(0, Wording.secondsLeft(10_000, 10_000))
        assertEquals("the tick is late", 0, Wording.secondsLeft(9_000, 10_000))
    }

    @Test
    fun onlyAnUnfinishedInstallOffersToErase() {
        assertEquals(Offer.INSTALL_AGAIN, Wording.offerAfter(DiskLink.UNFINISHED, installed = false))
        assertNull(Wording.offerAfter(DiskLink.UNFINISHED, installed = true))
        for (installed in listOf(true, false)) {
            assertNull(Wording.offerAfter(DiskLink.DAMAGED, installed))
            assertNull(Wording.offerAfter("No GPU mode worked. See the log.", installed))
            assertNull(Wording.offerAfter(null, installed))
        }
    }

    @Test
    fun aKeyThatDoesNotFitOffersTheRecoveryKey() {
        assertEquals(Offer.RECOVERY_KEY, Wording.offerAfter(DiskLink.WRONG_KEY, installed = true))
        assertEquals(Offer.RECOVERY_KEY, Wording.offerAfter(DiskLink.WRONG_RECOVERY_KEY, installed = true))
        assertNull(Wording.offerAfter(DiskLink.WRONG_KEY, installed = false))
    }

    @Test
    fun openingSaysWhatTakesSoLong() {
        assertEquals("Opening the disk…", Wording.opening(null, installed = false))
        assertEquals("Opening the disk…", Wording.opening(null, installed = true))
        assertEquals("Installing Linux… 0 %", Wording.opening(0, installed = false))
        assertEquals("Updating Linux… 42 %", Wording.opening(42, installed = true))
    }

    @Test
    fun whoIsConnected() {
        assertEquals("No browser is logged in.", Wording.browser(null))
        assertEquals("Connected: Firefox, 192.168.1.5", Wording.browser(SessionView("Firefox", "192.168.1.5", true)))
        assertEquals("Logged in, not connected: Firefox, 192.168.1.5", Wording.browser(SessionView("Firefox", "192.168.1.5", false)))
        assertEquals("Firefox, 192.168.1.5", Wording.notification(SessionView("Firefox", "192.168.1.5", true)))
        assertNull(Wording.notification(SessionView("Firefox", "192.168.1.5", false)))
        assertNull(Wording.notification(null))
    }

    @Test
    fun statistics() {
        assertEquals("1920 × 1080, 60 fps, 5.3 Mbit/s", Wording.stats(StreamStats(1920, 1080, 60, 5_250)))
        assertEquals("1920 × 1080, 1 fps, 80 kbit/s", Wording.stats(StreamStats(1920, 1080, 1, 80)))
        assertEquals("Waiting for the first picture", Wording.stats(StreamStats(0, 0, 0, 0)))
    }

    @Test
    fun onlyTheTypedWordErases() {
        assertEquals(true, Wording.confirmsErase(" Erase "))
        assertEquals(false, Wording.confirmsErase("eras"))
        assertEquals(false, Wording.confirmsErase(""))
    }
}
