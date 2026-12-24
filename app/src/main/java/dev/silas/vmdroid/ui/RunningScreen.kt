package dev.silas.vmdroid.ui

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.silas.vmdroid.MainActivity
import dev.silas.vmdroid.vm.Endpoint
import dev.silas.vmdroid.vm.EndpointView
import dev.silas.vmdroid.vmDroid
import dev.silas.vmdroid.web.Addresses
import dev.silas.vmdroid.web.login.CodeView
import kotlinx.coroutines.delay

/** How to reach Linux from a browser, and who does. */
@Composable
internal fun RunningScreen(activity: MainActivity) {
    val current by activity.vmDroid.endpoint.collectAsState()
    val endpoint = current ?: return
    val view by endpoint.view.collectAsState()
    view.problem?.let { return ErrorText(it) }
    if (view.fingerprint == null) return Text("Starting the web server…")
    val code by endpoint.codes.current.collectAsState()
    Addresses(view.addresses)
    LoginCode(code, endpoint.codes::allowAgain)
    Browser(activity, endpoint)
    Details(view)
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Text(title, fontWeight = FontWeight.Medium)
    content()
}

@Composable
private fun Addresses(addresses: List<Addresses.Labelled>) = Section("Open in a browser on the same network") {
    if (addresses.isEmpty()) Text("There is no local network to log in from. Connect the phone to Wi-Fi, or turn on its hotspot.")
    addresses.forEach { (host, kind) ->
        // A long address goes below its label.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(kind.label, Modifier.alignByBaseline())
            // Only the address, so that copying it takes nothing else along.
            SelectionContainer(Modifier.alignByBaseline()) {
                Text("https://$host:8443", fontFamily = FontFamily.Monospace, fontSize = 18.sp)
            }
        }
    }
    if (addresses.isNotEmpty()) {
        Text(
            "The browser warns about the certificate once for each address. That is expected: the phone made it itself.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun LoginCode(code: CodeView, onAllow: () -> Unit) = Section("Login code") {
    if (code.blocked) {
        ErrorText("Logins are blocked")
        Text("There were too many wrong codes.", style = MaterialTheme.typography.bodySmall)
        Button(onAllow) { Text("Allow logins") }
    } else {
        Text(Wording.code(code.code), fontFamily = FontFamily.Monospace, fontSize = 52.sp, color = MaterialTheme.colorScheme.primary)
        Text("Valid for ${secondsLeft(code)} s", style = MaterialTheme.typography.bodySmall)
    }
}

/** Counts down while it is on the screen. */
@Composable
private fun secondsLeft(code: CodeView): Int {
    fun left() = Wording.secondsLeft(code.validUntil, SystemClock.elapsedRealtime())
    var seconds by remember(code) { mutableIntStateOf(left()) }
    LaunchedEffect(code) {
        while (true) {
            seconds = left()
            delay(250)
        }
    }
    return seconds
}

@Composable
private fun Browser(activity: MainActivity, endpoint: Endpoint) = Section("Browser") {
    val session by endpoint.sessions.current.collectAsState()
    val stats by endpoint.stats.collectAsState()
    Text(Wording.browser(session))
    val settings by activity.vmDroid.settings.current.collectAsState()
    val inFront by activity.vmDroid.inFront.collectAsState()
    if (screenMode(settings.keepScreenOn, session?.connected == true, inFront, touchedLately = false) != ScreenMode.SYSTEM) {
        Text(Wording.SCREEN_KEPT_ON, style = MaterialTheme.typography.bodySmall)
    }
    stats?.let { Text(Wording.stats(it), style = MaterialTheme.typography.bodySmall) }
    if (session != null) OutlinedButton(endpoint.sessions::end) { Text("Disconnect") }
}

@Composable
private fun Details(view: EndpointView) {
    var open by remember { mutableStateOf(false) }
    TextButton({ open = !open }) { Text(if (open) "Hide details" else "Details") }
    if (open) Section("Certificate fingerprint (SHA-256)") {
        SelectionContainer { Text(view.fingerprint.orEmpty(), fontFamily = FontFamily.Monospace, fontSize = 13.sp) }
        Text(
            "To be sure that you reach this phone, compare it with the certificate that the browser shows before you accept it.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}
