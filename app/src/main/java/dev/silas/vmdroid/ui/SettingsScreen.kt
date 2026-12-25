package dev.silas.vmdroid.ui

import android.provider.DocumentsContract
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import dev.silas.vmdroid.MainActivity
import dev.silas.vmdroid.avf.VmSwitch
import dev.silas.vmdroid.input.KeyCodes
import dev.silas.vmdroid.stream.CodecState
import dev.silas.vmdroid.stream.HardwareEncoders
import dev.silas.vmdroid.stream.VideoCodec
import dev.silas.vmdroid.stream.codecState
import dev.silas.vmdroid.vm.GraphicsChoice
import dev.silas.vmdroid.vm.SettingsStore
import dev.silas.vmdroid.vm.THIS_BUILD
import dev.silas.vmdroid.vm.VmState
import dev.silas.vmdroid.vmDroid

private val LAYOUT_NAMES = mapOf(
    "de" to "German", "us" to "English (US)", "gb" to "English (UK)", "ch" to "Swiss", "at" to "Austrian",
)

/**
 * What the VM is made of takes effect with the next start, so it can only be changed while Linux is off. The screen
 * setting and the video codec are the app's own, and can be changed at any time.
 */
@Composable
internal fun ColumnScope.SettingsScreen(activity: MainActivity) {
    val store = activity.vmDroid.settings
    val settings by store.current.collectAsState()
    val broken by store.brokenGpuModes.collectAsState()
    val state by activity.vmDroid.vm.state.collectAsState()
    val off = state is VmState.Off
    Column(
        Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        if (!off) Text("Shut Linux down to change the other settings.")
        activity.ui.notice?.let { NoticeText(it) }
        Choice("Graphics", GraphicsChoice.entries, settings.graphics, off, { it.label }, { it.detail }) { store.update { copy(graphics = it) } }
        if (broken.isNotEmpty()) {
            OutlinedButton(store::forgetBroken, enabled = off) { Text("Try failed GPU modes again") }
        }
        Choice("Memory", SettingsStore.MEMORY_CHOICES, settings.memoryMib, off, { "${it / 1024} GiB" }) { store.update { copy(memoryMib = it) } }
        val lacking = remember { VmSwitch.entries.filter(activity.vmDroid.avf::lacks) }
        SwitchSetting(
            "Give Linux's CPUs priority (experimental)", "Asks Android to run the VM's CPUs at full speed. Uses more battery.",
            settings.cpuPriority, off, VmSwitch.CPU_PRIORITY in lacking,
        ) { store.update { copy(cpuPriority = it) } }
        SwitchSetting(
            "Use huge pages for Linux's memory (experimental)",
            "Asks Android to back the VM's memory with large pages. May make Linux faster; may fail to start on some phones.",
            settings.hugePages, off, VmSwitch.HUGE_PAGES in lacking,
        ) { store.update { copy(hugePages = it) } }
        SwitchSetting(
            "Keep the screen on while a browser is connected (experimental)",
            Wording.KEEP_SCREEN_ON,
            settings.keepScreenOn, enabled = true,
        ) { store.update { copy(keepScreenOn = it) } }
        val encoders = remember { phoneCodecs() }
        Choice(
            "Video codec", VideoCodec.entries, settings.videoCodec, enabled = true, { it.label },
            detail = { Wording.videoCodec(codecState(it, encoders)) },
            note = Wording.VIDEO_CODEC_APPLIES,
            usable = { codecState(it, encoders) == CodecState.AVAILABLE },
        ) { store.update { copy(videoCodec = it) } }
        Choice("Keyboard layout", KeyCodes.LAYOUTS, settings.layout, off, { LAYOUT_NAMES[it] ?: it }) { store.update { copy(layout = it) } }
        Choice(
            "Largest picture", SettingsStore.SIZE_CHOICES, settings.maxWidth to settings.maxHeight, off,
            { (width, height) -> "$width × $height" },
        ) { (width, height) -> store.update { copy(maxWidth = width, maxHeight = height) } }
        if (!activity.ui.installed) {
            Choice("Disk size", SettingsStore.DISK_CHOICES, settings.diskGib, off, { "$it GiB" }) { store.update { copy(diskGib = it) } }
            Text("It cannot be changed after Linux is installed. Only what is used takes space.", style = MaterialTheme.typography.bodySmall)
        }
        SharedFolder(activity, settings.sharedFolder, off)
        if (activity.ui.installed) Reinstall(activity, off)
        Text("Version: $THIS_BUILD", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun <T> Choice(
    title: String, options: List<T>, chosen: T, enabled: Boolean, label: (T) -> String, detail: (T) -> String? = { null },
    note: String? = null, usable: (T) -> Boolean = { true }, onChoose: (T) -> Unit,
) = Column {
    Text(title, fontWeight = FontWeight.Medium)
    note?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    options.forEach { option ->
        val selectable = enabled && usable(option)
        Row(
            Modifier.fillMaxWidth().selectable(option == chosen, selectable, Role.RadioButton) { onChoose(option) }.padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // The whole row takes the tap.
            RadioButton(option == chosen, onClick = null, enabled = selectable)
            Column {
                Text(label(option))
                detail(option)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}

@Composable
private fun SwitchSetting(
    title: String, detail: String, chosen: Boolean, enabled: Boolean, lacking: Boolean = false, onChoose: (Boolean) -> Unit,
) {
    val usable = enabled && !lacking
    Row(
        Modifier.fillMaxWidth().toggleable(chosen, usable, Role.Switch, onChoose),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium)
            Text(detail, style = MaterialTheme.typography.bodySmall)
            if (lacking) Text("Not offered by this Android version.", style = MaterialTheme.typography.bodySmall)
        }
        // The whole row takes the tap.
        Switch(chosen, onCheckedChange = null, enabled = usable)
    }
}

@Composable
private fun SharedFolder(activity: MainActivity, folder: String?, off: Boolean) = Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Text("Shared folder", fontWeight = FontWeight.Medium)
    Text(if (folder == null) "Off" else "${folderName(folder)}, in Linux at ~/Android")
    Text("Files in this folder are outside the encrypted disk", style = MaterialTheme.typography.bodySmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(activity::chooseFolder, enabled = off) { Text("Choose folder") }
        if (folder != null) OutlinedButton({ activity.setSharedFolder(null) }, enabled = off) { Text("Turn off") }
    }
}

/** None if Android will not say: the choices are then all greyed out, and a connection says what is wrong. */
private fun phoneCodecs(): Set<VideoCodec> = try {
    HardwareEncoders.available
} catch (_: RuntimeException) {
    emptySet()
}

/** Such as "Documents/Linux" out of "primary:Documents/Linux". */
private fun folderName(folder: String) =
    DocumentsContract.getTreeDocumentId(folder.toUri()).let { it.substringAfter(':').ifEmpty { it } }

@Composable
private fun Reinstall(activity: MainActivity, off: Boolean) {
    var asking by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Reinstall Linux", fontWeight = FontWeight.Medium)
        Text("Erases everything in Linux. The next start installs it again.", style = MaterialTheme.typography.bodySmall)
        OutlinedButton({ asking = true }, enabled = off) { Text("Reinstall Linux") }
    }
    if (!asking) return
    var typed by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text("Erase everything in Linux?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("All files, programs and settings in Linux are deleted for good. Type erase to confirm.")
                OutlinedTextField(typed, { typed = it }, singleLine = true)
            }
        },
        confirmButton = {
            TextButton({
                asking = false
                activity.eraseLinux()
            }, enabled = Wording.confirmsErase(typed)) { Text("Erase", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton({ asking = false }) { Text("Cancel") } },
    )
}
