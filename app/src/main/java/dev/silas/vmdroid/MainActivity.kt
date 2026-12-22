package dev.silas.vmdroid

import android.Manifest
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import dev.silas.vmdroid.avf.Setup
import dev.silas.vmdroid.avf.SetupCheck
import dev.silas.vmdroid.ui.VmDroidScreen
import dev.silas.vmdroid.vm.VmState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the screen shows besides the VM's own state. */
class UiState {
    var checks by mutableStateOf<List<SetupCheck>>(emptyList())
    var notice by mutableStateOf<String?>(null)
}

class MainActivity : FragmentActivity() {
    val ui = UiState()
    private val vm by lazy { vmDroid.vm }

    private val pickImage = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        // The VM may have been started from the notification or another window meanwhile.
        if (uri != null && vm.state.value is VmState.Off) vmDroid.imports.start(uri)
    }
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        startVm()
    }

    private var askedNotifications = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent { VmDroidScreen(this) }
    }

    override fun onResume() {
        super.onResume()
        refreshSetup()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Something may have been copied in another app meanwhile.
        if (hasFocus) vm.checkPhoneClipboard()
    }

    fun refreshSetup() {
        lifecycleScope.launch {
            ui.checks = withContext(Dispatchers.IO) { Setup.check(this@MainActivity, vmDroid.avf) }
        }
    }

    /** Asks once per app start for notifications. Starting itself waits for the start flow, which makes the keys. */
    fun startVm() {
        val granted = android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!askedNotifications && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != granted) {
            askedNotifications = true
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            ui.notice = "Starting needs the fingerprint setup that is not built yet"
        }
    }

    fun chooseImage() = pickImage.launch(arrayOf("application/zip", "application/octet-stream"))
}
