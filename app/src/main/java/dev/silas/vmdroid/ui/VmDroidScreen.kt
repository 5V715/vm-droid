package dev.silas.vmdroid.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.silas.vmdroid.MainActivity
import dev.silas.vmdroid.Notice
import dev.silas.vmdroid.Page
import dev.silas.vmdroid.vm.StartStep
import dev.silas.vmdroid.vm.VmState
import dev.silas.vmdroid.vmDroid

private val Colors = darkColorScheme(
    primary = Color(0xFFFFB454),
    onPrimary = Color(0xFF121726),
    secondaryContainer = Color(0xFF1F4A52),
    background = Color(0xFF07161B),
    surface = Color(0xFF07161B),
    surfaceVariant = Color(0xFF12303A),
    // Clearly red, unlike the amber accent.
    error = Color(0xFFFF6B6B),
    onError = Color(0xFF121726),
)

/** Chooses the screen: what a start asks for goes first, then the page the person opened. */
@Composable
fun VmDroidScreen(activity: MainActivity) {
    val step by activity.starter.step.collectAsState()
    MaterialTheme(colorScheme = Colors) {
        Surface(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize()) {
                Column(Modifier.safeDrawingPadding()) {
                    val now = step
                    val page = activity.ui.page
                    when {
                        now is StartStep.ShowRecoveryKey -> SaveRecoveryKey(
                            now.key, activity.vmDroid.copiedKey, activity.starter::recoveryKeySaved, activity.starter::leave,
                        )
                        now is StartStep.NeedRecoveryKey -> TypeRecoveryKey(
                            now.reason, activity.starter.typed, activity.ui.fingerprint,
                            activity::openFingerprintSettings, activity::recover, activity.starter::leave,
                        )
                        page == Page.SETTINGS -> Subpage(activity, "Settings") { SettingsScreen(activity) }
                        page == Page.LOG -> Subpage(activity, "Log") { LogView(activity) }
                        else -> Home(activity, now)
                    }
                }
                if (activity.ui.screen.black) BlackSurface()
                // Added after the pages' own handlers, so it goes before them.
                if (activity.ui.holdsBack) BackHandler(onBack = activity::wakeByBack)
            }
        }
    }
}

/** Covers everything, also what is behind the system bars. */
@Composable
private fun BlackSurface() = Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
    Text(
        Wording.SCREEN_BLACK, Modifier.padding(24.dp), color = Color(0xFF6B6B6B), textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun ColumnScope.Subpage(activity: MainActivity, title: String, content: @Composable ColumnScope.() -> Unit) {
    val back = { activity.ui.page = Page.HOME }
    BackHandler(onBack = back)
    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        OutlinedButton(back) { Text("Back") }
    }
    content()
}

@Composable
private fun ColumnScope.Home(activity: MainActivity, step: StartStep?) {
    val state by activity.vmDroid.vm.state.collectAsState()
    StatusHeader(activity, state, step)
    Column(
        Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        when (state) {
            is VmState.Off -> SetupList(activity)
            is VmState.Running -> RunningScreen(activity)
            else -> Unit
        }
        Row(Modifier.padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // Also while Linux runs: some settings are not the VM's.
            OutlinedButton({ activity.ui.page = Page.SETTINGS }) { Text("Settings") }
            OutlinedButton({ activity.ui.page = Page.LOG }) { Text("Log") }
        }
    }
}

@Composable
private fun StatusHeader(activity: MainActivity, state: VmState, step: StartStep?) {
    val ui = activity.ui
    val image by activity.vmDroid.imports.state.collectAsState()
    val handedOver by activity.vmDroid.handover.waiting.collectAsState()
    val busy = step == StartStep.Starting || handedOver
    val ready = image.installed && image.bytes == null && ui.checks.isNotEmpty() && ui.checks.all { it.ok } &&
        (ui.fingerprint || ui.installed) && !busy
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title(state, busy, ui.installed), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            when (state) {
                is VmState.Off -> Button(activity::startVm, enabled = ready) { Text("Start") }
                VmState.Stopping -> OutlinedButton({ activity.vmDroid.vm.forceOff() }) { Text("Force off") }
                else -> OutlinedButton({ activity.vmDroid.vm.stop() }) { Text("Shut down") }
            }
        }
        if (state is VmState.Opening) state.progress?.let { LinearProgressIndicator({ it / 100f }, Modifier.fillMaxWidth()) }
        ui.notice?.let { NoticeText(it) }
        if (state is VmState.Off) Problem(activity, state, step) else GraphicsLine(state)
    }
}

private fun title(state: VmState, busy: Boolean, installed: Boolean) = when (state) {
    is VmState.Off -> if (busy) "Starting Linux" else "Linux is off"
    is VmState.Booting -> "Starting Linux"
    is VmState.Opening -> Wording.opening(state.progress, installed)
    is VmState.Running -> if (state.guest == null) "Reconnecting to Linux" else "Linux is running"
    VmState.Stopping -> "Shutting down"
}

/** Why Linux is off, and what can be done about it. What the last tap led to goes before the last run. */
@Composable
private fun Problem(activity: MainActivity, state: VmState.Off, step: StartStep?) {
    val message = when (step) {
        is StartStep.Failed -> step.message
        StartStep.NeedImage -> "Import the Linux image first."
        StartStep.NeedFingerprintSetup -> "Set up a fingerprint first."
        StartStep.Starting -> null
        else -> state.problem.takeIf { activity.ui.notice == null }
    } ?: return
    ErrorText(message)
    if (step != null) return
    when (Wording.offerAfter(state.problem, activity.ui.installed)) {
        // The start itself replaces what the unfinished install left.
        Offer.INSTALL_AGAIN -> OutlinedButton(activity::startVm) { Text("Erase and install again") }
        Offer.RECOVERY_KEY -> OutlinedButton({ activity.starter.askForRecoveryKey(message) }) { Text("Use the recovery key") }
        null -> Unit
    }
}

/** Says what really draws the desktop, as the guest reported it. */
@Composable
private fun GraphicsLine(state: VmState) {
    val (text, problem) = when (state) {
        is VmState.Booting -> "Trying ${state.gpu.label} graphics" to false
        is VmState.Opening -> "Trying ${state.gpu.label} graphics" to false
        is VmState.Running -> {
            val guest = state.guest ?: return
            if (guest.isOld) ErrorText("The Linux image is older than the app. Please import the new one.")
            if (guest.accelerated) "GPU: ${guest.renderer}" to false
            else "No GPU acceleration: ${guest.renderer}" to true
        }
        else -> return
    }
    if (problem) ErrorText(text) else {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
internal fun NoticeText(notice: Notice) =
    if (notice.isError) ErrorText(notice.text) else Text(notice.text, style = MaterialTheme.typography.bodyMedium)

@Composable
internal fun ErrorText(text: String) =
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
