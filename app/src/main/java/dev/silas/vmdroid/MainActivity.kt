package dev.silas.vmdroid

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withResumed
import dev.silas.vmdroid.avf.Setup
import dev.silas.vmdroid.avf.SetupCheck
import dev.silas.vmdroid.ui.ScreenKeeper
import dev.silas.vmdroid.ui.ScreenMode
import dev.silas.vmdroid.ui.VmDroidScreen
import dev.silas.vmdroid.vm.StartFlow
import dev.silas.vmdroid.vm.StartStep
import dev.silas.vmdroid.vm.Starter
import dev.silas.vmdroid.vm.VmService
import dev.silas.vmdroid.vm.VmState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.security.SecureRandom

enum class Page { HOME, SETTINGS, LOG }

/** About something the person just did. */
class Notice(val text: String, val isError: Boolean = true)

/** What the screen shows besides the VM's own state and the start's. */
class UiState {
    var checks by mutableStateOf<List<SetupCheck>>(emptyList())
    var page by mutableStateOf(Page.HOME)

    /** Whether a fingerprint can be used. */
    var fingerprint by mutableStateOf(true)
    var installed by mutableStateOf(false)
    var notice by mutableStateOf<Notice?>(null)

    /** What the window does with the phone's screen just now. */
    var screen by mutableStateOf(ScreenMode.SYSTEM)

    /** Whether Back is only to wake the screen. */
    var holdsBack by mutableStateOf(false)
}

class MainActivity : FragmentActivity() {
    val ui = UiState()
    private val vm by lazy { vmDroid.vm }
    private val main = Handler(Looper.getMainLooper())

    private val screen by lazy {
        ScreenKeeper(SystemClock::uptimeMillis, ::refreshScreenLater, ::showScreen, { ui.holdsBack = it }) { vm.log(it) }
    }
    private val refreshScreen = Runnable { screen.refresh() }

    val starter: Starter by lazy {
        val app = vmDroid
        Starter(
            StartFlow(app.diskKeys, app.dataDisk, { app.keyWrapper.canCreate }, SecureRandom(), app::spaceProblem),
            mayStart = { app.vm.state.value is VmState.Off && !app.handover.waiting.value && app.imports.state.value.bytes == null },
            hasImage = { app.image.isInstalled },
        ) { keys ->
            app.handover.offer(keys)
            try {
                VmService.start(this)
            } catch (e: IllegalStateException) {
                app.handover.clear()
                throw e
            }
            // Also if this activity is gone by then: the keys must not stay in memory. The one that is there then says it.
            main.postDelayed({
                if (app.handover.expire(keys)) (app.activity as? MainActivity)?.starter?.notStarted()
            }, HANDOVER_TIMEOUT_MS)
        }
    }

    private val pickImage = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        // The VM may have been started meanwhile.
        if (uri != null && whenIdle("The image was not imported")) vmDroid.imports.start(uri)
    }
    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null && whenIdle("The folder was not changed")) share(uri)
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
        lifecycleScope.launch {
            var wasOff = true
            vm.state.collect { state ->
                val off = state is VmState.Off
                // Why the VM ended is more important than what was said while it ran.
                if (off && !wasOff) ui.notice = null
                wasOff = off
                refreshDisk()
            }
        }
        lifecycleScope.launch { vmDroid.settings.current.collect { screen.keepOn = it.keepScreenOn } }
        lifecycleScope.launch {
            vmDroid.endpoint.collectLatest { endpoint ->
                if (endpoint == null) screen.connected = false
                else endpoint.sessions.current.collect { screen.connected = it?.connected == true }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        vmDroid.inFront.value = true
        screen.inFront = true
        refreshSetup()
    }

    override fun onPause() {
        vmDroid.inFront.value = false
        screen.inFront = false
        super.onPause()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        val wakesOnly = screen.touch(begins = action == MotionEvent.ACTION_DOWN, completed = action == MotionEvent.ACTION_UP)
        return wakesOnly || super.dispatchTouchEvent(event)
    }

    // The activity's own method, which anyone may override. Lint takes it for the library's restricted one.
    @android.annotation.SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val down = event.action == KeyEvent.ACTION_DOWN
        val wakesOnly = screen.key(event.keyCode, down, repeated = event.repeatCount > 0)
        return wakesOnly || super.dispatchKeyEvent(event)
    }

    /** Back, while [UiState.holdsBack]. With Android's predictive Back it is no key event. */
    fun wakeByBack() = screen.back()

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) vmDroid.copiedKey.inFront()
    }

    private fun refreshScreenLater(delayMs: Long) {
        main.removeCallbacks(refreshScreen)
        main.postDelayed(refreshScreen, delayMs)
    }

    /** Only this app's window: the system's brightness settings stay as they are. */
    private fun showScreen(mode: ScreenMode) {
        ui.screen = mode
        if (mode.keptOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply {
            screenBrightness =
                if (mode.dimmed) DIMMED_BRIGHTNESS else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
        // Android otherwise lays a grey veil behind the navigation buttons.
        window.isNavigationBarContrastEnforced = !mode.black
    }

    override fun onDestroy() {
        main.removeCallbacks(refreshScreen)
        starter.leave()
        if (vmDroid.activity === this) vmDroid.activity = null
        super.onDestroy()
    }

    fun refreshSetup() {
        ui.fingerprint = vmDroid.keyWrapper.canCreate
        if (ui.fingerprint && starter.step.value == StartStep.NeedFingerprintSetup) starter.leave()
        refreshDisk()
        lifecycleScope.launch {
            ui.checks = withContext(Dispatchers.IO) { Setup.check(this@MainActivity, vmDroid.avf) }
        }
    }

    /** Whether something may be changed that a start or the running VM uses. If not, says so. */
    private fun whenIdle(otherwise: String): Boolean {
        val idle = starter.idle
        ui.notice = if (idle) null else Notice("$otherwise: Linux is starting or running, or an image is being imported.")
        return idle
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
        ui.notice = null
        lifecycleScope.launch { starter.recover(typed) }
    }

    fun chooseImage() = pickImage.launch(arrayOf("application/zip", "application/octet-stream"))

    fun chooseFolder() = pickFolder.launch(null)

    private fun share(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(uri, FOLDER_ACCESS)
        } catch (_: SecurityException) {
            ui.notice = Notice("Android does not allow writing in this folder. Choose another one.")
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
            contentResolver.releasePersistableUriPermission(old.toUri(), FOLDER_ACCESS)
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
        ui.page = Page.HOME
        if (!whenIdle("Linux was not erased")) return
        ui.notice = try {
            vmDroid.dataDisk.erase()
            vmDroid.diskKeys.forget()
            Notice("Linux was erased. Start installs it again.", isError = false)
        } catch (e: IOException) {
            Notice("Linux could not be erased: ${e.message}")
        }
        starter.leave()
        refreshDisk()
    }

    private companion object {
        const val HANDOVER_TIMEOUT_MS = 30_000L
        const val DIMMED_BRIGHTNESS = 0.01f
        const val FOLDER_ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    }
}
