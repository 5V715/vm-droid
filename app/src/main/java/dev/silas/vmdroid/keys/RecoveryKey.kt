package dev.silas.vmdroid.keys

import java.security.SecureRandom

/** The typed fallback for a lost fingerprint key, written down by the user. */
object RecoveryKey {
    /** 32 characters without the look-alikes I, O, 0 and 1: 5 bits each. */
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private const val LENGTH = 32

    const val MALFORMED = "That is not a recovery key."

    /** Marks a copied recovery key, so that the clipboard link does not pass it on to Linux. */
    const val CLIP_LABEL = "VM Droid recovery key"

    /** 160 bits as 8 groups of 4. */
    fun generate(random: SecureRandom): String =
        format(String(CharArray(LENGTH) { ALPHABET[random.nextInt(ALPHABET.length)] }))

    /** The form [generate] gives, or null if [typed] is not a recovery key. */
    fun normalize(typed: String): String? {
        val characters = typed.filterNot { it == '-' || it.isWhitespace() }.uppercase()
        if (characters.length != LENGTH || characters.any { it !in ALPHABET }) return null
        return format(characters)
    }

    private fun format(characters: String) = characters.chunked(4).joinToString("-")
}
