package dev.silas.vmdroid.link

import java.io.DataInputStream
import java.io.IOException
import java.nio.ByteBuffer

/** Wire format shared with guest/agent/glassvm_agent.py and, for the disk, guest/disk/vmdroid-disk.c. */
object Protocol {
    const val CONTROL_PORT = 7000L
    const val AUDIO_PORT = 7001L
    const val FILES_PORT = 7002L
    const val DISK_PORT = 7003L
    const val MAX_MESSAGE = 8 * 1024 * 1024

    const val INPUT = 1
    const val TEXT = 2
    const val SHUTDOWN = 3
    const val START = 4
    const val STOP = 5

    /** The browser's mouse, which says where it is: events like INPUT, for the absolute pointer. */
    const val ABS_INPUT = 9
    const val HELLO = 16
    const val ERROR = 17

    /** 16-bit stereo at 48 kHz, little endian. Empty when Linux goes silent. */
    const val AUDIO = 18

    /** Text copied on the browser's computer, for Linux's clipboard. */
    const val CLIPBOARD = 6

    // 7 is taken: the guest's agent expects a controller's events there, which this app does not send.

    /** 20 ms of the browser's microphone, 48 kHz 16-bit mono, little endian, on the audio port. */
    const val MIC = 8

    /** A program in Linux started or stopped listening, on the audio port. */
    const val MIC_ON = 22
    const val MIC_OFF = 23

    /** Text copied in Linux, for the clipboard of the browser's computer. */
    const val GUEST_CLIPBOARD = 21

    /** A request of Linux for the shared folder, and the answer, see files/FileServer.kt. */
    const val FILE_REQUEST = 19
    const val FILE_REPLY = 20

    /** On the disk port, before Linux itself starts. The guest says "blank" or "locked". */
    const val DISK_STATE = 24

    /** Install on a blank disk: u16 length and disk key, u16 length and recovery key. */
    const val DISK_FORMAT = 25

    /** The disk key. */
    const val DISK_UNLOCK = 26

    /** u8 percent of an install or update. */
    const val DISK_PROGRESS = 27

    /** Empty when the disk is open, otherwise why it is not. */
    const val DISK_RESULT = 28

    /** u16 length and recovery key, u16 length and new disk key, which may be empty. */
    const val DISK_RECOVER = 29

    /** Only from the browser to the app: u16 width and u16 height of its window. Never sent to the guest. */
    const val SIZE = 30

    /**
     * Only between the browser and the app: a clipboard text in parts, see stream/ClipboardParts.kt.
     * BEGIN is the u32 length of the whole text, END is empty.
     */
    const val CLIPBOARD_BEGIN = 31
    const val CLIPBOARD_PART = 32
    const val CLIPBOARD_END = 33
    const val GUEST_CLIPBOARD_BEGIN = 34
    const val GUEST_CLIPBOARD_PART = 35
    const val GUEST_CLIPBOARD_END = 36

    /** Only from the app to the browser, once a second: how the encoder does, see stream/StreamStats.kt. */
    const val PHONE_STATS = 38

    /** Only from the app to the browser: u8, whether a program in Linux listens (1) or not (0) for a microphone. */
    const val MIC_WANTED = 39

    /** Only from the browser to the app: u8, whether it sends its microphone (1) or not (0). */
    const val MIC_STATE = 40

    /**
     * Only from the app to the browser: u8, the video codec that the settings ask for and that the browser did not
     * offer, so that the picture is H.264: 1 AV1, 2 HEVC, 3 VP9.
     */
    const val VIDEO_FALLBACK = 43

    /** In bytes of UTF-8: the largest clipboard text, and the largest part of one. */
    const val CLIPBOARD_LIMIT = 1024 * 1024
    const val CLIPBOARD_PART_SIZE = 48 * 1024

    class Message(val type: Int, val payload: ByteArray)

    fun read(input: DataInputStream, limit: Int = MAX_MESSAGE): Message {
        val type = input.readUnsignedByte()
        return Message(type, readPayload(input, limit))
    }

    /** What follows the type. A length over [limit] is refused before any room is made for it. */
    fun readPayload(input: DataInputStream, limit: Int): ByteArray {
        val length = input.readInt()
        if (length !in 0..limit) throw IOException("bad message length $length")
        return ByteArray(length).also(input::readFully)
    }

    fun encode(type: Int, payload: ByteArray = ByteArray(0)): ByteArray =
        ByteBuffer.allocate(5 + payload.size).put(type.toByte()).putInt(payload.size).put(payload).array()

    fun start(width: Int, height: Int, fps: Int): ByteArray =
        ByteBuffer.allocate(6).putShort(width.toShort()).putShort(height.toShort()).putShort(fps.toShort()).array()

    fun input(events: List<InputEvent>): ByteArray {
        val buffer = ByteBuffer.allocate(events.size * 8)
        events.forEach { buffer.putShort(it.type.toShort()).putShort(it.code.toShort()).putInt(it.value) }
        return buffer.array()
    }
}

/** One Linux input event (type, code, value). */
data class InputEvent(val type: Int, val code: Int, val value: Int) {
    companion object {
        const val EV_KEY = 1
        const val EV_REL = 2
        const val EV_ABS = 3
    }
}
