package dev.silas.vmdroid

import android.app.Application
import android.content.Context
import dev.silas.vmdroid.avf.Avf
import dev.silas.vmdroid.vm.DataDisk
import dev.silas.vmdroid.vm.GuestImage
import dev.silas.vmdroid.vm.ImageImport
import dev.silas.vmdroid.vm.SettingsStore
import dev.silas.vmdroid.vm.VmController
import java.io.File

/** Holds what outlives the activity: the VM keeps running when the app is closed. */
class VmDroidApp : Application() {
    val avf by lazy { Avf(this) }
    val image by lazy { GuestImage(File(filesDir, "vm").apply { mkdirs() }) }
    val dataDisk by lazy { DataDisk(image.kernel.parentFile!!) }
    val imports by lazy { ImageImport(image, contentResolver, settings::forgetBroken) }
    val settings by lazy { SettingsStore(this) { dataDisk.installed } }
    val vm by lazy { VmController(this, avf, image, dataDisk, settings) }
}

val Context.vmDroid: VmDroidApp get() = applicationContext as VmDroidApp
