package dev.silas.vmdroid.web

import dev.silas.vmdroid.vm.startOrCleanUp
import dev.silas.vmdroid.web.login.CodeAnswer
import dev.silas.vmdroid.web.login.Codes
import dev.silas.vmdroid.web.login.Sessions
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLDecodeException
import io.ktor.http.decodeURLPart
import io.ktor.http.decodeURLQueryComponent
import io.ktor.http.parseUrlEncodedParameters
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.application.install
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.applicationEnvironment
import io.ktor.server.engine.embeddedServer
import io.ktor.server.engine.sslConnector
import io.ktor.server.netty.Netty
import io.ktor.server.request.contentLength
import io.ktor.server.request.receiveChannel
import io.ktor.server.request.uri
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.utils.io.readRemaining
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import io.netty.channel.Channel
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelOutboundHandlerAdapter
import io.netty.channel.ChannelPipeline
import io.netty.channel.ChannelPromise
import io.netty.handler.codec.http.HttpResponse
import io.netty.handler.timeout.ReadTimeoutHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel as Queue
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.io.readByteArray
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The phone's HTTPS server: the page, the login with a one-time code, and the WebSocket over which
 * the page and the WebRTC peer find each other. Whoever is on the same network can reach it, so
 * everything a request carries is untrusted.
 *
 * The socket is open on every interface, also on mobile data, a VPN and the VM's own network. [serves] gets a
 * connection's address on this phone and its caller's, if that is known. If it refuses them, the connection is
 * closed before TLS begins, and nothing about it is logged.
 *
 * [assets] returns the page's file of that name, or null. [log] gets messages without secrets: no
 * code, token or request content.
 *
 * Anyone can also just connect and say nothing: a connection that sends nothing for [readTimeout]
 * is closed, and no more than [maxConnections] are open at once.
 */
class WebServer(
    private val certificate: Certificate,
    private val codes: Codes,
    private val sessions: Sessions,
    private val assets: (String) -> ByteArray?,
    private val signalling: Signalling,
    private val serves: (here: InetAddress, caller: InetAddress?) -> Boolean,
    private val log: (String) -> Unit,
    private val readTimeout: Duration = 30.seconds,
    private val maxConnections: Int = 64,
) {
    /** The open connections by the client's address and port. */
    private val channels = ConcurrentHashMap<Pair<String, Int>, Channel>()
    private val accepted = AtomicInteger()

    internal val connections get() = accepted.get()

    /** Where the end of a session is watched for; tests make it miss that. */
    internal var watcher: CoroutineDispatcher = Dispatchers.Default

    /** One `/signal` socket. [close] closes it; [cutOff] does so if that has not worked in time. */
    private class Socket(val token: String, private val cutOff: () -> Unit) {
        val outbox = Queue<String>(OUTBOX_SIZE)

        fun send(text: String) {
            val sent = outbox.trySend(text)
            // A browser that does not read loses the connection, not single messages.
            if (sent.isFailure) close()
        }

        fun close() {
            // True only the first time.
            if (outbox.close()) cutOff()
        }
    }

    /** Guards [active] and [stopped], and keeps the calls to [signalling] one after another. */
    private val lock = Any()
    private var active: Socket? = null
    private var stopped = false
    private var engine: EmbeddedServer<*, *>? = null

    /**
     * Binds the IPv4 wildcard address, so an address that comes or goes needs no new socket. Whether Android then
     * also takes connections to the IPv6 addresses that the app lists is not confirmed; the phone checklist has the
     * check. Which connections are answered is decided in [guard]. Throws if the port cannot be had.
     */
    @Synchronized
    fun start(port: Int = 8443) {
        check(engine == null) { "Already started" }
        synchronized(lock) { stopped = false }
        val server = embeddedServer(
            factory = Netty,
            environment = applicationEnvironment(),
            configure = {
                sslConnector(
                    keyStore = certificate.keyStore,
                    keyAlias = Certificate.ALIAS,
                    keyStorePassword = { certificate.password.copyOf() },
                    privateKeyPassword = { certificate.password.copyOf() },
                ) {
                    host = "0.0.0.0"
                    this.port = port
                    enabledProtocols = listOf("TLSv1.3", "TLSv1.2")
                }
                enableHttp2 = false
                channelPipelineConfig = { guard(this) }
            },
            module = { install(this) },
        )
        startOrCleanUp({ server.stop(0, 0) }) { server.start(wait = false) }
        engine = server
        log("Web server listening on port $port")
    }

    @Synchronized
    fun stop() {
        val server = engine ?: return
        synchronized(lock) {
            stopped = true
            active?.let(::detach)
        }
        server.stop(STOP_GRACE_MS, STOP_TIMEOUT_MS)
        engine = null
        log("Web server stopped")
    }

    /**
     * Closes [channel] at once. An ordinary close goes through TLS, which first tries to say
     * goodbye and waits seconds for a client that does not read.
     */
    private fun drop(channel: Channel) {
        channel.pipeline().firstContext()?.close()
    }

    /** Sets up what a connection needs before anything of it is read. */
    private fun guard(pipeline: ChannelPipeline) {
        val channel = pipeline.channel()
        // First of all, so that such a connection reaches no parser and takes no place from the others.
        val here = (channel.localAddress() as? InetSocketAddress)?.address
        val address = channel.remoteAddress() as? InetSocketAddress
        if (here == null || !serves(here, address?.address)) return drop(channel)
        val key = address?.let { it.address.hostAddress!! to it.port }
        channel.closeFuture().addListener {
            accepted.decrementAndGet()
            if (key != null) channels.remove(key, channel)
        }
        if (accepted.incrementAndGet() > maxConnections) {
            drop(channel)
            return
        }
        if (key != null) channels[key] = channel
        // Not Ktor's requestReadTimeoutSeconds, which leaves idle and half-sent requests open.
        pipeline.addFirst("idle", ReadTimeoutHandler(readTimeout.inWholeMilliseconds, TimeUnit.MILLISECONDS))
        // Behind the encoder, so that it also sees what Netty and Ktor answer on their own.
        pipeline.addAfter("codec", "security-headers", SecurityHeaders())
    }

    /** Puts the routes into [application]. */
    internal fun install(application: Application) = with(application) {
        intercept(ApplicationCallPipeline.Setup) {
            if (!call.request.uri.isDecodable()) {
                call.respond(HttpStatusCode.NotFound)
                return@intercept finish()
            }
            if ((call.request.contentLength() ?: 0) > MAX_BODY) {
                call.respond(HttpStatusCode.PayloadTooLarge)
                finish()
            }
        }
        install(WebSockets) {
            maxFrameSize = MAX_FRAME
            // Notices a browser that vanished, so that the session starts to idle. Its pongs also
            // keep the connection inside the read timeout.
            pingPeriodMillis = readTimeout.inWholeMilliseconds / 2
            timeoutMillis = readTimeout.inWholeMilliseconds / 2
        }
        val sessionGuard = createRouteScopedPlugin("SignalGuard") {
            onCall { call ->
                if (!call.sameOrigin()) {
                    call.respond(HttpStatusCode.Forbidden)
                } else if (!sessions.valid(call.sessionToken())) {
                    call.respond(HttpStatusCode.Unauthorized)
                }
            }
        }
        routing {
            get("/") { asset("index.html") }
            get("/assets/{name}") {
                val name = call.parameters["name"].orEmpty()
                if (ASSET_NAME.matches(name) && !name.startsWith(".")) {
                    asset(name)
                } else {
                    call.respond(HttpStatusCode.NotFound)
                }
            }
            post("/login") { login() }
            post("/logout") { logout() }
            route("/signal") {
                install(sessionGuard)
                webSocket { signal() }
            }
            // Also the answer to a known path with the wrong method.
            route("{...}") {
                handle { call.respond(HttpStatusCode.NotFound) }
            }
        }
        // A session also ends without the browser's doing: logout, a new login, the idle time.
        launch(watcher) {
            sessions.current.collect {
                val socket = synchronized(lock) { active } ?: return@collect
                if (!sessions.valid(socket.token)) detach(socket)
            }
        }
        Unit
    }

    private suspend fun RoutingContext.asset(name: String) {
        val bytes = assets(name) ?: return call.respond(HttpStatusCode.NotFound)
        val type = CONTENT_TYPES[name.substringAfterLast('.', "")] ?: "application/octet-stream"
        call.respondBytes(bytes, ContentType.parse(type))
    }

    private suspend fun RoutingContext.login() {
        // First, so that another site's page cannot use up attempts.
        if (!call.sameOrigin()) return call.respond(HttpStatusCode.Forbidden)
        val body = call.smallBody() ?: return call.respond(HttpStatusCode.PayloadTooLarge)
        val typed = try {
            body.parseUrlEncodedParameters()["code"]
        } catch (e: Exception) {
            null
        } ?: return call.respond(HttpStatusCode.BadRequest)
        when (codes.check(typed)) {
            CodeAnswer.Accepted -> {
                val browser = browserName(call.request.headers[HttpHeaders.UserAgent])
                val token = sessions.open(browser, call.request.local.remoteAddress)
                // By hand: Ktor's cookies add an attribute of their own.
                call.response.headers.append(
                    HttpHeaders.SetCookie,
                    "$COOKIE=$token; Secure; HttpOnly; SameSite=Strict; Path=/",
                )
                call.respond(HttpStatusCode.NoContent)
            }
            CodeAnswer.Wrong -> refuse("wrong")
            CodeAnswer.Blocked -> refuse("blocked")
            CodeAnswer.Malformed -> call.respond(HttpStatusCode.BadRequest)
        }
    }

    private suspend fun RoutingContext.refuse(error: String) =
        call.respondText("""{"error":"$error"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized)

    private suspend fun RoutingContext.logout() {
        if (!call.sameOrigin()) return call.respond(HttpStatusCode.Forbidden)
        call.smallBody() ?: return call.respond(HttpStatusCode.PayloadTooLarge)
        if (!sessions.valid(call.sessionToken())) return call.respond(HttpStatusCode.Unauthorized)
        sessions.end()
        call.respond(HttpStatusCode.NoContent)
    }

    private suspend fun DefaultWebSocketServerSession.signal() {
        val token = call.sessionToken() ?: return
        val client = call.request.local.remoteAddress to call.request.local.remotePort
        val server = call.application
        // A client that does not answer the close, or has stopped reading so that the close cannot
        // even be sent, loses the connection. Not from this socket's writer, which may be stuck.
        val socket = Socket(token) {
            server.launch {
                delay(CLOSE_GRACE_MS)
                channels[client]?.let(::drop)
            }
        }
        val writer = launch {
            for (text in socket.outbox) send(Frame.Text(text))
            close(CloseReason(CloseReason.Codes.NORMAL, ""))
        }
        try {
            if (!attach(socket)) socket.close()
            for (frame in incoming) {
                if (frame is Frame.Text) deliver(socket, frame.readText())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Only the class: the message may quote what the browser sent.
            log("Signalling socket failed: ${e.javaClass.simpleName}")
        } finally {
            detach(socket)
            writer.cancel()
        }
    }

    /** Makes [socket] the one, unless its session has ended meanwhile. */
    private fun attach(socket: Socket): Boolean = synchronized(lock) {
        if (stopped || !sessions.setConnected(socket.token, true)) return false
        active?.let {
            // The same browser again, after a change of network, or the previous session's.
            tell { signalling.onClose() }
            it.close()
        }
        active = socket
        tell { signalling.onOpen(socket::send) }
        true
    }

    private fun deliver(socket: Socket, text: String) {
        // The watcher may not have run yet, or never will: a flow skips states that did not last.
        if (!sessions.valid(socket.token)) return detach(socket)
        synchronized(lock) {
            if (active === socket) tell { signalling.onMessage(text) }
        }
    }

    /** Closes [socket]; if it still was the one, the session is now without a browser. */
    private fun detach(socket: Socket): Unit = synchronized(lock) {
        socket.close()
        if (active !== socket) return
        active = null
        tell { signalling.onClose() }
        sessions.setConnected(socket.token, false)
    }

    private inline fun tell(call: () -> Unit) {
        try {
            call()
        } catch (e: Exception) {
            log("Signalling failed: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Whether the request comes from this server's own page. Browsers send `Origin` with every POST
     * and WebSocket, and a page cannot forge it.
     */
    private fun ApplicationCall.sameOrigin(): Boolean {
        val host = request.headers.getAll(HttpHeaders.Host)?.singleOrNull() ?: return false
        return request.headers.getAll(HttpHeaders.Origin)?.singleOrNull() == "https://$host"
    }

    /** Whether every percent escape of the path and query is one. */
    private fun String.isDecodable() = try {
        substringBefore('?').decodeURLPart()
        substringAfter('?', "").decodeURLQueryComponent()
        true
    } catch (e: URLDecodeException) {
        false
    }

    private fun ApplicationCall.sessionToken(): String? = request.cookies.rawCookies[COOKIE]

    /** The body, or null if it is too large, which also holds for one that does not say its length. */
    private suspend fun ApplicationCall.smallBody(): String? {
        val bytes = receiveChannel().readRemaining(MAX_BODY + 1L).readByteArray()
        return if (bytes.size > MAX_BODY) null else bytes.decodeToString()
    }

    private companion object {
        const val COOKIE = "session"
        const val MAX_BODY = 1024
        const val MAX_FRAME = 64L * 1024
        const val OUTBOX_SIZE = 256
        const val CLOSE_GRACE_MS = 2_000L
        const val STOP_GRACE_MS = 200L
        const val STOP_TIMEOUT_MS = 2_000L
        val ASSET_NAME = Regex("[A-Za-z0-9._-]+")
        val CONTENT_TYPES = mapOf(
            "html" to "text/html; charset=utf-8",
            "js" to "text/javascript; charset=utf-8",
            "css" to "text/css; charset=utf-8",
            "svg" to "image/svg+xml",
            "png" to "image/png",
            "ico" to "image/x-icon",
            "woff2" to "font/woff2",
        )
    }
}

/** On every response, whoever writes it. */
private class SecurityHeaders : ChannelOutboundHandlerAdapter() {
    override fun write(context: ChannelHandlerContext, message: Any, promise: ChannelPromise) {
        if (message is HttpResponse) {
            val headers = message.headers()
            headers.set(
                "Content-Security-Policy",
                "default-src 'self'; connect-src 'self'; media-src 'self' blob:; frame-ancestors 'none'",
            )
            headers.set("Referrer-Policy", "no-referrer")
            headers.set("X-Content-Type-Options", "nosniff")
            headers.set("Cache-Control", "no-store")
        }
        context.write(message, promise)
    }
}
