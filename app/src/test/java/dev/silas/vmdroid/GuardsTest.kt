package dev.silas.vmdroid

import dev.silas.vmdroid.vm.finishesWithin
import dev.silas.vmdroid.web.WebPassword
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.InvalidKeyException
import java.util.concurrent.CountDownLatch
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

class GuardsTest {
    @Test
    fun aHangingEndIsNotWaitedFor() {
        val never = CountDownLatch(1)
        assertFalse(finishesWithin(50, "test") { never.await() })
        never.countDown()
        var done = false
        assertTrue(finishesWithin(5_000, "test") { done = true })
        assertTrue(done)
    }

    private fun key(name: String): SecretKey = SecretKeySpec(name.toByteArray(), "HmacSHA256")

    /** Like a Keystore whose stored key loads but cannot be used. */
    private fun mac(key: SecretKey): ByteArray = key.encoded.also { if (String(it) == "broken") throw InvalidKeyException() }

    @Test
    fun anUnusablePasswordKeyIsReplacedOnce() {
        var made = 0
        val generate = { made++; key("new") }
        assertArrayEquals("good".toByteArray(), WebPassword.derive(key("good"), generate, ::mac))
        assertEquals(0, made)
        assertArrayEquals("new".toByteArray(), WebPassword.derive(key("broken"), generate, ::mac))
        assertArrayEquals("new".toByteArray(), WebPassword.derive(null, generate, ::mac))
        assertEquals(2, made)
        assertThrows(InvalidKeyException::class.java) { WebPassword.derive(key("broken"), { made++; key("broken") }, ::mac) }
        assertEquals("no endless tries", 3, made)
    }
}
