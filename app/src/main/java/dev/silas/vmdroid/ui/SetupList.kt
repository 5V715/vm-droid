package dev.silas.vmdroid.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.silas.vmdroid.MainActivity
import dev.silas.vmdroid.vmDroid

/** What is still missing before Linux can start, and the image, which can always be replaced. */
@Composable
internal fun SetupList(activity: MainActivity) {
    val ui = activity.ui
    if (ui.checks.any { !it.ok }) {
        ui.checks.forEach { check ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ItemTitle(check.title, check.ok)
                if (!check.ok) {
                    check.help?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    check.commands.forEach { Command(it) }
                }
            }
        }
        OutlinedButton(activity::refreshSetup) { Text("Check again") }
    }
    if (!ui.fingerprint) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ItemTitle("Fingerprint", ok = false)
            Text(
                if (ui.installed) {
                    "No fingerprint or other strong biometric can be used right now, so every start needs the recovery key. " +
                        "Set one up in Android's settings to start with it again."
                } else {
                    "Linux is stored encrypted. Your fingerprint or another strong biometric opens it. " +
                        "Set one up in Android's settings first."
                },
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedButton(activity::openFingerprintSettings) { Text("Set up fingerprint") }
        }
    }
    ImageImport(activity)
}

@Composable
private fun ItemTitle(title: String, ok: Boolean) = Text((if (ok) "✓  " else "○  ") + title, fontWeight = FontWeight.Medium)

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
    var confirm by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ItemTitle("Linux image", image.installed)
        val progress = image.bytes
        if (progress != null) {
            Text("Importing, ${progress / 1_000_000} MB", style = MaterialTheme.typography.bodySmall)
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else {
            Text("Choose vm-droid-guest.zip.", style = MaterialTheme.typography.bodySmall)
            image.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            OutlinedButton({ if (image.installed) confirm = true else activity.chooseImage() }) {
                Text(if (image.installed) "Replace image" else "Import image")
            }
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
