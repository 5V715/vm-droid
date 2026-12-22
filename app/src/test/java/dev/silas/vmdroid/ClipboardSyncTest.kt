package dev.silas.vmdroid

import dev.silas.vmdroid.link.ClipboardSync
import dev.silas.vmdroid.link.Protocol
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class ClipboardSyncTest {
    private val linux = mutableListOf<String>()
    private val browser = mutableListOf<String>()
    private var connected = true
    private val sync = ClipboardSync { if (connected) linux.add(it) else false }

    @Before
    fun start() = sync.start()

    private fun open() = sync.connect { browser.add(it) }

    @Test
    fun `passes texts both ways without echo`() {
        open()
        sync.fromBrowser("vom Rechner")
        sync.fromLinux("vom Rechner") // Linux reports what it just got
        sync.fromLinux("aus Linux")
        sync.fromBrowser("aus Linux") // the page reads what it just wrote
        sync.fromBrowser("")
        sync.fromBrowser("x".repeat(Protocol.CLIPBOARD_LIMIT + 1))
        sync.fromLinux("")
        sync.fromLinux("é".repeat(Protocol.CLIPBOARD_LIMIT / 2 + 1))
        assertEquals(listOf("vom Rechner"), linux)
        assertEquals(listOf("aus Linux"), browser)
    }

    @Test
    fun `Linux's last text waits for a browser and goes once`() {
        sync.fromLinux("first")
        sync.fromLinux("second")
        open()
        sync.disconnect()
        open()
        assertEquals(listOf("second"), browser)
    }

    @Test
    fun `a waiting Linux text that the browser has replaced is not sent`() {
        sync.fromLinux("from Linux")
        sync.fromBrowser("newer")
        open()
        assertEquals(emptyList<String>(), browser)
    }

    @Test
    fun `a text for Linux that is away goes when it is back`() {
        connected = false
        sync.fromBrowser("später")
        connected = true
        sync.linuxConnected()
        sync.linuxConnected()
        assertEquals(listOf("später"), linux)
    }

    @Test
    fun `after Linux reconnects the same text goes again`() {
        sync.fromBrowser("a")
        sync.linuxConnected()
        sync.fromBrowser("a")
        assertEquals(listOf("a", "a"), linux)
    }

    @Test
    fun `nothing is kept when the VM ends`() {
        sync.fromLinux("from Linux")
        connected = false
        sync.fromBrowser("for Linux")
        sync.forget()
        connected = true
        sync.linuxConnected()
        open()
        assertEquals(emptyList<String>(), linux + browser)
    }

    /** The page still shows the desktop for a while after the VM ended. */
    @Test
    fun `what arrives after the VM ended is refused, not kept for the next run`() {
        sync.forget()
        connected = false
        sync.fromBrowser("password")
        sync.fromLinux("late")
        connected = true
        sync.linuxConnected()
        sync.start()
        sync.linuxConnected()
        open()
        assertEquals(emptyList<String>(), linux + browser)
        sync.fromBrowser("of the next run")
        assertEquals(listOf("of the next run"), linux)
    }

    @Test
    fun `nothing is taken before the first start`() {
        val idle = ClipboardSync { linux.add(it) }
        idle.fromBrowser("early")
        idle.linuxConnected()
        assertEquals(emptyList<String>(), linux)
    }
}
