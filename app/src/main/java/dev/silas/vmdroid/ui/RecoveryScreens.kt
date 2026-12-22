package dev.silas.vmdroid.ui

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.silas.vmdroid.keys.RecoveryKey

// Neither screen uses rememberSaveable: Android would write the recovery key into its saved state.

/** The only time the recovery key is shown. Linux is installed once the person says that they have it. */
@Composable
internal fun ColumnScope.SaveRecoveryKey(key: String, onSaved: () -> Unit, onLeave: () -> Unit) {
    val context = LocalContext.current
    BackHandler(onBack = onLeave)
    Page("Save your recovery key") {
        Text(
            "Your fingerprint opens Linux. If it stops working, for example after you add a new fingerprint, " +
                "only this key opens it. Without it, everything in Linux would be lost.",
        )
        Text("Store it in a password manager or write it down. It is shown only this once.")
        Text("If you saved a recovery key before, it no longer works. Save this one.", fontWeight = FontWeight.Medium)
        Text(
            // Two groups in each line.
            key.split('-').chunked(2).joinToString("\n") { it.joinToString(" - ") },
            fontFamily = FontFamily.Monospace, fontSize = 26.sp, lineHeight = 40.sp, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant).padding(16.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onSaved) { Text("I saved it") }
            OutlinedButton({ copy(context, key) }) { Text("Copy") }
            OutlinedButton(onLeave) { Text("Cancel") }
        }
        Text("If you cancel, nothing is installed, and the next start makes a new key.", style = MaterialTheme.typography.bodySmall)
    }
}

/** Marked as sensitive, so that Android does not show the text when it is copied. */
private fun copy(context: Context, key: String) {
    val clip = ClipData.newPlainText("VM Droid recovery key", key)
    clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}

@Composable
internal fun ColumnScope.TypeRecoveryKey(
    reason: String,
    /** What was typed before the prompt was cancelled. */
    before: String,
    fingerprint: Boolean, onSetUpFingerprint: () -> Unit, onEntered: (String) -> Unit, onLeave: () -> Unit,
) {
    var typed by remember { mutableStateOf(before) }
    var malformed by remember { mutableStateOf(false) }
    BackHandler(onBack = onLeave)
    Page("Enter your recovery key") {
        ErrorText(reason)
        Text("Type the recovery key that you saved when Linux was installed. Nothing in Linux is lost.")
        if (!fingerprint) {
            Text("This opens Linux once. Set up a fingerprint first to avoid typing it again.")
            OutlinedButton(onSetUpFingerprint) { Text("Set up fingerprint") }
        }
        OutlinedTextField(
            typed,
            {
                typed = it
                malformed = false
            },
            Modifier.fillMaxWidth(),
            label = { Text("Recovery key") },
            textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
            isError = malformed,
            supportingText = { Text(if (malformed) RecoveryKey.MALFORMED else "32 letters and digits. Spaces and dashes do not matter.") },
            // A password, so that the keyboard does not learn it.
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
            minLines = 2,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ if (RecoveryKey.normalize(typed) == null) malformed = true else onEntered(typed) }) { Text("Start Linux") }
            OutlinedButton(onLeave) { Text("Cancel") }
        }
    }
}

@Composable
private fun ColumnScope.Page(title: String, content: @Composable ColumnScope.() -> Unit) = Column(
    Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp),
) {
    Text(title, style = MaterialTheme.typography.titleLarge)
    content()
}
