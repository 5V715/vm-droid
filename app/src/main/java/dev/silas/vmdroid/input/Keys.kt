package dev.silas.vmdroid.input

/** Linux key codes (input-event-codes.h), and the keyboard layouts. */
object KeyCodes {
    private val ROWS = mapOf(2 to "1234567890", 16 to "qwertyuiop", 30 to "asdfghjkl", 44 to "zxcvbnm")

    /** The physical key for a letter or digit, for shortcuts such as Ctrl+Z. Null for anything else. */
    fun forShortcut(char: Char, layout: String): Int? {
        var wanted = char.lowercaseChar()
        if (layout in QWERTZ) wanted = when (wanted) {
            'y' -> 'z'
            'z' -> 'y'
            else -> wanted
        }
        for ((first, row) in ROWS) {
            val index = row.indexOf(wanted)
            if (index >= 0) return first + index
        }
        return null
    }

    private val QWERTZ = setOf("de", "at", "ch")

    /** The keyboard layouts that the settings offer. */
    val LAYOUTS = listOf("de", "us", "gb", "ch", "at")

    fun defaultLayout(country: String): String = country.lowercase().takeIf { it in LAYOUTS } ?: "us"
}
