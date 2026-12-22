package dev.silas.vmdroid.input

/** Linux key codes (input-event-codes.h) for the on-screen keys and shortcuts. */
enum class Key(val code: Int) {
    ESC(1), BACKSPACE(14), TAB(15), ENTER(28), CTRL(29), SHIFT(42), ALT(56), SPACE(57),
    HOME(102), UP(103), PAGE_UP(104), LEFT(105), RIGHT(106), END(107), DOWN(108), PAGE_DOWN(109),
    DELETE(111), SUPER(125),
    F1(59), F2(60), F3(61), F4(62), F5(63), F6(64), F7(65), F8(66), F9(67), F10(68), F11(87), F12(88),
}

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

    /** Layouts offered in the settings. */
    val LAYOUTS = listOf("de", "us", "gb", "ch", "at")

    fun defaultLayout(country: String): String = country.lowercase().takeIf { it in LAYOUTS } ?: "us"
}
