package dev.silas.vmdroid

import dev.silas.vmdroid.stream.PictureWatch
import dev.silas.vmdroid.stream.PictureWatch.Failure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PictureWatchTest {
    private val watch = PictureWatch()

    private fun failAndRetry(times: Int) = repeat(times) {
        assertEquals(Failure.RETRY, watch.failed())
        watch.retrying()
    }

    @Test
    fun aPictureIsStillWhenNoneCameSinceTheLastLook() {
        assertFalse("nothing to repeat", watch.isStill(0))
        assertFalse(watch.isStill(1))
        assertTrue(watch.isStill(1))
        assertTrue("for as long as it lasts", watch.isStill(1))
        assertFalse(watch.isStill(7))
        assertTrue(watch.isStill(7))
        // A new presenter counts from the start.
        assertFalse(watch.isStill(2))
        assertFalse(watch.isStill(0))
        assertFalse(watch.isStill(0))
    }

    @Test
    fun nothingIsRepeatedWhileARestartIsDue() {
        watch.isStill(3)
        watch.failed()
        assertFalse(watch.isStill(3))
        watch.retrying()
        assertTrue(watch.isStill(3))
    }

    @Test
    fun atMostOneRestartIsPending() {
        assertEquals(Failure.RETRY, watch.failed())
        repeat(20) { assertEquals(Failure.ALREADY_DUE, watch.failed()) }
        watch.retrying()
        assertEquals("they were one failure", Failure.RETRY, watch.failed())
    }

    @Test
    fun theFifthFailureInARowIsTheLast() {
        failAndRetry(4)
        assertEquals(Failure.GIVE_UP, watch.failed())
    }

    @Test
    fun anEncodedFrameStartsTheCountAgain() {
        watch.encoded(10)
        failAndRetry(4)
        watch.encoded(11)
        failAndRetry(4)
        // The same number again is not a new frame.
        watch.encoded(11)
        assertEquals(Failure.GIVE_UP, watch.failed())
    }
}
