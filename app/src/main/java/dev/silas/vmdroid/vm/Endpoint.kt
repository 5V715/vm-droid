package dev.silas.vmdroid.vm

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.silas.vmdroid.stream.BrowserControl
import dev.silas.vmdroid.stream.NoStream
import dev.silas.vmdroid.stream.Peer
import dev.silas.vmdroid.stream.StreamStats
import dev.silas.vmdroid.web.Addresses
import dev.silas.vmdroid.web.Announcer
import dev.silas.vmdroid.web.Certificate
import dev.silas.vmdroid.web.LocalNetwork
import dev.silas.vmdroid.web.WebPassword
import dev.silas.vmdroid.web.WebServer
import dev.silas.vmdroid.web.login.Codes
import dev.silas.vmdroid.web.login.Sessions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.webrtc.AudioTrackSink
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

/** [fingerprint] is null until the server runs. [problem] says why it does not. */
data class EndpointView(
    val fingerprint: String? = null,
    val problem: String? = null,
    val addresses: List<Addresses.Labelled> = emptyList(),
)

/** Everything a browser reaches of one run of the VM: the web server with its login, and the stream. */
class Endpoint(private val context: Context, private val vm: VmController, settings: SettingsStore) {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val random = SecureRandom()

    val codes = Codes(random, SystemClock::elapsedRealtime)
    val sessions = Sessions(random, SystemClock::elapsedRealtime)

    /** The [vm] outlives this, and is used by the next run as well. */
    private val turn = turns.take().also {
        // What the previous run's stream left behind, if it has not ended yet: from now on it is ignored.
        vm.clipboard.disconnect()
        vm.mic.disconnect()
        vm.setDisplay(null)
    }

    private val control = BrowserControl(
        clipboard = vm.clipboard,
        mic = vm.mic,
        send = { type, payload -> turn.act(false) { vm.send(type, payload) } },
        setDisplay = { mode -> turn.act(Unit) { vm.setDisplay(mode) } },
        limits = { settings.current.value.run { maxWidth to maxHeight } },
        now = SystemClock::elapsedRealtime,
        schedule = { delay, action -> main.postDelayed({ guarded("Late input for Linux", action) }, delay) },
        log = vm::log,
    )

    /** The microphone of this run's browser. */
    private val mic = AudioTrackSink { data, bits, rate, channels, frames, time ->
        if (turn.isCurrent) vm.mic.onData(data, bits, rate, channels, frames, time)
    }

    /** Kept for [start], because the VM's start empties the log after this was made. */
    private var peerProblem: String? = null

    private val network = LocalNetwork()

    /** Null if it cannot even be made. The VM and the web server run without it. */
    private val peer: Peer? = try {
        Peer(
            context, vm.framebuffer, mic, { turn.act(Unit) { vm.setDisplay(null) } }, TurnBridge(turn, control), network,
            { settings.current.value.videoCodec }, vm::log,
        )
    } catch (e: RuntimeException) {
        noPeer(e)
    } catch (e: LinkageError) {
        noPeer(e)
    }
    private val announcer = Announcer(context, vm::log)

    private val play: (ByteArray) -> Unit = { peer?.play(it) }

    /** Only used on [worker]. */
    private var server: WebServer? = null

    val stats: StateFlow<StreamStats?> = peer?.stats ?: MutableStateFlow(null)

    private val mutableView = MutableStateFlow(EndpointView())
    val view: StateFlow<EndpointView> = mutableView

    /** The last line about them. Several threads read the addresses. */
    private val interfacesLogged = AtomicReference<String>()

    private val networks = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = readAddresses()
        override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) = readAddresses()
        override fun onLost(network: Network) = readAddresses()
    }

    /** Returns at once. How it went shows in [view]. */
    fun start() {
        peerProblem?.let(vm::log)
        vm.onSound = play
        // Before the server runs, which answers only on what this finds.
        readAddresses()
        worker.execute(::startServer)
        // Every kind of network, because the log names them all.
        guarded("Watching the networks") {
            connectivity.registerNetworkCallback(NetworkRequest.Builder().clearCapabilities().build(), networks)
        }
        scope.launch {
            var seconds = 0
            while (true) {
                // The phone's own hotspot is no network to ConnectivityManager, so nothing reports it.
                if (seconds++ % ADDRESS_SECONDS == 0) readAddresses()
                delay(1_000)
                codes.tick()
                sessions.tick()
            }
        }
    }

    private fun noPeer(problem: Throwable): Peer? {
        peerProblem = "libwebrtc did not start: ${problem.javaClass.simpleName}: ${problem.message}"
        return null
    }

    private fun startServer() {
        try {
            val certificate = certificate()
            val server = WebServer(certificate, codes, sessions, ::asset, peer ?: NoStream(), network::serves, vm::log)
            server.start(PORT)
            this.server = server
            mutableView.update { it.copy(fingerprint = certificate.fingerprint) }
            announcer.start(PORT)
        } catch (e: Exception) {
            serverFailed(e.message ?: e.javaClass.simpleName)
        } catch (e: LinkageError) {
            // A library that needs something Android does not have.
            serverFailed("${e.javaClass.simpleName}: ${e.message ?: e.cause}")
        }
    }

    /** The VM goes on: it can still be shut down properly. */
    private fun serverFailed(reason: String) {
        val problem = "The web server could not start: $reason"
        vm.log(problem)
        // After a failed announcement the server is there all the same.
        if (server == null) mutableView.update { it.copy(problem = problem) }
    }

    private fun certificate(): Certificate {
        val password = WebPassword.get()
        val certificate = try {
            Certificate.loadOrCreate(File(context.filesDir, "web.p12"), password)
        } finally {
            password.fill('0')
        }
        if (certificate.replaced) vm.log("The web certificate was replaced; browsers will warn once more.")
        vm.log("Web certificate SHA-256: ${certificate.fingerprint}")
        return certificate
    }

    private fun asset(name: String): ByteArray? = try {
        context.assets.open("web/$name").use { it.readBytes() }
    } catch (_: IOException) {
        null
    }

    private fun readAddresses() {
        // If not, the next change or tick asks again.
        val interfaces = network.refresh() ?: return
        val line = Addresses.describe(interfaces)
        if (interfacesLogged.getAndSet(line) != line) vm.log(line)
        mutableView.update { it.copy(addresses = Addresses.labelled(interfaces)) }
    }

    /** Returns at once; the port is free for the next [start], which waits for this. Call it once. */
    fun close() {
        // Fails if this never started.
        guarded("Leaving the networks") { connectivity.unregisterNetworkCallback(networks) }
        // The next run may have set its own.
        if (vm.onSound === play) vm.onSound = {}
        scope.cancel()
        worker.execute {
            // An encoder that hangs must not keep the port, nor the next run waiting.
            val ended = finishesWithin(PEER_TIMEOUT_MS, "stream-end") { guarded("Ending the stream") { peer?.close() } }
            if (!ended) vm.log("The stream did not end in time")
            guarded("Ending the web server") { server?.stop() }
            guarded("Ending the announcement", announcer::stop)
            server = null
        }
    }

    /** One part that fails must not keep the others running. */
    private fun guarded(what: String, action: () -> Unit) = try {
        action()
    } catch (e: Exception) {
        vm.log("$what failed: ${e.javaClass.simpleName}")
    } catch (e: LinkageError) {
        vm.log("$what failed: ${e.javaClass.simpleName}")
    }

    private companion object {
        const val PORT = 8443
        const val ADDRESS_SECONDS = 5
        const val PEER_TIMEOUT_MS = 5_000L

        val turns = Turns()

        /** One for all runs, so that a new server never starts before the last one has freed the port. */
        val worker = Executors.newSingleThreadExecutor { Thread(it, "endpoint").apply { isDaemon = true } }
    }
}
