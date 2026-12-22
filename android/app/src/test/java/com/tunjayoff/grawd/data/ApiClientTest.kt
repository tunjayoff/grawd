package com.tunjayoff.grawd.data

import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.io.IOException
import java.util.concurrent.TimeUnit

class ApiClientTest {
    private val workstation = FakeWorkstation()
    private val api = ApiClient()

    @After
    fun tearDown() = workstation.close()

    @Test
    fun `connects to the pinned key although the certificate names no host`() = runBlocking {
        val found = api.discoverBestEndpoint(workstation.pairing) as Discovery.Found
        assertEquals(workstation.endpoint, found.endpoint)
        assertEquals("test pc", found.status.machineName)
    }

    @Test
    fun `a different key gets no request, let alone the token`() = runBlocking {
        FakeWorkstation().use { impostor ->
            val pairing = workstation.pairing.copy(endpoints = listOf(impostor.endpoint))
            assertEquals(Discovery.Untrusted, api.discoverBestEndpoint(pairing))
            assertTrue(impostor.requests.isEmpty())
        }
    }

    @Test
    fun `an impostor on one address does not hide the workstation on another`() = runBlocking {
        FakeWorkstation().use { impostor ->
            val pairing = workstation.pairing.copy(endpoints = listOf(impostor.endpoint, workstation.endpoint))
            assertEquals(workstation.endpoint, (api.discoverBestEndpoint(pairing) as Discovery.Found).endpoint)
            assertTrue(impostor.requests.isEmpty())
        }
    }

    @Test
    fun `does not talk to a plain http server`() = runBlocking {
        MockWebServer().use { plain ->
            plain.enqueue(MockResponse().setBody("{}"))
            plain.start()
            val pairing = workstation.pairing.copy(endpoints = normalizeEndpoints(listOf("http://127.0.0.1:${plain.port}")))
            assertEquals(Discovery.Unreachable, api.discoverBestEndpoint(pairing))
            assertEquals(null, plain.takeRequest(100, TimeUnit.MILLISECONDS)?.getHeader("Authorization"))
        }
    }

    @Test
    fun `tells a revoked token apart from an unreachable workstation`() = runBlocking {
        val pairing = workstation.pairing
        workstation.token = "renewed"
        assertEquals(Discovery.SignedOut, api.discoverBestEndpoint(pairing))
        workstation.close()
        assertEquals(Discovery.Unreachable, api.discoverBestEndpoint(pairing))
    }

    @Test
    fun `the token travels in the header only and not before the workstation is verified`() = runBlocking {
        workstation.handle("GET /api/file") { MockResponse().setBody("x") }
        api.discoverBestEndpoint(workstation.pairing)
        api.readFileBytes("/a b.txt", "/home", maxBytes = 10)
        assertTrue(workstation.requests.none { workstation.token in it.path.orEmpty() })
        assertEquals(listOf(null), workstation.requests.filter { it.path == "/healthz" }.map { it.getHeader("Authorization") })
    }

    @Test
    fun `asks only for the bytes it needs`() = runBlocking {
        workstation.handle("GET /api/file") { request ->
            when (request.getHeader("Range")) {
                "bytes=0-3" -> MockResponse().setResponseCode(206).setBody("head")
                "bytes=-4" -> MockResponse().setResponseCode(206).setBody("tail")
                else -> MockResponse().setResponseCode(416)
            }
        }
        api.discoverBestEndpoint(workstation.pairing)
        assertEquals("head", String(api.readFileBytes("/f", "", 4)))
        assertEquals("tail", String(api.readFileTail("/f", "", 4)))
        assertEquals(0, api.readFileTail("/empty", "", 9).size)
    }

    @Test
    fun `a change whose answer got lost is not requested a second time`() = runBlocking {
        val lost = MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
        workstation.handle("POST /api/sessions/s/prompt") { lost }
        workstation.handle("DELETE /api/sessions/s") { lost }
        api.discoverBestEndpoint(workstation.pairing)
        assertThrows(IOException::class.java) { runBlocking { api.sendPrompt("s", "/w", "run it", clientId = "c1") } }
        assertEquals(1, workstation.count("POST /api/sessions/s/prompt"))
        api.getStatus() // Leaves an open connection behind, over which OkHttp would try again
        assertThrows(IOException::class.java) { runBlocking { api.deleteSession("s") } }
        assertEquals(1, workstation.count("DELETE /api/sessions/s"))
    }

    @Test
    fun `a status that cannot be read is no reason to crash`() = runBlocking {
        workstation.reply("GET /api/status", """{"ok":true,"models":"none"}""")
        assertEquals(Discovery.Unreachable, api.discoverBestEndpoint(workstation.pairing))
    }

    @Test
    fun `reports the reason given by the workstation and repeats only what may succeed the second time`() = runBlocking {
        workstation.reply("GET /api/sessions/refused", """{"error":"\"yok\"","code":"gone"}""", status = 404)
        workstation.reply("GET /api/sessions/busy", """{"error":"meşgul"}""", status = 503)
        api.discoverBestEndpoint(workstation.pairing)

        val refused = assertThrows(ApiException::class.java) { runBlocking { api.getSession("refused") } }
        assertEquals(404, refused.statusCode)
        assertEquals("\"yok\"", refused.message)
        assertEquals("gone", refused.code)
        assertEquals(1, workstation.count("GET /api/sessions/refused"))

        val busy = assertThrows(ApiException::class.java) { runBlocking { api.getSession("busy") } }
        assertEquals("meşgul", busy.message)
        assertEquals("older daemons give none", null, busy.code)
        assertEquals(2, workstation.count("GET /api/sessions/busy"))
    }

    @Test
    fun `a session that has not changed is not sent again`() = runBlocking {
        workstation.handle("GET /api/sessions/s") { request ->
            if (request.getHeader("If-None-Match") == "W/\"5\"") MockResponse().setResponseCode(304)
            else MockResponse().setHeader("ETag", "W/\"5\"").setBody("""{"rev":5,"meta":{"id":"s"}}""")
        }
        api.discoverBestEndpoint(workstation.pairing)
        val first = api.fetchSession("s", etag = null)!!
        assertEquals(5L, first.detail.rev)
        assertEquals("W/\"5\"", first.etag)
        assertNull(api.fetchSession("s", first.etag))
    }

    @Test
    fun `a server that ignores the range does not fill the memory`() = runBlocking {
        workstation.handle("GET /api/file") { MockResponse().setBody("0123456789".repeat(50_000)) }
        api.discoverBestEndpoint(workstation.pairing)
        assertEquals("0123", String(api.readFileBytes("/f", "", 4)))
        assertEquals("6789", String(api.readFileTail("/f", "", 4)))

        val source = Buffer().writeUtf8("0123456789".repeat(50_000))
        assertEquals("5678", String(source.readRange(ByteRange.From(100_005, 4), isWholeFile = true)))
        assertTrue("stops reading", source.size > 100_000)
    }

    @Test
    fun `other requests do not wait for the status`() = runBlocking {
        val otherRequest = CountDownLatch(1)
        workstation.handle("GET /api/sessions") {
            otherRequest.countDown()
            workstation.json(200, """{"sessions":[]}""")
        }
        workstation.handle("GET /api/status") {
            val inParallel = otherRequest.await(5, TimeUnit.SECONDS)
            workstation.json(200, """{"ok":true,"machineName":"$inParallel"}""")
        }
        val found = api.discoverBestEndpoint(workstation.pairing) { launch { api.listSessions() } }
        assertEquals("true", (found as Discovery.Found).status.machineName)
    }

    @Test
    fun `media is read through the authenticated connection in blocks`() = runBlocking {
        val content = ByteArray(1_300_000) { (it % 251).toByte() }
        workstation.handle("GET /api/file") { request ->
            val (from, to) = request.getHeader("Range")!!.removePrefix("bytes=").split('-').map(String::toInt)
            MockResponse().setResponseCode(206).setBody(Buffer().write(content, from, to - from + 1))
        }
        api.discoverBestEndpoint(workstation.pairing)
        val source = RemoteMediaSource(api, "/v.mp4", "", content.size.toLong())
        val read = ByteArray(content.size)
        var position = 0
        while (true) {
            val n = source.readAt(position.toLong(), read, position, minOf(64 * 1024, read.size - position).coerceAtLeast(1))
            if (n < 0) break
            position += n
        }
        assertArrayEquals(content, read)
        assertEquals(3, workstation.count("GET /api/file"))
        assertFalse(workstation.requests.any { "token" in it.path.orEmpty() })
        source.close()
        assertThrows(java.io.IOException::class.java) { source.readAt(0, read, 0, 10) }
        Unit
    }
}
