package dev.silas.vmdroid.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.silas.vmdroid.MainActivity
import dev.silas.vmdroid.vmDroid
import dev.silas.vmdroid.vm.VmState

private val Colors = darkColorScheme(
    primary = Color(0xFF7FE3D4),
    onPrimary = Color(0xFF00201B),
    secondaryContainer = Color(0xFF1F4A52),
    background = Color(0xFF07161B),
    surface = Color(0xFF07161B),
    surfaceVariant = Color(0xFF12303A),
    error = Color(0xFFFFB59C),
)

/** A temporary screen: set up, import the image, start, shut down, and read the log. */
@Composable
fun VmDroidScreen(activity: MainActivity) {
    MaterialTheme(colorScheme = Colors) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding()) {
                StatusHeader(activity)
                val image by activity.vmDroid.imports.state.collectAsState()
                if (activity.ui.checks.any { !it.ok } || !image.installed || image.bytes != null) {
                    SetupList(activity)
                } else {
                    Column(Modifier.padding(horizontal = 16.dp)) { ImageImport(activity) }
                    LogView(activity)
                }
            }
        }
    }
}

@Composable
private fun StatusHeader(activity: MainActivity) {
    val state by activity.vmDroid.vm.state.collectAsState()
    val image by activity.vmDroid.imports.state.collectAsState()
    val ready = image.installed && image.bytes == null && activity.ui.checks.isNotEmpty() && activity.ui.checks.all { it.ok }
    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title(state), style = MaterialTheme.typography.titleLarge)
            GraphicsLine(state)
            activity.ui.notice?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
        }
        when (state) {
            is VmState.Off -> Button(activity::startVm, enabled = ready) { Text("Start") }
            VmState.Stopping -> OutlinedButton({ activity.vmDroid.vm.forceOff() }) { Text("Force off") }
            else -> OutlinedButton({ activity.vmDroid.vm.stop() }) { Text("Shut down") }
        }
    }
}

private fun title(state: VmState) = when (state) {
    is VmState.Off -> "Linux is off"
    is VmState.Booting -> "Starting Linux"
    is VmState.Opening -> "Opening the Linux disk" + (state.progress?.let { ", $it %" } ?: "")
    is VmState.Running -> if (state.guest == null) "Reconnecting to Linux" else "Linux is running"
    VmState.Stopping -> "Shutting down"
}

/** Says what really draws the desktop, as the guest reported it. */
@Composable
private fun GraphicsLine(state: VmState) {
    val (text, problem) = when (state) {
        is VmState.Off -> (state.problem ?: return) to true
        is VmState.Booting -> "Trying ${state.gpu.label} graphics" to false
        is VmState.Opening -> "Trying ${state.gpu.label} graphics" to false
        is VmState.Running -> {
            val guest = state.guest ?: return
            if (guest.isOld) "The Linux image is older than the app. Please import the new one." to true
            else if (guest.accelerated) "GPU: ${guest.renderer}" to false
            else "No GPU acceleration: ${guest.renderer}" to true
        }
        VmState.Stopping -> return
    }
    Text(
        text, style = MaterialTheme.typography.bodyMedium,
        color = if (problem) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
    )
}

// ---------------------------------------------------------------- setup

@Composable
private fun ColumnScope.SetupList(activity: MainActivity) {
    val ui = activity.ui
    Column(
        Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        ui.checks.forEach { check ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text((if (check.ok) "✓  " else "○  ") + check.title, fontWeight = FontWeight.Medium)
                if (!check.ok) {
                    check.help?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    check.commands.forEach { Command(it) }
                }
            }
        }
        OutlinedButton(activity::refreshSetup) { Text("Check again") }
        ImageImport(activity)
    }
}

@Composable
private fun Command(command: String) {
    SelectionContainer {
        Text(
            command, fontFamily = FontFamily.Monospace, fontSize = 12.sp,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant).padding(10.dp),
        )
    }
}

@Composable
private fun ImageImport(activity: MainActivity) {
    val image by activity.vmDroid.imports.state.collectAsState()
    val state by activity.vmDroid.vm.state.collectAsState()
    var confirm by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text((if (image.installed) "✓  " else "○  ") + "Linux image", fontWeight = FontWeight.Medium)
        val progress = image.bytes
        if (progress != null) {
            Text("Importing, ${progress / 1_000_000} MB", style = MaterialTheme.typography.bodySmall)
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else {
            Text("Choose vm-droid-guest.zip.", style = MaterialTheme.typography.bodySmall)
            image.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            OutlinedButton(
                { if (image.installed) confirm = true else activity.chooseImage() },
                enabled = state is VmState.Off,
            ) { Text(if (image.installed) "Replace image" else "Choose file") }
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Replace the Linux image?") },
            text = { Text("Your files and installed programs stay. Linux is updated from a newer image when it starts.") },
            confirmButton = {
                TextButton({
                    confirm = false
                    activity.chooseImage()
                }) { Text("Choose new image") }
            },
            dismissButton = { TextButton({ confirm = false }) { Text("Cancel") } },
        )
    }
}

// ---------------------------------------------------------------- log

@Composable
private fun ColumnScope.LogView(activity: MainActivity) {
    val lines by activity.vmDroid.vm.log.collectAsState()
    val context = LocalContext.current
    OutlinedButton({
        val text = lines.joinToString("\n")
        context.getSystemService(android.content.ClipboardManager::class.java)
            .setPrimaryClip(android.content.ClipData.newPlainText("VM Droid log", text))
    }, Modifier.padding(12.dp)) { Text("Copy log") }
    LazyColumn(Modifier.weight(1f).padding(horizontal = 12.dp), reverseLayout = true) {
        items(lines.asReversed()) { Text(it, fontFamily = FontFamily.Monospace, fontSize = 11.sp) }
    }
}
