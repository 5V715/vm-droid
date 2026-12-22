package dev.silas.vmdroid

import dev.silas.vmdroid.keys.RecoveryKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom

class RecoveryKeyTest {
    @Test
    fun recoveryKeyShape() {
        val random = SecureRandom()
        val key = RecoveryKey.generate(random)
        assertTrue(Regex("([A-HJ-NP-Z2-9]{4}-){7}[A-HJ-NP-Z2-9]{4}").matches(key))
        assertNotEquals(key, RecoveryKey.generate(random))
    }

    @Test
    fun normalizeAcceptsSloppyTyping() {
        val canonical = "ABCD-EFGH-JKLM-NPQR-STUV-WXYZ-2345-6789"
        assertEquals(canonical, RecoveryKey.normalize("abcd efgh-jklmnpqr  stuv-wxyz 2345-6789 \n"))
        assertNull(RecoveryKey.normalize(canonical.dropLast(1)))
        assertNull(RecoveryKey.normalize(canonical + "A"))
        for (wrong in "10OI") assertNull(RecoveryKey.normalize(canonical.dropLast(1) + wrong))
    }
}
