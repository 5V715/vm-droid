package dev.silas.vmdroid

import dev.silas.vmdroid.files.FileError
import dev.silas.vmdroid.files.FileInfo
import dev.silas.vmdroid.files.FileServer
import dev.silas.vmdroid.files.FileTree
import dev.silas.vmdroid.link.FileLink
import dev.silas.vmdroid.link.LinkLines
import dev.silas.vmdroid.link.LinkStream
import dev.silas.vmdroid.link.Protocol
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class FileLinkTest {
    private class Stream(bytes: ByteArray) : LinkStream {
        override val input = DataInputStream(ByteArrayInputStream(bytes))
        override val output = ByteArrayOutputStream()
        override fun cancel() = Unit
        override fun close() = Unit
    }

    /** Nothing is in it. */
    private object NoTree : FileTree {
        private fun none(): Nothing = throw FileError(FileError.ENOENT)
        override fun stat(path: String): FileInfo = none()
        override fun list(path: String): List<FileInfo> = none()
        override fun read(path: String, offset: Long, size: Int): ByteArray = none()
        override fun write(path: String, offset: Long, data: ByteArray) = none()
        override fun create(path: String) = none()
        override fun mkdir(path: String) = none()
        override fun delete(path: String) = none()
        override fun rename(path: String, to: String) = none()
        override fun truncate(path: String, size: Long) = none()
    }

    private val log = CopyOnWriteArrayList<String>()
    private val failed = CountDownLatch(1)
    private val lines = LinkLines("shared folder", {
        log += it
        if (it.startsWith("no shared folder: ")) failed.countDown()
    })

    private fun run(connect: (Long) -> LinkStream) {
        val link = FileLink({ true }, connect, { FileServer(NoTree) }, lines)
        link.start()
        assertTrue(failed.await(5, TimeUnit.SECONDS))
        link.close()
    }

    @Test
    fun aProblemOfSeveralLinesIsOneInTheLog() {
        run { throw IOException("connectVsock failed: reset\n\nCaused by:\n    Connection reset") }
        assertEquals(listOf("no shared folder: connectVsock failed: reset"), log)
    }

    @Test
    fun requestsAreAnsweredUntilTheConnectionIsLost() {
        // Too short to be a request.
        val stream = Stream(Protocol.encode(Protocol.FILE_REQUEST, ByteArray(1)))
        run { port ->
            assertEquals(Protocol.FILES_PORT, port)
            stream
        }
        assertEquals(listOf("shared folder is connected", "no shared folder: java.io.EOFException"), log)
        val answer = Protocol.encode(Protocol.FILE_REPLY, byteArrayOf(FileError.EINVAL.toByte()))
        assertArrayEquals(answer, stream.output.toByteArray())
    }
}
