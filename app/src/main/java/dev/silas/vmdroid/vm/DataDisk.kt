package dev.silas.vmdroid.vm

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption

/** The encrypted disk with everything that Linux stores. */
class DataDisk(private val directory: File) {
    val file = File(directory, "data.img")
    private val mark = File(directory, "data.installed")

    /** Whether Linux was installed on it. A disk that then reports to be blank must not be formatted. */
    val installed: Boolean get() = mark.exists()

    /** Makes the disk, blank and sparse. Never replaces one. */
    fun create(sizeBytes: Long) {
        if (!file.createNewFile()) throw IOException("there is a Linux disk already")
        try {
            RandomAccessFile(file, "rw").use { it.setLength(sizeBytes) }
        } catch (e: IOException) {
            file.delete()
            throw e
        }
    }

    /**
     * Makes sure that there is a disk to start with: a new one for an install, and otherwise it only
     * checks. What an unfinished install left is replaced: nothing of the person's is on it, and its
     * size may not be the chosen one. Throws an [IOException] with a message for the person.
     */
    fun prepare(how: DiskOpen, sizeBytes: Long, imageBytes: Long, freeBytes: () -> Long) {
        if (how !is DiskOpen.Install) {
            if (!file.isFile) throw IOException("The Linux disk is missing. Nothing was started.")
            return
        }
        if (installed) throw IOException("Linux is installed already. Nothing was changed.")
        erase()
        val needed = imageBytes + GIB
        val free = freeBytes()
        if (free < needed) {
            // Rounded apart, so that the two never look the same.
            throw IOException(
                "Installing Linux needs ${decimal((needed * 10 + GIB - 1) / GIB)} GiB of free space on the phone, " +
                    "and only ${decimal(free * 10 / GIB)} GiB are free.",
            )
        }
        create(sizeBytes)
    }

    /** Synced, because the disk could be taken for a new one without it. */
    fun markInstalled() {
        FileOutputStream(mark).use { it.fd.sync() }
        FileChannel.open(directory.toPath(), StandardOpenOption.READ).use { it.force(true) }
    }

    /** Deletes everything stored in Linux. The mark goes last, so an interrupted call can be repeated. */
    fun erase() {
        Files.deleteIfExists(file.toPath())
        Files.deleteIfExists(mark.toPath())
    }

    private fun decimal(tenths: Long) = "${tenths / 10}.${tenths % 10}"

    companion object {
        const val GIB = 1L shl 30
    }
}
