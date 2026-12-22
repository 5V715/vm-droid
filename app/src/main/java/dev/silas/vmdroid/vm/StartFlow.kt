package dev.silas.vmdroid.vm

import dev.silas.vmdroid.keys.DiskKeys
import dev.silas.vmdroid.keys.KeyGone
import dev.silas.vmdroid.keys.KeyStoreFailed
import dev.silas.vmdroid.keys.NotConfirmed
import dev.silas.vmdroid.keys.RecoveryKey
import java.io.IOException
import java.security.SecureRandom

/** Where a start stands before the VM runs. Not data classes, so that printing one never shows a key. */
sealed interface StartStep {
    data object NeedImage : StartStep
    data object NeedFingerprintSetup : StartStep

    /** Shown once. The VM may start only after the person has saved [key]. */
    class ShowRecoveryKey(val key: String) : StartStep
    data object Starting : StartStep
    class NeedRecoveryKey(val reason: String) : StartStep
    class Failed(val message: String) : StartStep
}

/**
 * Decides how a start opens the disk, and gets the keys for it. The keys come with
 * [StartStep.ShowRecoveryKey] and [StartStep.Starting] only, and the caller has to clear them.
 */
class StartFlow(
    private val keys: DiskKeys,
    private val disk: DataDisk,
    /** Whether a fingerprint (a strong biometric) can be used now. */
    private val wrapperCanCreate: () -> Boolean,
    private val random: SecureRandom,
) {
    suspend fun begin(): Pair<StartStep, StartKeys?> = shown {
        when {
            !disk.installed && !wrapperCanCreate() -> StartStep.NeedFingerprintSetup to null
            !disk.installed -> {
                val recovery = RecoveryKey.generate(random)
                StartStep.ShowRecoveryKey(recovery) to StartKeys(DiskOpen.Install(keys.createNew(), recovery))
            }
            // With a broken sensor the prompt could only fail, and never lead to the recovery key.
            !wrapperCanCreate() -> StartStep.NeedRecoveryKey("The fingerprint cannot be used on this phone right now.") to null
            else -> try {
                StartStep.Starting to StartKeys(DiskOpen.Unlock(keys.open()))
            } catch (_: KeyGone) {
                StartStep.NeedRecoveryKey("The fingerprint key is no longer valid.") to null
            }
        }
    }

    /** Without a usable fingerprint the recovery key opens this one start, and nothing is stored. */
    suspend fun withRecoveryKey(typed: String): Pair<StartStep, StartKeys?> = shown {
        val recovery = RecoveryKey.normalize(typed)
            ?: return@shown StartStep.NeedRecoveryKey(RecoveryKey.MALFORMED) to null
        val newKey = if (wrapperCanCreate()) keys.createNew() else null
        StartStep.Starting to StartKeys(DiskOpen.Recover(recovery, newKey))
    }

    /** Turns what the key store throws into a step to show. */
    private inline fun shown(step: () -> Pair<StartStep, StartKeys?>): Pair<StartStep, StartKeys?> = try {
        step()
    } catch (_: NotConfirmed) {
        StartStep.Failed("Not confirmed.") to null
    } catch (_: KeyStoreFailed) {
        StartStep.Failed(KEY_STORE_FAILED) to null
    } catch (_: KeyGone) {
        // While a new key was made, so no other key was lost by it.
        StartStep.Failed(KEY_STORE_FAILED) to null
    } catch (e: IOException) {
        StartStep.Failed("The phone could not store the key: ${e.message ?: "unknown error"}") to null
    }

    private companion object {
        const val KEY_STORE_FAILED = "The phone's key storage failed. Try again, or restart the phone."
    }
}
