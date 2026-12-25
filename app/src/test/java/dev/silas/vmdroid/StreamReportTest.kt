package dev.silas.vmdroid

import dev.silas.vmdroid.stream.HandedIn
import dev.silas.vmdroid.stream.Limitation
import dev.silas.vmdroid.stream.SelectedPair
import dev.silas.vmdroid.stream.StatsEntry
import dev.silas.vmdroid.stream.StreamHealth
import dev.silas.vmdroid.stream.StreamReport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigInteger

class StreamReportTest {
    private val stats = mapOf(
        "T0" to StatsEntry("transport", mapOf("dtlsState" to "new")),
        "T1" to StatsEntry("transport", mapOf("selectedCandidatePairId" to "P2")),
        "P1" to StatsEntry("candidate-pair", mapOf("localCandidateId" to "L1", "remoteCandidateId" to "R1", "nominated" to true)),
        "P2" to StatsEntry(
            "candidate-pair",
            mapOf(
                "localCandidateId" to "L2", "remoteCandidateId" to "R1",
                "currentRoundTripTime" to 0.0236, "availableOutgoingBitrate" to 8_400_400.0,
            ),
        ),
        "L1" to StatsEntry("local-candidate", mapOf("address" to "192.168.1.5", "port" to 1, "protocol" to "udp")),
        "L2" to StatsEntry("local-candidate", mapOf("address" to "10.202.95.96", "port" to 50801, "protocol" to "udp")),
        "R1" to StatsEntry("remote-candidate", mapOf("address" to "10.202.95.12", "port" to 5)),
        "A" to StatsEntry("outbound-rtp", mapOf("kind" to "audio", "framesSent" to 1L)),
        "V" to video(100),
        "RA" to StatsEntry("remote-inbound-rtp", mapOf("kind" to "audio", "fractionLost" to 0.9)),
        "RV" to StatsEntry("remote-inbound-rtp", mapOf("kind" to "video", "fractionLost" to 0.034)),
    )

    private fun video(framesSent: Long, more: Map<String, Any?> = emptyMap()) = StatsEntry(
        "outbound-rtp",
        mapOf(
            "kind" to "video", "frameWidth" to 1920L, "frameHeight" to 1080L, "framesPerSecond" to 58.0, "framesSent" to framesSent,
            "bytesSent" to BigInteger.TEN, "qualityLimitationReason" to "bandwidth",
        ) + more,
    )

    @Test
    fun theSelectedPairIsTheTransports() {
        assertEquals(SelectedPair("P2", "10.202.95.96", 50801, "udp", "10.202.95.12", 24, 8400), StreamReport().selectedPair(stats))
    }

    @Test
    fun whateverOfThePairIsMissingOrOddIsNull() {
        val report = StreamReport()
        assertNull(report.selectedPair(emptyMap()))
        assertNull("no pair selected", report.selectedPair(stats - "T1"))
        assertNull("its pair is missing", report.selectedPair(stats - "P2"))
        assertNull("an id that is none", report.selectedPair(stats + ("T1" to StatsEntry("transport", mapOf("selectedCandidatePairId" to 5)))))
        assertEquals(SelectedPair("P2", null, null, null, null, 24, 8400), report.selectedPair(stats - "L2" - "R1"))
        val odd = mapOf("localCandidateId" to "L2", "currentRoundTripTime" to "x", "availableOutgoingBitrate" to Double.NaN)
        val candidate = mapOf("address" to 5, "port" to "x", "protocol" to 1)
        assertEquals(
            SelectedPair("P2", null, null, null, null, null, null),
            report.selectedPair(stats + ("P2" to StatsEntry("candidate-pair", odd)) + ("L2" to StatsEntry("local-candidate", candidate))),
        )
    }

    @Test
    fun aReadingHasWhatTheStatisticsSay() {
        assertEquals(
            StreamHealth.Reading(1920, 1080, 58, 5200, Limitation.BANDWIDTH, 24, 8400, 3, handedIn = 60, pair = "P2"),
            StreamReport().reading(stats, 1_000_000.0, 5200, 60),
        )
    }

    /** libwebrtc leaves framesPerSecond out when it is 0, which is when it matters most. */
    @Test
    fun framesAreCountedSoThatAStreamThatStoppedHas0() {
        val report = StreamReport()
        report.reading(stats, 1_000_000.0, 0, null)
        assertEquals(30, report.reading(stats + ("V" to video(160)), 3_000_000.0, 0, null).sentFps)
        val stopped = video(160, mapOf("framesPerSecond" to null))
        assertEquals(0, report.reading(stats + ("V" to stopped), 4_000_000.0, 0, null).sentFps)
        assertEquals("the counter went back", 58, report.reading(stats + ("V" to video(5)), 5_000_000.0, 0, null).sentFps)
    }

    @Test
    fun whateverIsMissingOrOddIsNull() {
        val nothing = StreamHealth.Reading()
        assertEquals(nothing, StreamReport().reading(emptyMap(), 1.0, 0, null))
        val odd = StatsEntry(
            "outbound-rtp",
            mapOf(
                "kind" to "video", "frameWidth" to "wide", "frameHeight" to 0L, "framesSent" to "x",
                "framesPerSecond" to Double.NaN, "bytesSent" to "x", "qualityLimitationReason" to 7,
            ),
        )
        val loss = StatsEntry("remote-inbound-rtp", mapOf("kind" to "video", "fractionLost" to "x"))
        assertEquals(nothing, StreamReport().reading(mapOf("V" to odd, "RV" to loss), 1.0, 0, null))
    }

    @Test
    fun aReasonThatIsNotKnownIsOther() {
        val strange = stats + ("V" to video(1, mapOf("qualityLimitationReason" to "moon")))
        assertEquals(Limitation.OTHER, StreamReport().reading(strange, 1.0, 0, null).limitation)
    }

    @Test
    fun framesHandedInAreTheDifferenceBetweenTwoCounts() {
        val handedIn = HandedIn()
        assertNull("nothing to compare with", handedIn.perSecond(100, 1000))
        assertEquals(60, handedIn.perSecond(160, 2000))
        assertEquals(30, handedIn.perSecond(220, 4000))
        assertEquals(0, handedIn.perSecond(220, 5000))
        assertNull("a new presenter counts from 0", handedIn.perSecond(10, 6000))
        assertNull("no time has passed", handedIn.perSecond(20, 6000))
        assertEquals(5, handedIn.perSecond(25, 7000))
    }
}
