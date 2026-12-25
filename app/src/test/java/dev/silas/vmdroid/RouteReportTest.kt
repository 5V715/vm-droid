package dev.silas.vmdroid

import dev.silas.vmdroid.stream.RouteReport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RouteReportTest {
    private var clock = 0L
    private val report = RouteReport({ clock }) { if (it.startsWith("100.")) "rmnet_data0" else null }
    private fun udp(address: String) = "candidate:842163049 1 udp 2122260223 $address 46154 typ host generation 0 ufrag x"

    @Test
    fun anOfferedAddressIsNamedWithPortAndProtocol() {
        assertEquals("Stream address offered: 10.72.1.1:46154 udp", report.offered(udp("10.72.1.1")))
        assertEquals("Stream address offered: [fd00::2]:46154 udp", report.offered(udp("fd00::2")))
        assertEquals(
            "Stream address offered: 192.168.1.5:40001 tcp",
            report.offered("candidate:1 1 TCP 1518280447 192.168.1.5 40001 typ host tcptype passive"),
        )
    }

    @Test
    fun aHiddenAddressIsReplacedByItsInterface() {
        assertEquals("Stream address offered: rmnet_data0 (address not shown)", report.offered(udp("100.64.0.9")))
    }

    @Test
    fun anAddressThatIsKeptBackIsNamedByItsInterfaceOnly() {
        assertEquals("Stream address kept back: rmnet_data0", report.keptBack(udp("100.64.0.9")))
        // One that the log could name, but does not have to.
        assertEquals("Stream address kept back: not only on the local network", report.keptBack(udp("192.168.1.5")))
        assertNull(report.keptBack("candidate:1"))
        assertEquals(14, (1..30).mapNotNull { report.keptBack(udp("100.64.0.$it")) }.size)
    }

    @Test
    fun whatIsNoCandidateIsNotLogged() {
        for (text in listOf("", "candidate:1", "candidate:1 1 udp 5 10.0.0.1", "a b c d e f g h")) assertNull(report.offered(text))
    }

    @Test
    fun atMost16AddressesAreLogged() {
        val lines = (1..30).mapNotNull { report.offered(udp("10.0.0.$it")) }
        assertEquals(16, lines.size)
    }

    @Test
    fun aFailureIsReportedOnce() {
        assertEquals("Stream connection failed: no route between browser and phone", report.failed())
        assertNull(report.failed())
        clock += 60_000
        assertNull(report.closed())
    }

    /** The page gives up after 15 s, before libwebrtc does. */
    @Test
    fun aConnectionThatNeverCameUpIsAFailure() {
        clock += 14_000
        assertEquals("Stream connection failed: no route between browser and phone", report.closed())
    }

    @Test
    fun aPageThatIsReloadedAtOnceIsNoFailure() {
        clock += 3_000
        assertNull(report.closed())
    }

    @Test
    fun aConnectionThatWasUpIsNoFailureWhenItIsClosed() {
        report.connected()
        clock += 60_000
        assertNull(report.closed())
        // Lost later: there was a route.
        assertEquals("Stream connection failed: the browser cannot be reached any more", report.failed())
    }

    /** DTLS can fail on a route that works. */
    @Test
    fun aConnectionThatFailsAfterIceConnectedDoesNotBlameTheRoute() {
        report.iceConnected()
        clock += 14_000
        assertEquals("Stream connection failed after the route was found", report.closed())
        assertNull(report.failed())
    }

    @Test
    fun iceFailingBeforeTheConnectionCameUpDoesNotBlameTheRouteIfItHadOne() {
        report.iceConnected()
        assertEquals("Stream connection failed after the route was found", report.failed())
    }

    @Test
    fun aReloadRightAfterIceConnectedIsNoFailure() {
        report.iceConnected()
        clock += 3_000
        assertNull(report.closed())
    }

    @Test
    fun aConnectionThatWasUpIsReportedAsLostEvenThoughIceConnected() {
        report.iceConnected()
        report.connected()
        clock += 60_000
        assertNull(report.closed())
        assertEquals("Stream connection failed: the browser cannot be reached any more", report.failed())
    }
}
