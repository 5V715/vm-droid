package dev.silas.vmdroid

import dev.silas.vmdroid.stream.Limitation
import dev.silas.vmdroid.stream.StreamHealth
import org.junit.Assert.assertEquals
import org.junit.Test

class StreamHealthTest {
    private var second = 0
    private val health = StreamHealth { second * 1000L }.also { it.connected() }

    /** Second and line. */
    private val log = mutableListOf<Pair<Int, String>>()

    private val good = StreamHealth.Reading(1920, 1080, 58, 5200, Limitation.NONE, 4, 9000, 0, handedIn = 60)
    private val still = good.copy(sentFps = 1, kbps = 40, handedIn = 0)
    private val slow = good.copy(sentFps = 12, kbps = 900, limitation = Limitation.BANDWIDTH, lostPercent = 7)

    /** Feeds [reading] once a second, for [seconds]. */
    private fun feed(seconds: Int, reading: StreamHealth.Reading) = repeat(seconds) {
        second++
        health.update(reading).forEach { log += second to it }
    }

    private fun starts() = log.map { (second, line) -> second to line.substringBefore(':') }

    @Test
    fun tenSecondsAfterItConnectedTheStreamIsDescribedOnce() {
        feed(9, good)
        assertEquals(emptyList<Any>(), log)
        feed(100, good)
        assertEquals(
            listOf(10 to "Stream: 1920x1080, 58 fps, 5200 kbit/s, limited by nothing, round trip 4 ms, room for 9000 kbit/s"), log,
        )
    }

    @Test
    fun missingValuesAreLeftOut() {
        feed(10, StreamHealth.Reading(width = 1920, sentFps = 30, limitation = Limitation.CPU))
        assertEquals(listOf(10 to "Stream: 30 fps, limited by cpu"), log)
    }

    @Test
    fun withoutAnyValueTheLineWaits() {
        feed(12, StreamHealth.Reading())
        feed(3, StreamHealth.Reading(kbps = 5))
        assertEquals(listOf(13 to "Stream: 5 kbit/s"), log)
    }

    @Test
    fun aNewLimitationIsAChange() {
        feed(30, good)
        feed(30, good.copy(limitation = Limitation.BANDWIDTH))
        assertEquals(listOf(10 to "Stream", 31 to "Stream changed"), starts())
        assertEquals(
            "Stream changed: 1920x1080, 58 fps, 5200 kbit/s, limited by bandwidth, round trip 4 ms, room for 9000 kbit/s", log[1].second,
        )
    }

    @Test
    fun aLimitationThatIsNotSaidIsNoChange() {
        feed(30, good)
        feed(30, good.copy(limitation = null))
        feed(30, good)
        assertEquals(listOf(10 to "Stream"), starts())
    }

    @Test
    fun changesAreSaidAtMostOnceIn10Seconds() {
        feed(30, good)
        repeat(20) {
            feed(1, good.copy(limitation = Limitation.CPU))
            feed(1, good.copy(limitation = Limitation.BANDWIDTH))
        }
        // When 10 seconds have passed, the reason is the one last said. A second later it is the other.
        assertEquals(listOf(10, 31, 42, 53, 64), log.map { it.first })
    }

    @Test
    fun aChangeRightAfterTheFirstLineWaits10Seconds() {
        feed(10, good)
        feed(20, good.copy(limitation = Limitation.CPU))
        assertEquals(listOf(10 to "Stream", 20 to "Stream changed"), starts())
    }

    @Test
    fun lessThanHalfTheRoomIsAChangeByTheAverageOf5Seconds() {
        feed(30, good)
        // Averages 7200, 5400, 3600: the third is below 4500.
        feed(30, good.copy(roomKbps = 0))
        assertEquals(listOf(10 to "Stream", 33 to "Stream changed", 43 to "Stream changed"), starts())
        assertEquals("room for 3600 kbit/s", log[1].second.substringAfterLast(", "))
    }

    @Test
    fun aShortDipOfTheRoomIsNoChange() {
        feed(30, good)
        feed(2, good.copy(roomKbps = 100))
        feed(30, good)
        assertEquals(listOf(10 to "Stream"), starts())
    }

    @Test
    fun moreThanTwiceTheRoomIsAChangeByTheAverageToo() {
        feed(30, good)
        feed(20, good.copy(roomKbps = 18_000))
        assertEquals("exactly twice", listOf(10 to "Stream"), starts())
        feed(20, good.copy(roomKbps = 20_000))
        assertEquals(51 to "Stream changed", starts()[1])
        assertEquals("room for 18400 kbit/s", log[1].second.substringAfterLast(", "))
    }

    @Test
    fun aRoundTripThatBecomesLongAndShortAgainIsAChange() {
        feed(20, good)
        feed(10, good.copy(roundTripMs = 100))
        feed(20, good.copy(roundTripMs = 151))
        feed(10, good.copy(roundTripMs = 60))
        feed(20, good.copy(roundTripMs = 49))
        assertEquals(listOf(10 to "Stream", 31 to "Stream changed", 61 to "Stream changed"), starts())
    }

    @Test
    fun aRoundTripThatWasNeverShortIsNoChange() {
        feed(20, good.copy(roundTripMs = 100))
        feed(20, good.copy(roundTripMs = 200))
        assertEquals(listOf(10 to "Stream"), starts())
    }

    @Test
    fun aStreamThatSendsLessThanHalfFor5SecondsIsSlowOnce() {
        feed(20, good)
        feed(60, slow)
        assertEquals(listOf(10 to "Stream", 21 to "Stream changed", 25 to "Stream is slow"), starts())
        assertEquals(
            "Stream is slow: 1920x1080, 12 fps, 900 kbit/s, limited by bandwidth, round trip 4 ms, room for 9000 kbit/s, 7% lost",
            log[2].second,
        )
    }

    @Test
    fun aStreamThatStoppedIsSlowAndALossThatIsNotKnownIsLeftOut() {
        feed(5, slow.copy(sentFps = 0, lostPercent = null))
        assertEquals(
            listOf(5 to "Stream is slow: 1920x1080, 0 fps, 900 kbit/s, limited by bandwidth, round trip 4 ms, room for 9000 kbit/s"), log,
        )
    }

    @Test
    fun fourSlowSecondsOrHalfTheFramesAreNotSlow() {
        repeat(5) {
            feed(4, good.copy(sentFps = 12))
            feed(1, good)
        }
        feed(20, good.copy(sentFps = 30))
        assertEquals(listOf(10 to "Stream"), starts())
    }

    @Test
    fun aSlowStreamThatRecoveredCanBeSlowAgain() {
        val slowOnly = good.copy(sentFps = 12)
        feed(20, good)
        feed(10, slowOnly)
        // Not long enough: neither line comes.
        feed(9, good)
        feed(10, slowOnly)
        feed(10, good)
        feed(5, slowOnly)
        assertEquals(
            listOf(10 to "Stream", 25 to "Stream is slow", 59 to "Stream recovered", 64 to "Stream is slow"), starts(),
        )
        assertEquals(
            "Stream recovered: 1920x1080, 58 fps, 5200 kbit/s, limited by nothing, round trip 4 ms, room for 9000 kbit/s", log[2].second,
        )
    }

    /** Then nothing shows whether the stream could keep up. */
    @Test
    fun aStillDesktopIsNoRecovery() {
        feed(20, good)
        feed(5, good.copy(sentFps = 12))
        feed(5, good)
        feed(60, still)
        assertEquals(listOf(10 to "Stream", 25 to "Stream is slow"), starts())
        feed(5, good)
        assertEquals(95 to "Stream recovered", starts().last())
    }

    @Test
    fun aStillDesktopSaysNothing() {
        feed(20, good)
        feed(300, still)
        feed(300, still.copy(handedIn = 9, sentFps = 0))
        feed(300, still.copy(handedIn = null))
        assertEquals(listOf(10 to "Stream"), starts())
    }

    @Test
    fun anInterruptionBreaksARowOfSlowSeconds() {
        feed(20, good)
        feed(4, good.copy(sentFps = 12))
        second += 7
        health.connected()
        feed(4, good.copy(sentFps = 12))
        assertEquals("nor does it begin anew", listOf(10 to "Stream"), starts())
    }

    private fun room() = log.last().second.substringAfter("room for ", "none").substringBefore(" kbit/s")

    /** Makes the stream say how it is, by a new limitation. */
    private fun ask(reading: StreamHealth.Reading, limitation: Limitation) = feed(1, reading.copy(limitation = limitation))

    @Test
    fun aRoomThatIsNoLongerKnownIsLeftOutAfter5Seconds() {
        val unknown = good.copy(roomKbps = null)
        feed(20, good)
        feed(3, unknown)
        ask(unknown, Limitation.CPU)
        assertEquals("of the one value left", "9000", room())
        feed(10, unknown.copy(limitation = Limitation.CPU))
        ask(unknown, Limitation.BANDWIDTH)
        assertEquals("none", room())
    }

    @Test
    fun theRoomOfAnotherPathIsNotMixedIn() {
        val usb = good.copy(pair = "usb")
        feed(20, usb)
        ask(usb.copy(pair = "wifi", roomKbps = 6000), Limitation.CPU)
        assertEquals("6000", room())
        // A second without a pair is no change of it.
        feed(10, usb.copy(pair = "wifi", roomKbps = 6000, limitation = Limitation.CPU))
        feed(1, usb.copy(pair = null, roomKbps = null, limitation = Limitation.CPU))
        ask(usb.copy(pair = "wifi", roomKbps = 9000), Limitation.BANDWIDTH)
        assertEquals("6750", room())
    }

    @Test
    fun afterAnInterruptionTheRoomIsComparedOnlyOnceItIsKnownFor5Seconds() {
        feed(20, good)
        health.connected()
        feed(1, good.copy(roomKbps = 100))
        feed(20, good)
        assertEquals("one low second", listOf(10 to "Stream"), starts())
        health.connected()
        feed(10, good.copy(roomKbps = 100))
        assertEquals(listOf(10 to "Stream", 46 to "Stream changed"), starts())
    }

    @Test
    fun theStagesGoWithTheStreamAndStreamChangedLines() {
        val stages = good.copy(stages = "Stream stages: sent 58 fps")
        feed(30, stages)
        feed(30, stages.copy(limitation = Limitation.BANDWIDTH))
        assertEquals(
            listOf(10 to "Stream", 10 to "Stream stages", 31 to "Stream changed", 31 to "Stream stages"), starts(),
        )
        assertEquals("Stream stages: sent 58 fps", log[1].second)
    }

    @Test
    fun theStagesDoNotGoWithSlowAndRecovered() {
        feed(30, good)
        log.clear()
        feed(20, good.copy(sentFps = 12, stages = "Stream stages: sent 12 fps"))
        feed(20, good.copy(stages = "Stream stages: sent 58 fps"))
        assertEquals(listOf("Stream is slow", "Stream recovered"), starts().map { it.second })
    }
}
