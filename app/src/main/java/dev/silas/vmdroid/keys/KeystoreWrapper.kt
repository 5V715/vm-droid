package dev.silas.vmdroid.keys

import android.content.Context
import android.content.pm.PackageManager
import android.security.KeyStoreException
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.UserNotAuthenticatedException
import androidx.biometric.BiometricManager
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.IllegalBlockSizeException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** AES-GCM with a Keystore key that each use has to be confirmed for. Output: IV, then ciphertext. */
class KeystoreWrapper(private val context: Context, private val gate: BiometricGate) : KeyWrapper {
    private val keyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }

    override val canCreate: Boolean
        get() = BiometricManager.from(context)
            .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS

    override fun create() {
        if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)) {
            try {
                generate(strongBox = true)
                return
            } catch (_: GeneralSecurityException) {
                // The TEE below.
            } catch (_: ProviderException) {
                // The TEE below.
            }
        }
        mapped { generate(strongBox = false) }
    }

    private fun generate(strongBox: Boolean) {
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
            .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
            .setInvalidatedByBiometricEnrollment(true)
            .setIsStrongBoxBacked(strongBox)
            .build()
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).apply { init(spec) }.generateKey()
    }

    override suspend fun wrap(plain: ByteArray): ByteArray {
        val cipher = gate.confirm(cipher(Cipher.ENCRYPT_MODE, null))
        return mapped { cipher.iv + cipher.doFinal(plain) }
    }

    override suspend fun unwrap(wrapped: ByteArray): ByteArray {
        if (wrapped.size <= IV_SIZE + TAG_BITS / 8) throw KeyGone()
        val iv = GCMParameterSpec(TAG_BITS, wrapped, 0, IV_SIZE)
        val cipher = gate.confirm(cipher(Cipher.DECRYPT_MODE, iv))
        return mapped { cipher.doFinal(wrapped, IV_SIZE, wrapped.size - IV_SIZE) }
    }

    private fun cipher(mode: Int, iv: GCMParameterSpec?): Cipher = mapped {
        val key = try {
            keyStore.getKey(ALIAS, null) as? SecretKey
        } catch (_: UnrecoverableKeyException) {
            null
        } ?: throw KeyGone()
        Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, key, iv) }
    }

    /** Turns what the Keystore throws into the exceptions [KeyWrapper] promises. */
    private inline fun <T> mapped(use: () -> T): T = try {
        use()
    } catch (_: KeyPermanentlyInvalidatedException) {
        throw KeyGone()
    } catch (_: AEADBadTagException) {
        throw KeyGone() // Damaged, or wrapped by a key that was replaced since.
    } catch (e: IllegalBlockSizeException) {
        // The Keystore wraps all kinds of failures in this one.
        throw if (notAuthenticated(e.cause)) NotConfirmed() else KeyStoreFailed(e)
    } catch (e: GeneralSecurityException) {
        throw KeyStoreFailed(e)
    } catch (e: ProviderException) {
        throw KeyStoreFailed(e)
    }

    private fun notAuthenticated(cause: Throwable?) = cause is UserNotAuthenticatedException ||
        cause is KeyStoreException && cause.numericErrorCode == KeyStoreException.ERROR_USER_AUTHENTICATION_REQUIRED

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val ALIAS = "vmdroid-disk"
        const val IV_SIZE = 12
        const val TAG_BITS = 128
    }
}
