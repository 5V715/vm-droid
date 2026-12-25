package dev.silas.vmdroid.stream

/**
 * The media streams that the tracks belong to. Different ones, because a browser delays the picture to match
 * the sound of the same stream.
 */
internal object StreamIds {
    const val PICTURE = "vmdroid"
    const val SOUND = "vmdroid-sound"
}
