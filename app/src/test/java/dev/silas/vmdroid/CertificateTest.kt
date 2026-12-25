package dev.silas.vmdroid

import dev.silas.vmdroid.web.Certificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.security.cert.X509Certificate
import java.security.interfaces.ECPublicKey
import java.time.ZoneOffset

class CertificateTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val password = "secret".toCharArray()

    private fun file() = File(folder.root, "web.p12")

    private fun x509(certificate: Certificate) =
        certificate.keyStore.getCertificate(certificate.keyStore.aliases().nextElement()) as X509Certificate

    @Test
    fun certificateIsStableAcrossLoads() {
        val first = Certificate.loadOrCreate(file(), password)
        val second = Certificate.loadOrCreate(file(), password)
        assertFalse(first.replaced)
        assertFalse(second.replaced)
        assertTrue(Regex("([0-9A-F]{2}:){31}[0-9A-F]{2}").matches(first.fingerprint))
        assertEquals(first.fingerprint, second.fingerprint)
        assertEquals(listOf("web.p12"), folder.root.list()!!.toList())
    }

    @Test
    fun certificateIsSelfSignedEcdsaForTenYearsWithoutNames() {
        val x509 = x509(Certificate.loadOrCreate(file(), password))
        assertEquals("CN=VM Droid", x509.subjectX500Principal.name)
        assertEquals(x509.subjectX500Principal, x509.issuerX500Principal)
        assertEquals("SHA256withECDSA", x509.sigAlgName)
        assertEquals(256, (x509.publicKey as ECPublicKey).params.order.bitLength())
        assertNull(x509.subjectAlternativeNames)
        val from = x509.notBefore.toInstant().atOffset(ZoneOffset.UTC)
        assertEquals(from.plusYears(10).toInstant(), x509.notAfter.toInstant())
        x509.checkValidity()
        x509.verify(x509.publicKey)
    }

    @Test
    fun aFileThatCannotBeOpenedIsReplaced() {
        val first = Certificate.loadOrCreate(file(), password)
        val other = Certificate.loadOrCreate(file(), "another".toCharArray())
        assertNotEquals(first.fingerprint, other.fingerprint)
        assertTrue(other.replaced)

        file().writeBytes(ByteArray(10))
        val fresh = Certificate.loadOrCreate(file(), password)
        assertTrue(fresh.replaced)
        assertEquals(fresh.fingerprint, Certificate.loadOrCreate(file(), password).fingerprint)
    }

    @Test
    fun aFileThatCannotBeReadIsKept() {
        // Reading a directory fails as a passing fault of the storage would.
        file().mkdir()
        assertThrows(IOException::class.java) { Certificate.loadOrCreate(file(), password) }
        assertTrue(file().isDirectory)
        assertEquals(listOf("web.p12"), folder.root.list()!!.toList())
    }
}
