package dev.silas.vmdroid.web

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.InvalidKeyException
import java.security.KeyStore
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import java.util.HexFormat
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey

/**
 * The password of the certificate's file: an HMAC by a key that never leaves the Android Keystore, so
 * the file is worth nothing without this phone. It needs no fingerprint, and nothing of it is stored.
 */
object WebPassword {
    private const val PROVIDER = "AndroidKeyStore"
    private const val ALIAS = "vmdroid-web"
    private val LABEL = "VM Droid web certificate".encodeToByteArray()

    /** Always the same while the key exists. Throws an [IOException] if the Keystore fails. */
    fun get(): CharArray = try {
        HexFormat.of().formatHex(derive(stored(), ::generate, ::mac)).toCharArray()
    } catch (e: GeneralSecurityException) {
        throw IOException("the phone's key storage failed", e)
    } catch (e: ProviderException) {
        throw IOException("the phone's key storage failed", e)
    }

    /** A stored key that loads but cannot be used is replaced, once: it would fail on every start. */
    internal fun derive(stored: SecretKey?, generate: () -> SecretKey, mac: (SecretKey) -> ByteArray): ByteArray {
        if (stored != null) {
            try {
                return mac(stored)
            } catch (_: InvalidKeyException) {
                // Replaced below.
            }
        }
        return mac(generate())
    }

    private fun mac(key: SecretKey) = Mac.getInstance("HmacSHA256").apply { init(key) }.doFinal(LABEL)

    /** An unreadable key counts as missing: the certificate is then replaced, instead of there never being a server again. */
    private fun stored(): SecretKey? = try {
        KeyStore.getInstance(PROVIDER).apply { load(null) }.getKey(ALIAS, null) as? SecretKey
    } catch (_: UnrecoverableKeyException) {
        null
    }

    private fun generate(): SecretKey = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, PROVIDER)
        .apply { init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN).build()) }
        .generateKey()
}
