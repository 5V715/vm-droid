package dev.silas.vmdroid

import dev.silas.vmdroid.stream.GuestText
import org.junit.Assert.assertEquals
import org.junit.Test

class GuestTextTest {
    private val posts = mutableListOf<() -> Unit>()
    private val delivered = mutableListOf<String>()
    private var tries = 0
    private var takes = true
    private val texts = GuestText({ posts += it }) { tries++; if (takes) delivered += it; takes }

    private fun runPosts() {
        val due = posts.toList()
        posts.clear()
        due.forEach { it() }
    }

    @Test
    fun aFloodOfTextsWaitsAsOneAndTheNewestWins() {
        repeat(100_000) { texts.set("text $it") }
        assertEquals(1, posts.size)
        runPosts()
        assertEquals(listOf("text 99999"), delivered)
        texts.retry()
        assertEquals("not again", 1, tries)
        texts.set("later")
        runPosts()
        assertEquals(listOf("text 99999", "later"), delivered)
    }

    @Test
    fun aTextThatDoesNotFitWaitsUntilItDoesOrANewerOneComes() {
        takes = false
        texts.set("old")
        runPosts()
        texts.retry()
        assertEquals(2, tries)
        texts.set("new")
        runPosts()
        takes = true
        texts.retry()
        texts.retry()
        assertEquals(listOf("new"), delivered)
    }

    /** The guest does not wait for the connection's thread. */
    @Test
    fun aTextThatComesDuringTheDeliveryIsKept() {
        lateinit var texts: GuestText
        texts = GuestText({ posts += it }) { delivered += it; if (it == "first") texts.set("second"); true }
        texts.set("first")
        runPosts()
        runPosts()
        assertEquals(listOf("first", "second"), delivered)
    }

    @Test
    fun withoutATextThereIsNothingToRetry() {
        texts.retry()
        assertEquals(0, tries)
    }
}
