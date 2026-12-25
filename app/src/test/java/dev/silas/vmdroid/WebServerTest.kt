package dev.silas.vmdroid

import dev.silas.vmdroid.web.Certificate
import dev.silas.vmdroid.web.Signalling
import dev.silas.vmdroid.web.WebServer
import dev.silas.vmdroid.web.login.Codes
import dev.silas.vmdroid.web.login.Sessions
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private const val HOST = "phone:8443"
private const val ORIGIN = "https://$HOST"

class WebServerTest {
    @get:Rule
    val folder = TemporaryFolder()

    /** Records the calls, in order. */
    private class Recorder : Signalling {
        val events = LinkedBlockingQueue<String>()

        @Volatile
        var send: (String) -> Unit = {}

        override fun onOpen(send: (String) -> Unit) {
            this.send = send
            events.put("open")
        }

        override fun onMessage(text: String) {
            events.put("message $text")
        }

        override fun onClose() {
            events.put("close")
        }

        fun next(): String? = events.poll(5, TimeUnit.SECONDS)
    }

    private val codes = Codes(SecureRandom()) { 0L }
    private val sessions = Sessions(SecureRandom()) { 0L }
    private val signalling = Recorder()
    private val log = LinkedBlockingQueue<String>()
    private val files = mapOf(
        "index.html" to "<p>page".toByteArray(),
        "app.js" to "go()".toByteArray(),
        "font.woff2" to byteArrayOf(1),
        "data.bin" to byteArrayOf(2),
        "favicon.svg" to "<svg/>".toByteArray(),
        ".hidden" to byteArrayOf(3),
    )
    private val certificate by lazy { Certificate.loadOrCreate(File(folder.root, "web.p12"), "pw".toCharArray()) }
    private val server by lazy { WebServer(certificate, codes, sessions, files::get, signalling, { _, _ -> true }, log::put) }

    private val code get() = codes.current.value.code

    private fun wrong() = ((code.toInt() + 1) % 1_000_000).toString().padStart(6, '0')

    private fun routes(test: suspend ApplicationTestBuilder.(HttpClient) -> Unit) = testApplication {
        application { server.install(this) }
        test(createClient { install(WebSockets) })
    }

    private suspend fun HttpClient.login(body: String, origin: String? = ORIGIN, path: String = "/login") = post(path) {
        header("Host", HOST)
        if (origin != null) header("Origin", origin)
        header("Content-Type", "application/x-www-form-urlencoded")
        setBody(body)
    }

    private suspend fun HttpClient.logout(token: String?, origin: String? = ORIGIN) = post("/logout") {
        header("Host", HOST)
        if (origin != null) header("Origin", origin)
        if (token != null) header("Cookie", "session=$token")
    }

    private suspend fun HttpClient.signal(
        token: String?,
        origin: String? = ORIGIN,
        block: suspend DefaultClientWebSocketSession.() -> Unit,
    ) = webSocket("/signal", {
        header("Host", HOST)
        if (origin != null) header("Origin", origin)
        if (token != null) header("Cookie", "session=$token")
    }) { withTimeout(10_000) { block() } }

    /** Whether the socket did not open. With which status is for the real server to show. */
    private suspend fun HttpClient.refused(token: String?, origin: String? = ORIGIN) = try {
        signal(token, origin) {}
        false
    } catch (e: IllegalStateException) {
        true
    }

    @Test
    fun pageAndAssetsAreServed() = routes { client ->
        val page = client.get("/")
        assertEquals(HttpStatusCode.OK, page.status)
        assertEquals("<p>page", page.bodyAsText())
        assertEquals("text/html; charset=utf-8", page.headers["Content-Type"]?.lowercase())

        val script = client.get("/assets/app.js")
        assertEquals("go()", script.bodyAsText())
        assertEquals("text/javascript; charset=utf-8", script.headers["Content-Type"]?.lowercase())
        assertEquals("image/svg+xml", client.get("/assets/favicon.svg").headers["Content-Type"])
        assertEquals("font/woff2", client.get("/assets/font.woff2").headers["Content-Type"])
        assertEquals("application/octet-stream", client.get("/assets/data.bin").headers["Content-Type"])
    }

    @Test
    fun loginWithTheCodeSetsASecureCookie() = routes { client ->
        val response = client.post("/login") {
            header("Host", HOST)
            header("Origin", ORIGIN)
            header("User-Agent", "Mozilla/5.0 (X11; Linux x86_64; rv:140.0) Gecko/20100101 Firefox/140.0")
            setBody("code=$code")
        }
        assertEquals(HttpStatusCode.NoContent, response.status)
        val cookie = response.headers["Set-Cookie"]!!
        val token = cookie.substringAfter("session=").substringBefore(';')
        assertEquals("session=$token; Secure; HttpOnly; SameSite=Strict; Path=/", cookie)
        assertTrue(sessions.valid(token))
        val view = sessions.current.value!!
        assertEquals("Firefox on Linux", view.browser)
        assertTrue(view.address.isNotEmpty())
        assertFalse(view.connected)
    }

    @Test
    fun wrongCodeIs401AndBlockedSaysSo() = routes { client ->
        repeat(10) {
            val response = client.login("code=${wrong()}")
            assertEquals(HttpStatusCode.Unauthorized, response.status)
            assertEquals("""{"error":"wrong"}""", response.bodyAsText())
            assertNull(response.headers["Set-Cookie"])
        }
        val blocked = client.login("code=$code")
        assertEquals(HttpStatusCode.Unauthorized, blocked.status)
        assertEquals("""{"error":"blocked"}""", blocked.bodyAsText())
        assertNull(sessions.current.value)
    }

    @Test
    fun malformedLoginsAre400() = routes { client ->
        for (body in listOf("code=abc", "", "other=1", "code=%zz", "code=${"1".repeat(33)}")) {
            assertEquals(body, HttpStatusCode.BadRequest, client.login(body).status)
        }
        assertNull(sessions.current.value)
    }

    @Test
    fun foreignOriginIsRefused() = routes { client ->
        val before = code
        for (origin in listOf("https://evil.example", "http://$HOST", "null", "https://phone", null)) {
            repeat(4) {
                assertEquals(HttpStatusCode.Forbidden, client.login("code=${wrong()}", origin).status)
            }
            assertEquals(HttpStatusCode.Forbidden, client.login("code=$code", origin).status)
        }
        assertEquals(before, code)
        assertFalse(codes.current.value.blocked)
        assertNull(sessions.current.value)

        val token = sessions.open("Firefox", "192.168.1.2")
        assertEquals(HttpStatusCode.Forbidden, client.logout(token, "https://evil.example").status)
        assertEquals(HttpStatusCode.Forbidden, client.logout(token, null).status)
        assertTrue(sessions.valid(token))
        assertTrue(client.refused(token, "https://evil.example"))
        assertTrue(client.refused(token, null))
        assertTrue(signalling.events.isEmpty())
    }

    @Test
    fun logoutNeedsTheSessionAndEndsIt() = routes { client ->
        val token = sessions.open("Firefox", "192.168.1.2")
        assertEquals(HttpStatusCode.Unauthorized, client.logout(null).status)
        assertEquals(HttpStatusCode.Unauthorized, client.logout("0".repeat(64)).status)
        assertTrue(sessions.valid(token))
        assertEquals(HttpStatusCode.NoContent, client.logout(token).status)
        assertFalse(sessions.valid(token))
    }

    @Test
    fun signalNeedsASession() = routes { client ->
        assertTrue(client.refused(null))
        assertTrue(client.refused("0".repeat(64)))
        assertTrue(signalling.events.isEmpty())

        val token = sessions.open("Firefox", "192.168.1.2")
        client.signal(token) {
            assertEquals("open", signalling.next())
            assertTrue(sessions.current.value!!.connected)
            send(Frame.Text("offer"))
            assertEquals("message offer", signalling.next())
            signalling.send("answer")
            assertEquals("answer", (incoming.receive() as Frame.Text).readText())
            // Binary frames mean nothing here.
            send(Frame.Binary(true, byteArrayOf(1)))
            send(Frame.Text("after"))
            assertEquals("message after", signalling.next())

            sessions.end()
            assertTrue(incoming.receiveCatching().isClosed)
            assertEquals("close", signalling.next())
        }
        signalling.send("too late")
        assertTrue(signalling.events.isEmpty())
    }

    @Test
    fun aClosedSocketLeavesTheSessionIdle() = routes { client ->
        val token = sessions.open("Firefox", "192.168.1.2")
        client.signal(token) { assertEquals("open", signalling.next()) }
        assertEquals("close", signalling.next())
        waitFor { sessions.current.value?.connected == false }
    }

    @Test
    fun aNewLoginClosesTheOldSocket() = routes { client ->
        val old = sessions.open("Firefox", "192.168.1.2")
        client.signal(old) {
            assertEquals("open", signalling.next())
            sessions.open("Firefox", "192.168.1.2")
            assertTrue(incoming.receiveCatching().isClosed)
            assertEquals("close", signalling.next())
        }
        assertFalse(sessions.current.value!!.connected)
    }

    @Test
    fun aSecondSocketReplacesTheFirst() = routes { client ->
        val token = sessions.open("Firefox", "192.168.1.2")
        client.signal(token) {
            val first = this
            assertEquals("open", signalling.next())
            val firstSend = signalling.send
            client.signal(token) {
                assertEquals("close", signalling.next())
                assertEquals("open", signalling.next())
                assertTrue(first.incoming.receiveCatching().isClosed)
                firstSend("for nobody")
                signalling.send("for the second")
                assertEquals("for the second", (incoming.receive() as Frame.Text).readText())
                assertTrue(sessions.current.value!!.connected)
                send(Frame.Text("second"))
                assertEquals("message second", signalling.next())
            }
            assertEquals("close", signalling.next())
        }
        assertTrue(signalling.events.isEmpty())
    }

    @Test
    fun aThrowingSignallingDoesNotBreakTheServer() {
        val throwing = object : Signalling {
            override fun onOpen(send: (String) -> Unit) = error("secret open")

            override fun onMessage(text: String) = error(text)

            override fun onClose() = error("secret close")
        }
        val server = WebServer(certificate, codes, sessions, files::get, throwing, { _, _ -> true }, log::put)
        testApplication {
            application { server.install(this) }
            val client = createClient { install(WebSockets) }
            val token = sessions.open("Firefox", "192.168.1.2")
            client.signal(token) {
                send(Frame.Text("secret message"))
                waitFor { log.size >= 2 }
            }
            waitFor { log.size >= 3 }
            assertTrue(log.none { "secret" in it })
            assertEquals(HttpStatusCode.OK, client.get("/").status)
        }
    }

    @Test
    fun largeBodiesAndFramesAreRefused() = routes { client ->
        val before = code
        repeat(12) {
            val response = client.login("code=${wrong()}&pad=${"x".repeat(2048)}")
            assertEquals(HttpStatusCode.PayloadTooLarge, response.status)
        }
        assertEquals(before, code)
        assertFalse(codes.current.value.blocked)

        val token = sessions.open("Firefox", "192.168.1.2")
        client.signal(token) {
            assertEquals("open", signalling.next())
            send(Frame.Text("x".repeat(64 * 1024)))
            assertEquals("message " + "x".repeat(64 * 1024), signalling.next())
            send(Frame.Text("x".repeat(64 * 1024 + 1)))
            assertEquals(CloseReason.Codes.TOO_BIG.code, closeReason.await()!!.code)
        }
        assertEquals("close", signalling.next())
        assertTrue(signalling.events.isEmpty())
    }

    @Test
    fun unknownPathsAre404() = routes { client ->
        for (path in listOf(
            "/assets/../x", "/assets/..%2Fx", "/assets/.hidden", "/assets/missing", "/assets/a%20b", "/assets/",
            "/assets", "/index.html", "/login", "/logout", "/signal", "/anything", "/a/b/c",
        )) {
            val response = client.get(path)
            assertEquals(path, HttpStatusCode.NotFound, response.status)
        }
        assertEquals(HttpStatusCode.NotFound, client.login("", path = "/").status)
        assertEquals(HttpStatusCode.NotFound, client.login("", path = "/anything").status)
    }

    // The rest runs the real server: what Netty does with bytes is not what the test host does.

    private fun started(server: WebServer = this.server, test: (port: Int) -> Unit) {
        val port = ServerSocket(0).use { it.localPort }
        server.start(port)
        try {
            test(port)
        } finally {
            server.stop()
        }
    }

    private fun limited(
        readTimeout: Duration = 30.seconds, maxConnections: Int = 64, serves: (InetAddress, InetAddress?) -> Boolean = { _, _ -> true },
    ) = WebServer(certificate, codes, sessions, files::get, signalling, serves, log::put, readTimeout, maxConnections)

    private fun connect(
        port: Int,
        protocol: String? = null,
        host: String = "127.0.0.1",
        receiveBuffer: Int? = null,
    ): SSLSocket {
        // Trusts exactly the server's certificate, as the browser does once it was accepted.
        val trust = object : X509TrustManager {
            override fun getAcceptedIssuers() = emptyArray<X509Certificate>()

            override fun checkClientTrusted(chain: Array<X509Certificate>, type: String) = Unit

            override fun checkServerTrusted(chain: Array<X509Certificate>, type: String) {
                val digest = MessageDigest.getInstance("SHA-256").digest(chain[0].encoded)
                check(digest.joinToString(":") { "%02X".format(it) } == certificate.fingerprint)
            }
        }
        val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
        val socket = context.socketFactory.createSocket() as SSLSocket
        if (receiveBuffer != null) socket.receiveBufferSize = receiveBuffer
        socket.connect(InetSocketAddress(host, port), 10_000)
        socket.soTimeout = 10_000
        if (protocol != null) socket.enabledProtocols = arrayOf(protocol)
        socket.startHandshake()
        return socket
    }

    private fun InputStream.head(): String {
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) {
            val byte = read()
            if (byte < 0) break
            head.append(byte.toChar())
        }
        return head.toString()
    }

    private fun exchange(port: Int, request: String): String = connect(port).use { socket ->
        socket.outputStream.write(request.toByteArray())
        socket.inputStream.head()
    }

    private fun upgrade(socket: SSLSocket, port: Int, token: String): String {
        socket.outputStream.write(
            (
                "GET /signal HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nOrigin: https://127.0.0.1:$port\r\n" +
                    "Cookie: session=$token\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                    "Sec-WebSocket-Key: AAAAAAAAAAAAAAAAAAAAAA==\r\nSec-WebSocket-Version: 13\r\n\r\n"
                ).toByteArray(),
        )
        return socket.inputStream.head()
    }

    /** A client's text frame; the mask is zero, so the payload goes as it is. */
    private fun textHeader(length: Long) = byteArrayOf(0x81.toByte(), (0x80 or 127).toByte()) +
        ByteArray(8) { (length shr (56 - 8 * it)).toByte() } + ByteArray(4)

    /** Reads frames until the server ends the connection. Fails after the socket's timeout. */
    private fun readToEnd(input: InputStream) {
        val data = DataInputStream(input)
        val buffer = ByteArray(4096)
        try {
            while (data.read(buffer) >= 0) Unit
        } catch (e: SSLException) {
            // Closed without TLS's goodbye.
        } catch (e: java.net.SocketException) {
            // Reset.
        }
    }

    private fun hasIpv6Loopback() = try {
        ServerSocket(0, 1, InetAddress.getByName("::1")).close()
        true
    } catch (e: IOException) {
        false
    }

    @Test
    fun tlsHandshakeWorksWithTheStoredCertificate() = started { port ->
        for (protocol in listOf("TLSv1.2", "TLSv1.3")) {
            connect(port, protocol).use { assertEquals(protocol, it.session.protocol) }
        }
        for (protocol in listOf("TLSv1", "TLSv1.1")) {
            try {
                connect(port, protocol).close()
                fail(protocol)
            } catch (e: IOException) {
                // Refused.
            }
        }
        val answer = exchange(port, "GET / HTTP/1.1\r\nHost: x\r\n\r\n")
        assertTrue(answer, answer.startsWith("HTTP/1.1 200"))
        // The addresses the phone shows may be IPv6. Not every machine that runs this has it.
        if (hasIpv6Loopback()) connect(port, host = "::1").close()
    }

    @Test
    fun theRealServerRefusesTraversalAndLargeChunkedBodies() = started { port ->
        val traversal = exchange(port, "GET /assets/../x HTTP/1.1\r\nHost: x\r\n\r\n")
        assertTrue(traversal, traversal.startsWith("HTTP/1.1 404"))
        val before = code
        val chunked = exchange(
            port,
            "POST /login HTTP/1.1\r\nHost: x\r\nOrigin: https://x\r\nTransfer-Encoding: chunked\r\n\r\n" +
                "800\r\ncode=${"1".repeat(2043)}\r\n0\r\n\r\n",
        )
        assertTrue(chunked, chunked.startsWith("HTTP/1.1 413"))
        val login = exchange(
            port,
            "POST /login HTTP/1.1\r\nHost: x\r\nOrigin: https://x\r\nContent-Length: 11\r\n\r\ncode=$before",
        )
        assertTrue(login, login.startsWith("HTTP/1.1 204"))
        assertEquals("127.0.0.1", sessions.current.value!!.address)
    }

    @Test
    fun theRealServerCarriesASocketAndEndsIt() = started { port ->
        val token = sessions.open("Firefox", "192.168.1.2")
        connect(port).use { socket ->
            val answer = upgrade(socket, port, token)
            assertTrue(answer, answer.startsWith("HTTP/1.1 101"))
            assertEquals("open", signalling.next())
            socket.outputStream.write(textHeader(2) + "hi".toByteArray())
            assertEquals("message hi", signalling.next())
            // This client never answers a close, so the server has to cut it off.
            sessions.end()
            assertEquals("close", signalling.next())
            readToEnd(socket.inputStream)
        }
    }

    @Test
    fun theRealServerDoesNotUpgradeWithoutASessionOrFromAnotherOrigin() = started { port ->
        connect(port).use {
            val answer = upgrade(it, port, "0".repeat(64))
            assertTrue(answer, answer.startsWith("HTTP/1.1 401"))
        }
        val token = sessions.open("Firefox", "192.168.1.2")
        val foreign = exchange(
            port,
            "GET /signal HTTP/1.1\r\nHost: x\r\nOrigin: https://evil.example\r\nCookie: session=$token\r\n" +
                "Upgrade: websocket\r\nConnection: Upgrade\r\n" +
                "Sec-WebSocket-Key: AAAAAAAAAAAAAAAAAAAAAA==\r\nSec-WebSocket-Version: 13\r\n\r\n",
        )
        assertTrue(foreign, foreign.startsWith("HTTP/1.1 403"))
        assertTrue(signalling.events.isEmpty())
    }

    @Test
    fun theRealServerRefusesALargeFrameFromItsLengthAlone() = started { port ->
        val token = sessions.open("Firefox", "192.168.1.2")
        connect(port).use { socket ->
            upgrade(socket, port, token)
            assertEquals("open", signalling.next())
            // Only the header: the server must not wait for, or make room for, the payload.
            socket.outputStream.write(textHeader(1L shl 30))
            assertEquals("close", signalling.next())
            readToEnd(socket.inputStream)
        }
    }

    @Test
    fun stopClosesTheSocketAndTheServerCanStartAgain() = started { port ->
        val token = sessions.open("Firefox", "192.168.1.2")
        connect(port).use { socket ->
            upgrade(socket, port, token)
            assertEquals("open", signalling.next())
            server.stop()
            assertEquals("close", signalling.events.poll())
            assertFalse(sessions.current.value!!.connected)
        }
        server.start(port)
        connect(port).close()
    }

    private fun assertSecurityHeaders(head: String) {
        for (header in listOf(
            "content-security-policy: default-src 'self'; connect-src 'self'; media-src 'self' blob:; frame-ancestors 'none'",
            "referrer-policy: no-referrer",
            "x-content-type-options: nosniff",
            "cache-control: no-store",
        )) {
            assertEquals(head, 1, head.lowercase().split("\r\n").count { it == header })
        }
    }

    private fun get(path: String) = "GET $path HTTP/1.1\r\nHost: x\r\n\r\n"

    private fun post(body: String, origin: String = "https://x") =
        "POST /login HTTP/1.1\r\nHost: x\r\nOrigin: $origin\r\nContent-Length: ${body.length}\r\n\r\n$body"

    @Test
    fun everyResponseCarriesTheSecurityHeaders() = started { port ->
        for ((status, request) in listOf(
            200 to get("/"),
            200 to get("/assets/app.js"),
            404 to get("/anything"),
            403 to post("code=1", "https://evil.example"),
            413 to post("code=${"1".repeat(2000)}"),
            401 to post("code=${wrong()}"),
            204 to post("code=$code"),
        )) {
            val answer = exchange(port, request)
            assertTrue(answer, answer.startsWith("HTTP/1.1 $status"))
            assertSecurityHeaders(answer)
        }
        val token = sessions.open("Firefox", "192.168.1.2")
        connect(port).use {
            val answer = upgrade(it, port, token)
            assertTrue(answer, answer.startsWith("HTTP/1.1 101"))
            assertSecurityHeaders(answer)
        }
    }

    @Test
    fun requestsNettyCannotParseAreAnsweredWithTheHeadersToo() = started { port ->
        for (request in listOf(
            "GET / HTTP/1.1\r\nHost: x\r\nContent-Length: abc\r\n\r\n",
            "GET / HTTP/1.1\r\nHost: x\r\nContent-Length: 99999999999999999999\r\n\r\n",
            "GET / HTTP/1.1\r\nHost: x\r\nX: ${"a".repeat(20_000)}\r\n\r\n",
            "GET / HTTP/1.1\r\nHost: x\r\nno colon here\r\n\r\n",
            "POST /login HTTP/1.1\r\nHost: x\r\nTransfer-Encoding: gzip\r\n\r\n",
            "\u0001\u0002 garbage\r\n\r\n",
        )) {
            val answer = exchange(port, request)
            assertTrue("$request -> $answer", answer.startsWith("HTTP/1."))
            assertSecurityHeaders(answer)
        }
    }

    @Test
    fun undecodableEscapesAre404() = started { port ->
        for (path in listOf("/assets/%zz", "/%zz", "/?a=%zz", "/assets/app.js?%", "/signal?x=%g1")) {
            val answer = exchange(port, get(path))
            assertTrue("$path -> $answer", answer.startsWith("HTTP/1.1 404"))
            assertSecurityHeaders(answer)
        }
    }

    @Test
    fun idleAndHalfSentRequestsAreClosed() {
        val server = limited(readTimeout = 2.seconds)
        started(server) { port ->
            val before = System.nanoTime()
            val silent = Socket("127.0.0.1", port).apply { soTimeout = 10_000 }
            val idle = connect(port)
            val headers = connect(port).apply { outputStream.write("GET / HTTP/1.1\r\nHost: x\r\n".toByteArray()) }
            val body = connect(port).apply {
                outputStream.write(
                    "POST /login HTTP/1.1\r\nHost: x\r\nOrigin: https://x\r\nContent-Length: 11\r\n\r\ncode=".toByteArray(),
                )
            }
            for (socket in listOf(silent, idle, headers, body)) socket.use { readToEnd(it.getInputStream()) }
            assertTrue(System.nanoTime() - before < TimeUnit.SECONDS.toNanos(16))
            waitFor { server.connections == 0 }
        }
    }

    /** Reads the server's frames for [millis], answering its pings as a browser does. */
    private fun answerPings(socket: SSLSocket, millis: Long): Int {
        val input = DataInputStream(socket.inputStream)
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis)
        var pings = 0
        while (System.nanoTime() < deadline) {
            val opcode = input.readUnsignedByte() and 0x0f
            val payload = ByteArray(input.readUnsignedByte()).also(input::readFully)
            assertEquals("only pings are expected", 9, opcode)
            pings++
            socket.outputStream.write(byteArrayOf(0x8a.toByte(), (0x80 or payload.size).toByte(), 0, 0, 0, 0) + payload)
        }
        return pings
    }

    @Test
    fun aSocketStaysOpenOnTheServersPingsAlone() {
        val server = limited(readTimeout = 4.seconds)
        started(server) { port ->
            val token = sessions.open("Firefox", "192.168.1.2")
            connect(port).use { socket ->
                upgrade(socket, port, token)
                assertEquals("open", signalling.next())
                assertTrue(answerPings(socket, 12_000) >= 4)
                assertTrue(signalling.events.isEmpty())
                socket.outputStream.write(textHeader(2) + "hi".toByteArray())
                assertEquals("message hi", signalling.next())
            }
        }
    }

    @Test
    fun connectionsBeyondTheLimitAreRefused() {
        val server = limited(maxConnections = 3)
        started(server) { port ->
            val open = List(3) { connect(port) }
            repeat(2) {
                try {
                    connect(port).close()
                    fail("a fourth connection was accepted")
                } catch (e: IOException) {
                    // Closed at once.
                }
            }
            for (socket in open) {
                socket.outputStream.write(get("/").toByteArray())
                assertTrue(socket.inputStream.head().startsWith("HTTP/1.1 200"))
            }
            open.first().close()
            waitFor { server.connections == 2 }
            connect(port).close()
            open.drop(1).forEach { it.close() }
        }
    }

    /** Any address of 127.0.0.0/8 reaches this machine, so two of them stand for two interfaces. */
    @Test
    fun aConnectionToAnAddressThatIsNotLocalIsClosedBeforeTls() {
        val asked = LinkedBlockingQueue<String>()
        val server = limited(maxConnections = 1, serves = { here, _ -> asked.put(here.hostAddress!!); here.hostAddress == "127.0.0.1" })
        started(server) { port ->
            repeat(3) {
                Socket("127.0.0.2", port).use { socket ->
                    socket.soTimeout = 10_000
                    // Nothing was sent: the server does not wait for the greeting.
                    readToEnd(socket.getInputStream())
                }
                assertEquals("127.0.0.2", asked.poll(5, TimeUnit.SECONDS))
            }
            connect(port).use { allowed ->
                assertEquals("127.0.0.1", asked.poll(5, TimeUnit.SECONDS))
                // They take no place from those that are allowed, not even while one of these is open.
                Socket("127.0.0.2", port).use { socket ->
                    socket.soTimeout = 10_000
                    readToEnd(socket.getInputStream())
                }
                assertEquals(1, server.connections)
                allowed.outputStream.write(get("/").toByteArray())
                assertTrue(allowed.inputStream.head().startsWith("HTTP/1.1 200"))
            }
            assertTrue("the log names no address", log.none { "127." in it })
        }
    }

    @Test
    fun aCallerThatIsNotServedIsCutOffBeforeTlsAndNotLogged() {
        val server = limited(maxConnections = 1, serves = { _, caller -> caller?.hostAddress == "127.0.0.1" })
        started(server) { port ->
            fun refused() = Socket(InetAddress.getByName("127.0.0.1"), port, InetAddress.getByName("127.0.0.3"), 0).use { socket ->
                socket.soTimeout = 10_000
                readToEnd(socket.getInputStream())
            }
            repeat(3) { refused() }
            assertEquals(0, server.connections)
            connect(port).use { allowed ->
                refused()
                assertEquals(1, server.connections)
                allowed.outputStream.write(get("/").toByteArray())
                assertTrue(allowed.inputStream.head().startsWith("HTTP/1.1 200"))
            }
            assertTrue("the log names no address", log.none { "127." in it })
        }
    }

    @Test
    fun aBrowserThatStopsReadingIsCutOffAsSoon() = started { port ->
        val token = sessions.open("Firefox", "192.168.1.2")
        connect(port, receiveBuffer = 4096).use { socket ->
            upgrade(socket, port, token)
            assertEquals("open", signalling.next())
            repeat(200) { signalling.send("x".repeat(60_000)) }
            // Long enough for the buffers on the way to fill.
            Thread.sleep(500)
            val before = System.nanoTime()
            sessions.end()
            assertEquals("close", signalling.next())
            waitFor { server.connections == 0 }
            assertTrue(System.nanoTime() - before < TimeUnit.SECONDS.toNanos(4))
        }
    }

    @Test
    fun aMessageAfterAnUnnoticedEndOfTheSessionIsDropped() {
        // As when the session ends before the flow's collector ran: it never hears of it.
        server.watcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) = Unit
        }
        started { port ->
            val token = sessions.open("Firefox", "192.168.1.2")
            connect(port).use { socket ->
                upgrade(socket, port, token)
                assertEquals("open", signalling.next())
                sessions.end()
                socket.outputStream.write(textHeader(2) + "hi".toByteArray())
                assertEquals("close", signalling.next())
                readToEnd(socket.inputStream)
                assertTrue(signalling.events.isEmpty())
            }
        }
    }

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!condition()) {
            check(System.nanoTime() < deadline) { "timed out" }
            Thread.sleep(10)
        }
    }
}
