package com.tunjayoff.grawd.data

import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.fail
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** Polls because the repository works on its own threads. */
fun <T : Any> eventually(what: String, timeoutMs: Long = 30_000, check: () -> T?): T {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
        check()?.let { return it }
        Thread.sleep(15)
    }
    fail("Timed out waiting for $what")
    error("unreachable")
}

fun eventuallyTrue(what: String, check: () -> Boolean) {
    eventually(what) { check().takeIf { it } }
}

/** A TLS server that answers like the daemon. Its certificate names no host, like the real one. */
class FakeWorkstation : AutoCloseable {
    private val certificate = HeldCertificate.Builder().commonName("grawd").build()
    private val server = MockWebServer()
    private val replies = ConcurrentHashMap<String, (RecordedRequest) -> MockResponse>()
    private val sockets = CopyOnWriteArrayList<WebSocket>()

    val requests = CopyOnWriteArrayList<RecordedRequest>()

    /** What the phone sent over its socket. */
    val messages = CopyOnWriteArrayList<String>()
    val pin: String = publicKeyPin(certificate.certificate)

    @Volatile
    var token = "token-1"

    val endpoint: String get() = "https://127.0.0.1:${server.port}"
    val pairing get() = PairingConfig("test pc", token, pin, listOf(endpoint))
    val link get() = "grawd://pair?name=test&token=$token&pin=$pin&endpoints=$endpoint"

    init {
        server.useHttps(HandshakeCertificates.Builder().heldCertificate(certificate).build().sslSocketFactory(), false)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = respond(request)
        }
        server.start()
        reply("GET /api/status", """{"ok":true,"machineName":"test pc","endpoints":{"ordered":[]}}""")
        reply("GET /api/sessions", """{"sessions":[]}""")
        reply("GET /api/workspaces", """{"workspaces":[]}""")
    }

    private fun respond(request: RecordedRequest): MockResponse {
        requests += request
        val path = request.path.orEmpty().substringBefore('?')
        if (path == "/healthz") return MockResponse().setBody("{}")
        if (request.getHeader("Authorization") != "Bearer $token") return json(401, """{"error":"Unauthorized"}""")
        if (path == "/ws") {
            return MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    sockets += webSocket
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    messages += text
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(code, reason)
                }
            })
        }
        return replies["${request.method} $path"]?.invoke(request) ?: json(404, """{"error":"Not found"}""")
    }

    fun json(status: Int, body: String) = MockResponse().setResponseCode(status).setBody(body)

    fun reply(route: String, body: String, status: Int = 200) = handle(route) { json(status, body) }

    fun handle(route: String, handler: (RecordedRequest) -> MockResponse) {
        replies[route] = handler
    }

    fun send(event: String) {
        eventually("socket") { sockets.lastOrNull() }.send(event)
    }

    val socketCount get() = sockets.size

    fun closeSockets(code: Int) = sockets.forEach { it.close(code, null) }

    fun count(route: String) = requests.count { "${it.method} ${it.path.orEmpty().substringBefore('?')}" == route }

    override fun close() = server.shutdown()
}
