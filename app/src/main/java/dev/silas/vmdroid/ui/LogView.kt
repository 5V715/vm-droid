package dev.silas.vmdroid.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.silas.vmdroid.MainActivity
import dev.silas.vmdroid.vmDroid

/** The newest line is at the bottom. */
@Composable
internal fun ColumnScope.LogView(activity: MainActivity) {
    val lines by activity.vmDroid.vm.log.collectAsState()
    val context = LocalContext.current
    OutlinedButton({
        context.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("VM Droid log", lines.joinToString("\n")))
    }, Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) { Text("Copy log") }
    LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp), reverseLayout = true) {
        items(lines.asReversed()) { Text(it, fontFamily = FontFamily.Monospace, fontSize = 11.sp) }
    }
}
