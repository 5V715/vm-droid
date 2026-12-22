package dev.silas.vmdroid

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withResumed
import dev.silas.vmdroid.avf.Setup
import dev.silas.vmdroid.avf.SetupCheck
import dev.silas.vmdroid.ui.VmDroidScreen
import dev.silas.vmdroid.vm.StartFlow
import dev.silas.vmdroid.vm.StartStep
import dev.silas.vmdroid.vm.Starter
import dev.silas.vmdroid.vm.VmService
import dev.silas.vmdroid.vm.VmState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.security.SecureRandom

enum class Page { HOME, SETTINGS, LOG }

/** What the screen shows besides the VM's own state and the start's. */
class UiState {
    var checks by mutableStateOf<List<SetupCheck>>(emptyList())
    var page by mutableStateOf(Page.HOME)

    /** Whether a fingerprint can be used. */
    var fingerprint by mutableStateOf(true)
    var installed by mutableStateOf(false)
    var notice by mutableStateOf<String?>(null)
}

class MainActivity : FragmentActivity() {
    val ui = UiState()
    private val vm by lazy { vmDroid.vm }

    val starter by lazy {
        val app = vmDroid
        Starter(
            StartFlow(app.diskKeys, app.dataDisk, { app.keyWrapper.canCreate }, SecureRandom()),
            mayStart = { app.vm.state.value is VmState.Off && !app.handover.waiting && app.imports.state.value.bytes == null },
            hasImage = { app.image.isInstalled },
        ) { keys ->
            app.handover.offer(keys)
            try {
                VmService.start(this)
            } catch (e: IllegalStateException) {
                app.handover.clear()
                throw e
            }
        }
    }

    private val pickImage = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        // The VM may have been started meanwhile.
        if (uri != null && starter.idle) vmDroid.imports.start(uri)
    }
    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null && starter.idle) share(uri)
    }
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { startVm() }

    private var askedNotifications = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The code and the recovery key: no screenshots, and nothing in the list of recent apps.
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        vmDroid.activity = this
        setContent { VmDroidScreen(this) }
        // An install or a failed start changes what the screen may offer.
        lifecycleScope.launch { vm.state.collect { refreshDisk() } }
    }

    override fun onResume() {
        super.onResume()
        refreshSetup()
    }

    override fun onDestroy() {
        starter.leave()
        if (vmDroid.activity === this) vmDroid.activity = null
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Something may have been copied in another app meanwhile.
        if (hasFocus) vm.checkPhoneClipboard()
    }

    fun refreshSetup() {
        ui.fingerprint = vmDroid.keyWrapper.canCreate
        if (ui.fingerprint && starter.step.value == StartStep.NeedFingerprintSetup) starter.leave()
        refreshDisk()
        lifecycleScope.launch {
            ui.checks = withContext(Dispatchers.IO) { Setup.check(this@MainActivity, vmDroid.avf) }
        }
    }

    private fun refreshDisk() {
        ui.installed = vmDroid.dataDisk.installed
    }

    /** Asks once per app start for notifications, then for the fingerprint. */
    fun startVm() {
        ui.notice = null
        if (!askedNotifications && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            askedNotifications = true
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            lifecycleScope.launch {
                // The prompt needs the activity in front, which it is not yet when Android's own question closes.
                lifecycle.withResumed {}
                starter.start()
            }
        }
    }

    fun recover(typed: String) {
        lifecycleScope.launch { starter.recover(typed) }
    }

    fun chooseImage() = pickImage.launch(arrayOf("application/zip", "application/octet-stream"))

    fun chooseFolder() = pickFolder.launch(null)

    private fun share(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(uri, FOLDER_ACCESS)
        } catch (_: SecurityException) {
            ui.notice = "Android does not allow writing in this folder. Choose another one."
            return
        }
        setSharedFolder(uri.toString())
    }

    /** Null shares nothing. The permission for the previous folder is given back. */
    fun setSharedFolder(folder: String?) {
        val old = vmDroid.settings.current.value.sharedFolder
        vmDroid.settings.update { copy(sharedFolder = folder) }
        if (old == null || old == folder) return
        try {
            contentResolver.releasePersistableUriPermission(Uri.parse(old), FOLDER_ACCESS)
        } catch (_: SecurityException) {
            // Android had taken it away already.
        }
    }

    fun openFingerprintSettings() {
        val enroll = Intent(Settings.ACTION_BIOMETRIC_ENROLL)
            .putExtra(Settings.EXTRA_BIOMETRIC_AUTHENTICATORS_ALLOWED, BiometricManager.Authenticators.BIOMETRIC_STRONG)
        try {
            startActivity(enroll)
        } catch (_: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
        }
    }

    /** Erases everything in Linux. The next start installs it again, with new keys. */
    fun eraseLinux() {
        if (!starter.idle) return
        ui.notice = try {
            vmDroid.dataDisk.erase()
            vmDroid.diskKeys.forget()
            "Linux was erased. Start installs it again."
        } catch (e: IOException) {
            "Linux could not be erased: ${e.message}"
        }
        starter.leave()
        refreshDisk()
        ui.page = Page.HOME
    }

    private companion object {
        const val FOLDER_ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    }
}
