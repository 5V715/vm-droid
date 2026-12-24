package dev.silas.vmdroid

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.system.ErrnoException
import android.system.Os
import androidx.fragment.app.FragmentActivity
import dev.silas.vmdroid.avf.Avf
import dev.silas.vmdroid.keys.BiometricGate
import dev.silas.vmdroid.keys.CopiedKey
import dev.silas.vmdroid.keys.DiskKeys
import dev.silas.vmdroid.keys.KeystoreWrapper
import dev.silas.vmdroid.keys.PhoneClipboard
import dev.silas.vmdroid.vm.DataDisk
import dev.silas.vmdroid.vm.Endpoint
import dev.silas.vmdroid.vm.GuestImage
import dev.silas.vmdroid.vm.ImageImport
import dev.silas.vmdroid.vm.SettingsStore
import dev.silas.vmdroid.vm.StartHandover
import dev.silas.vmdroid.vm.VmController
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

/** Holds what outlives the activity: the VM keeps running when the app is closed. */
class VmDroidApp : Application() {
    val avf by lazy { Avf(this) }
    val image by lazy { GuestImage(File(filesDir, "vm").apply { mkdirs() }) }
    val dataDisk by lazy { DataDisk(image.kernel.parentFile!!) }
    val imports by lazy { ImageImport(image, contentResolver, { vm.log(it) }, settings::forgetBroken) }
    val settings by lazy { SettingsStore(this) { dataDisk.installed } }
    val vm by lazy { VmController(this, avf, image, dataDisk, settings) }

    /** The activity that can ask for the fingerprint, while there is one. */
    var activity: FragmentActivity? = null
    val keyWrapper by lazy { KeystoreWrapper(this, BiometricGate { activity }) }
    val diskKeys by lazy { DiskKeys(keyWrapper, File(filesDir, "disk.key")) }
    val handover = StartHandover()

    /** Outlives the activity, which may be gone when the time is up. */
    val copiedKey by lazy {
        val main = Handler(Looper.getMainLooper())
        CopiedKey(PhoneClipboard(getSystemService(ClipboardManager::class.java)) { activity?.hasWindowFocus() == true }) { delay, action ->
            main.postDelayed(action, delay)
        }
    }

    /** Why Linux cannot be installed now, or null. What an unfinished install left gives its space back. */
    fun spaceProblem(): String? {
        val leftover = try {
            Os.stat(dataDisk.file.path).st_blocks * 512
        } catch (_: ErrnoException) {
            0
        }
        return dataDisk.spaceProblem(image.disk.length(), StatFs(dataDisk.file.parent).availableBytes + leftover)
    }

    /** Whether the activity is resumed. It sets this. */
    val inFront = MutableStateFlow(false)

    /** What browsers reach, while the VM runs. The service sets it. */
    val endpoint = MutableStateFlow<Endpoint?>(null)
}

val Context.vmDroid: VmDroidApp get() = applicationContext as VmDroidApp
