package dev.silas.vmdroid.web

import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.GeneralSecurityException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.Date

/**
 * The HTTPS server's self-signed certificate and its key. It names no address: the phone's address
 * changes, and the browser's warning is accepted once per origin whatever the certificate says.
 *
 * [fingerprint] is the SHA-256 of the certificate as `AB:CD:…`, for comparing with what the browser
 * shows before accepting it. [replaced] means that there was a certificate which could not be
 * opened, so browsers that accepted it will warn again, with another fingerprint.
 */
class Certificate private constructor(
    val keyStore: KeyStore,
    val fingerprint: String,
    internal val password: CharArray,
    val replaced: Boolean,
) {

    companion object {
        internal const val ALIAS = "web"
        private const val TYPE = "PKCS12"

        /**
         * The certificate in [file], made first if there is none. A file whose content is damaged
         * or that [password] does not open is replaced: refusing would leave the phone without a
         * server for good. A file that cannot be read is kept, and the [IOException] thrown: that
         * may pass.
         */
        fun loadOrCreate(file: File, password: CharArray): Certificate {
            val own = password.copyOf()
            if (!file.exists()) return create(file, own, replaced = false)
            // Read whole first, so that a failure to read is not taken for bad content.
            val bytes = file.readBytes()
            return open(bytes, own) ?: create(file, own, replaced = true)
        }

        /** Null if [bytes] is not a key store with the certificate that [password] opens. */
        private fun open(bytes: ByteArray, password: CharArray): Certificate? = try {
            val keyStore = KeyStore.getInstance(TYPE)
            keyStore.load(ByteArrayInputStream(bytes), password)
            if (keyStore.getKey(ALIAS, password) == null) null else of(keyStore, password, replaced = false)
        } catch (e: IOException) {
            // What load throws for damaged content and for a wrong password.
            null
        } catch (e: GeneralSecurityException) {
            null
        }

        private fun create(file: File, password: CharArray, replaced: Boolean): Certificate {
            val random = SecureRandom()
            val keys = KeyPairGenerator.getInstance("EC")
                .apply { initialize(ECGenParameterSpec("secp256r1"), random) }
                .generateKeyPair()
            val name = X500Name("CN=VM Droid")
            // A day back, for a computer whose clock is behind.
            val from = ZonedDateTime.now(ZoneOffset.UTC).minusDays(1)
            val builder = JcaX509v3CertificateBuilder(
                name,
                BigInteger(127, random) + BigInteger.ONE,
                Date.from(from.toInstant()),
                Date.from(from.plusYears(10).toInstant()),
                name,
                keys.public,
            )
            val signer = JcaContentSignerBuilder("SHA256withECDSA").build(keys.private)
            val certificate = JcaX509CertificateConverter().getCertificate(builder.build(signer))

            val keyStore = KeyStore.getInstance(TYPE)
            keyStore.load(null, null)
            keyStore.setKeyEntry(ALIAS, keys.private, password, arrayOf(certificate))
            // Written aside and moved, so that a crash cannot leave half a file.
            val partial = File(file.path + ".new")
            partial.outputStream().use {
                keyStore.store(it, password)
                it.fd.sync()
            }
            Files.move(partial.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)
            return of(keyStore, password, replaced)
        }

        private fun of(keyStore: KeyStore, password: CharArray, replaced: Boolean): Certificate {
            val digest = MessageDigest.getInstance("SHA-256").digest(keyStore.getCertificate(ALIAS).encoded)
            return Certificate(keyStore, digest.joinToString(":") { "%02X".format(it) }, password, replaced)
        }
    }
}
