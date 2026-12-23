package dev.silas.vmdroid

import dev.silas.vmdroid.stream.MicWanted
import org.junit.Assert.assertEquals
import org.junit.Test

class MicWantedTest {
    private val posts = mutableListOf<() -> Unit>()
    private val delivered = mutableListOf<List<Byte>>()
    private var tries = 0
    private var takes = true
    private val wanted = MicWanted({ posts += it }) { tries++; if (takes) delivered += it.toList(); takes }

    private fun message(value: Int) = listOf<Byte>(39, 0, 0, 0, 1, value.toByte())
    private fun runPosts() {
        val due = posts.toList()
        posts.clear()
        due.forEach { it() }
    }

    @Test
    fun aFloodOfChangesWaitsAsOnePostAndTheLastOneWins() {
        repeat(100_001) { wanted.set(it % 2 == 0) }
        assertEquals(1, posts.size)
        runPosts()
        assertEquals(listOf(message(1)), delivered)
        wanted.set(false)
        runPosts()
        assertEquals("a later change gets a post of its own", listOf(message(1), message(0)), delivered)
    }

    @Test
    fun whatTheBrowserHasIsNotSentAgain() {
        wanted.set(false)
        runPosts()
        wanted.set(true)
        wanted.set(false)
        runPosts()
        wanted.retry()
        assertEquals(listOf(message(0)), delivered)
    }

    @Test
    fun aRefusedOneIsTriedAgainWithTheValueOfThen() {
        takes = false
        wanted.set(true)
        runPosts()
        wanted.retry()
        assertEquals(2, tries)
        assertEquals("no post for that", 0, posts.size)
        takes = true
        wanted.retry()
        wanted.retry()
        assertEquals(listOf(message(1)), delivered)
        takes = false
        wanted.set(false)
        runPosts()
        wanted.set(true)
        runPosts()
        takes = true
        wanted.retry()
        assertEquals("the browser still has the right one", listOf(message(1)), delivered)
    }

    @Test
    fun beforeAnyValueThereIsNothingToRetry() {
        wanted.retry()
        assertEquals(0, tries)
    }
}
