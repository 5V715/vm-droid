package dev.silas.vmdroid.vm

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.ZipInputStream

/** The kernel, initrd and system disk of the VM, kept in the app's private storage. */
class GuestImage(private val directory: File) {
    val kernel = File(directory, "vmlinuz")
    val initrd = File(directory, "initrd.img")
    val disk = File(directory, "rootfs.img")

    val isInstalled: Boolean get() = FILES.all { File(directory, it).isFile }

    /**
     * Installs `vm-droid-guest.zip`. What Linux stores is on the [DataDisk], which this does not touch: the
     * guest updates it from a newer system disk at its next start.
     *
     * Nothing is replaced until the whole zip was read and its checksums matched. Those only find damage: who made the
     * zip is not checked. Returns its SHA-256 in hex, for a person to compare.
     */
    fun install(zip: InputStream, onProgress: (Long) -> Unit = {}): String {
        val staging = File(directory, "incoming")
        staging.deleteRecursively()
        if (!staging.mkdirs()) throw IOException("cannot create $staging")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val source = DigestInputStream(zip, digest)
            val seen = mutableSetOf<String>()
            var total = 0L
            ZipInputStream(source).use { entries ->
                while (true) {
                    val entry = entries.nextEntry ?: break
                    if (entry.name !in FILES || !seen.add(entry.name)) {
                        throw IOException("This is not a VM Droid image (it contains ${entry.name})")
                    }
                    copySparse(entries, File(staging, entry.name)) { written ->
                        total += written
                        onProgress(total)
                    }
                }
                // The entries end before the zip does: its table of contents follows.
                val rest = ByteArray(BLOCK)
                while (source.read(rest) >= 0) Unit
            }
            val missing = FILES - seen
            if (missing.isNotEmpty()) throw IOException("This is not a VM Droid image (${missing.joinToString()} missing)")
            for (name in FILES) {
                if (!File(staging, name).renameTo(File(directory, name))) throw IOException("cannot install $name")
            }
            return HexFormat.of().formatHex(digest.digest())
        } finally {
            staging.deleteRecursively()
        }
    }

    /** Leaves runs of zeros out of the file, so free space in the image costs nothing on the phone. */
    private fun copySparse(input: InputStream, target: File, onBlock: (Int) -> Unit) {
        RandomAccessFile(target, "rw").use { output ->
            val block = ByteArray(BLOCK)
            var position = 0L
            while (true) {
                val count = input.readNBytes(block, 0, BLOCK)
                if (count == 0) break
                if ((0 until count).any { block[it] != 0.toByte() }) {
                    output.seek(position)
                    output.write(block, 0, count)
                }
                position += count
                onBlock(count)
            }
            output.setLength(position)
        }
    }

    companion object {
        val FILES = setOf("vmlinuz", "initrd.img", "rootfs.img")
        private const val BLOCK = 64 * 1024
    }
}
