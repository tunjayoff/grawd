package com.tunjayoff.grawd.data

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tunjayoff.grawd.FakeKeystore
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private const val SESSION = "3f2504e0-4f89-11d3-9a0c-0305e82c3301"

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class GrawdRepositoryTest {
    private val workstation = FakeWorkstation()
    private lateinit var repo: GrawdRepository
    private val permission = PermissionRequest(requestId = "p1", sessionId = SESSION, title = "rm")

    @Before
    fun setUp() {
        FakeKeystore.install()
        repo = GrawdRepository(ApplicationProvider.getApplicationContext())
        repo.isForeground = true
    }

    @After
    fun tearDown() {
        repo.unpair()
        workstation.close()
    }

    private val chat get() = repo.activeChat.value!!

    private fun sessionDetail(live: String = "") =
        """{"meta":{"id":"$SESSION","title":"t","cwd":"/w","isActive":true},"live":{"currentModeId":"bypass","currentModelId":"m1"$live}}"""

    private fun connect() {
        repo.settings.savePairing(workstation.pairing)
        repo.connect()
        eventuallyTrue("connection") { repo.connectionState.value is ConnectionState.Connected }
    }

    private fun openSession(live: String = "") {
        workstation.reply("GET /api/sessions/$SESSION", sessionDetail(live))
        connect()
        repo.openSession(SESSION)
        eventuallyTrue("session") { !chat.isLoading }
    }

    private fun permissionEvent(id: String) =
        """{"type":"permission_request","permission":{"requestId":"$id","sessionId":"$SESSION","title":"$id"}}"""

    // ---- Opening chats ----------------------------------------------------------------------

    @Test
    fun `a chat seen before opens at once, but never from another workstation`() {
        openSession()
        repo.closeActiveSession()
        repo.openSession(SESSION)
        assertFalse("cached", chat.isLoading)
        assertEquals("t", chat.title)

        repo.unpair()
        repo.openSession(SESSION)
        assertTrue("forgotten", chat.isLoading)
    }

    @Test
    fun `tools that start while a chat is opening are shown`() {
        workstation.reply("GET /api/sessions/$SESSION", sessionDetail())
        connect()
        workstation.handle("GET /api/sessions/$SESSION") {
            workstation.send("""{"type":"stream_tool_call","sessionId":"$SESSION","toolCall":{"id":"new"}}""")
            eventuallyTrue("tool") { chat.streamingToolCalls.isNotEmpty() }
            workstation.json(200, sessionDetail(""","running":true,"streaming":{"text":"","toolCalls":[{"id":"old"}]}"""))
        }
        repo.openSession(SESSION)
        eventuallyTrue("session") { !chat.isLoading }
        assertEquals(listOf("old", "new"), chat.streamingToolCalls.map { it.id })
    }

    // ---- Pairing ----------------------------------------------------------------------------

    @Test
    fun `an address is only dropped for another one of its kind, never if it works or was typed in`() {
        val current = PairingConfig(
            endpoints = listOf("https://192.168.1.4:1", "https://10.8.0.1:1", "https://192.168.1.9:1", "https://100.64.0.1:1", "https://pc.lan:1"),
            typedEndpoints = listOf("https://10.8.0.1:1"),
        )
        fun merged(vararg fresh: String) = repo.mergeEndpoints(fresh.toList(), current, connected = "https://192.168.1.9:1")
        assertEquals(
            listOf("https://192.168.1.5:1", "https://10.8.0.1:1", "https://192.168.1.9:1", "https://100.64.0.1:1", "https://pc.lan:1"),
            merged("https://192.168.1.5:1"),
        )
        assertFalse("https://100.64.0.1:1" in merged("https://100.64.0.2:1"))
        assertTrue("https://192.168.1.4:1" in merged("https://100.64.0.2:1"))
    }

    @Test
    fun `typed addresses survive connecting, those the form began with count as reported`() {
        val stale = "https://127.0.0.1:3"
        val typed = "https://127.0.0.1:1"
        val reported = "https://127.0.0.1:2"
        workstation.reply("GET /api/status", """{"ok":true,"endpoints":{"ordered":["$reported"]}}""")
        repo.settings.savePairing(workstation.pairing.copy(endpoints = listOf(workstation.endpoint, stale)))
        assertTrue(repo.pairManually("pc", "", workstation.pin, listOf(workstation.endpoint, stale, "127.0.0.1:1")))
        eventuallyTrue("connection") { repo.connectionState.value is ConnectionState.Connected }
        assertEquals(setOf(reported, workstation.endpoint, typed), repo.settings.pairing.value.endpoints.toSet())
        val restarted = SettingsStore(ApplicationProvider.getApplicationContext())
        assertEquals(listOf(typed), restarted.pairing.value.typedEndpoints)
    }

    @Test
    fun `a stored token that no header can carry means pairing again, not crashing`() {
        repo.settings.savePairing(workstation.pairing.copy(token = "token\n1"))
        val restarted = GrawdRepository(ApplicationProvider.getApplicationContext())
        assertEquals(ConnectionState.Unpaired, restarted.connectionState.value)
        restarted.connect()
        assertEquals(ConnectionState.Unpaired, restarted.connectionState.value)
        assertFalse(repo.pairManually("x", "abc\u200b", workstation.pin, listOf(workstation.endpoint)))
    }

    @Test
    fun `a link changes nothing until it is confirmed`() {
        connect()
        FakeWorkstation().use { other ->
            assertTrue(repo.proposePairing(other.link))
            assertEquals(workstation.pin, repo.settings.pairing.value.pin)
            repo.rejectProposedPairing()
            assertNull(repo.proposedPairing.value)
            assertEquals(workstation.pin, repo.settings.pairing.value.pin)
            assertTrue(other.requests.isEmpty())

            repo.proposePairing(other.link)
            repo.confirmProposedPairing()
            assertEquals(other.pin, repo.settings.pairing.value.pin)
            eventuallyTrue("new connection") {
                (repo.connectionState.value as? ConnectionState.Connected)?.endpoint == other.endpoint
            }
        }
        assertFalse(repo.proposePairing("grawd://pair?token=x"))
    }

    @Test
    fun `a blank token is kept only for the same workstation`() {
        repo.settings.savePairing(workstation.pairing)
        assertTrue(repo.pairManually("renamed", "", workstation.pin, listOf(workstation.endpoint)))
        assertEquals("token-1", repo.settings.pairing.value.token)
        assertFalse(repo.pairManually("x", "", "Z".repeat(43), listOf(workstation.endpoint)))
        assertFalse(repo.pairManually("x", "t", "", listOf(workstation.endpoint)))
    }

    @Test
    fun `renewing the token keeps the phone connected`() {
        connect()
        workstation.handle("POST /api/auth/rotate") {
            workstation.token = "token-2"
            workstation.json(200, """{"token":"token-2"}""")
        }
        runBlocking { repo.renewToken() }
        assertEquals("token-2", repo.settings.pairing.value.token)
        eventuallyTrue("reconnect") { repo.connectionState.value is ConnectionState.Connected }
    }

    @Test
    fun `being signed out is shown and not retried`() {
        connect()
        workstation.token = "renewed-elsewhere"
        workstation.closeSockets(4001)
        eventuallyTrue("signed out") {
            repo.connectionState.value == ConnectionState.Disconnected(DisconnectCause.SIGNED_OUT)
        }
        val asked = workstation.count("GET /api/status")
        Thread.sleep(2_500)
        assertEquals(asked, workstation.count("GET /api/status"))
    }

    // ---- Prompts and queue ------------------------------------------------------------------

    @Test
    fun `an undelivered prompt returns to the composer`() {
        openSession()
        workstation.reply("POST /api/sessions/$SESSION/prompt", """{"error":"no quota"}""", status = 500)
        val image = ImageAttachmentPayload("AAAA", "image/png")
        repo.sendPrompt("long text", listOf(image))
        eventuallyTrue("draft") { repo.unsentDrafts.value.isNotEmpty() }
        eventuallyTrue("error") { chat.error == "no quota" }
        assertFalse(chat.isRunning)
        assertTrue(chat.messages.isEmpty())
        val draft = repo.takeUnsentDrafts(SESSION).single()
        assertEquals(UnsentDraft(SESSION, "long text", listOf(image), draft.clientId), draft)
        assertTrue("handed out once", repo.takeUnsentDrafts(SESSION).isEmpty())

        workstation.reply("POST /api/sessions/$SESSION/prompt", """{"ok":true}""", status = 202)
        repo.sendPrompt("long text", listOf(image), draft.clientId)
        eventuallyTrue("resend") { workstation.count("POST /api/sessions/$SESSION/prompt") == 2 }
        eventuallyTrue("the turn is over already") { !chat.isRunning }
        repo.sendPrompt("long text", listOf(image))
        eventuallyTrue("new prompt") { workstation.count("POST /api/sessions/$SESSION/prompt") == 3 }
        val ids = workstation.requests.filter { it.method == "POST" }.map {
            Regex(""""clientId":"([A-Za-z0-9-]{1,64})"""").find(it.body.readUtf8())!!.groupValues[1]
        }
        assertEquals("the same prompt", ids[0], ids[1])
        assertNotEquals("another prompt", ids[0], ids[2])
    }

    private fun openTerminalSession(live: String = "") {
        openSession()
        workstation.reply("GET /api/sessions/$SESSION", sessionDetail(live).replace(""""title":"t"""", """"title":"t","terminalState":"synced""""))
        repo.reloadActiveSession(SESSION)
        eventuallyTrue("terminal") { chat.terminalState == "synced" }
    }

    private fun sentPrompts() = workstation.requests.filter { it.method == "POST" && it.path!!.endsWith("/prompt") }

    @Test
    fun `an image without text goes to a terminal under its name, and is shown once`() {
        openTerminalSession()
        workstation.reply("POST /api/sessions/$SESSION/prompt", """{"ok":true,"via":"terminal"}""", status = 202)
        val images = listOf(ImageAttachmentPayload("AAAA", "image/jpeg", "/x/@Kedi 1.jpg"), ImageAttachmentPayload("BBBB", "image/jpeg"))
        repo.sendPrompt("  ", images)
        val message = chat.messages.single()
        assertEquals("Kedi 1.jpg, image.jpg" to 2, message.text to message.imageCount)
        eventuallyTrue("prompt") { sentPrompts().size == 1 }
        val body = sentPrompts().single().body.readUtf8()
        assertTrue(body, """"text":"Kedi 1.jpg, image.jpg"""" in body)
        assertTrue(body, """{"data":"AAAA","mimeType":"image/jpeg","name":"/x/@Kedi 1.jpg"},{"data":"BBBB","mimeType":"image/jpeg"}""" in body)

        workstation.reply(
            "GET /api/sessions/$SESSION",
            """{"meta":{"id":"$SESSION","title":"t","terminalState":"synced"},"live":{"running":true},
                "messages":[{"id":"1","role":"user","text":"Kedi 1.jpg, image.jpg","imageCount":2}]}""",
        )
        repo.reloadActiveSession(SESSION)
        eventuallyTrue("recorded message, shown once") { chat.messages.map { it.id } == listOf("1") }
    }

    @Test
    fun `an image without text comes back without any when it could not be sent`() {
        openTerminalSession()
        workstation.reply("POST /api/sessions/$SESSION/prompt", """{"error":"no"}""", status = 502)
        val images = listOf(ImageAttachmentPayload("AAAA", "image/jpeg", "a.jpg"))
        repo.sendPrompt("", images)
        eventuallyTrue("draft") { repo.unsentDrafts.value.isNotEmpty() }
        val draft = repo.takeUnsentDrafts(SESSION).single()
        assertEquals("" to images, draft.text to draft.images)
        eventuallyTrue("no message") { chat.messages.isEmpty() }
    }

    @Test
    fun `an image without text waits in the queue of a terminal under its name`() {
        openTerminalSession(""","running":true""")
        eventuallyTrue("turn") { chat.isRunning }
        workstation.reply("POST /api/sessions/$SESSION/prompt", """{"ok":true,"queued":true,"id":"q1"}""", status = 202)
        repo.sendPrompt("", listOf(ImageAttachmentPayload("AAAA", "image/jpeg", "a.jpg")))
        eventuallyTrue("queue") { chat.queuedMessages == listOf(QueuedMessageItem("q1", "a.jpg", 1)) }
    }

    @Test
    fun `without a terminal an image needs no text, and what was typed always stays`() {
        openSession()
        workstation.reply("POST /api/sessions/$SESSION/prompt", """{"ok":true}""", status = 202)
        val images = listOf(ImageAttachmentPayload("AAAA", "image/jpeg", "a.jpg"))
        repo.sendPrompt("", images)
        assertEquals("", chat.messages.single().text)
        repo.closeActiveSession()
        openTerminalSession()
        repo.sendPrompt("look", images)
        eventuallyTrue("prompts") { sentPrompts().size == 2 }
        val texts = sentPrompts().map { Regex(""""text":"([^"]*)"""").find(it.body.readUtf8())!!.groupValues[1] }
        assertEquals(listOf("", "look"), texts)
    }

    @Test
    fun `images whose way to the terminal got lost are tried again as the same ones, later ones are new`() {
        openTerminalSession()
        val route = "/api/sessions/$SESSION/stage-attachments"
        val images = listOf(ImageAttachmentPayload("AAAA", "image/jpeg", "a.jpg"))
        fun stage() = runBlocking { repo.stageAttachments(SESSION, images) }
        workstation.handle("POST $route") { MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST) }
        assertFalse(stage())
        eventuallyTrue("what went wrong") { chat.error != null }
        workstation.reply("POST $route", """{"ok":true,"terminalAttachments":{"count":1,"summary":"1 KB, image/jpeg"}}""")
        assertTrue(stage())
        assertTrue(stage())
        workstation.reply("POST $route", """{"error":"Close this tab.","code":"terminal_tab_outdated"}""", status = 409)
        assertFalse(stage())
        eventuallyTrue("the refusal, also after the chat was loaded again") { chat.error == "Close this tab." }

        val bodies = workstation.requests.filter { it.path == route }.map { it.body.readUtf8() }
        assertTrue(bodies.all { """"images":[{"data":"AAAA","mimeType":"image/jpeg","name":"a.jpg"}]""" in it })
        val ids = bodies.map { Regex(""""clientId":"([A-Za-z0-9-]{1,64})""").find(it)!!.groupValues[1] }
        assertEquals("the lost request was repeated", ids[0], ids[1])
        assertEquals(4 to 3, ids.size to ids.toSet().size)
    }

    @Test
    fun `a prompt that was stopped before it began returns to the composer without an error`() {
        openSession()
        workstation.reply("POST /api/sessions/$SESSION/prompt", """{"ok":true,"cancelled":true}""", status = 202)
        val image = ImageAttachmentPayload("AAAA", "image/png")
        repo.sendPrompt("wait", listOf(image))
        eventuallyTrue("draft") { repo.unsentDrafts.value.isNotEmpty() }
        eventuallyTrue("end") { !chat.isRunning && chat.messages.isEmpty() }
        assertNull(chat.error)
        val draft = repo.takeUnsentDrafts(SESSION).single()
        assertEquals("wait" to listOf(image), draft.text to draft.images)
        val sent = workstation.requests.last { it.method == "POST" }.body.readUtf8()
        assertTrue(sent, """"clientId":"${draft.clientId}"""" in sent)
    }

    @Test
    fun `a stopped turn ends without being reported, even if it never began`() {
        openSession(""","running":true""")
        assertTrue(chat.isRunning)
        repo.isForeground = false
        workstation.reply("GET /api/sessions/$SESSION", """{"error":"busy"}""", status = 503)
        workstation.send("""{"type":"turn_completed","sessionId":"$SESSION","stopReason":"cancelled","title":"t","finalText":""}""")
        eventuallyTrue("end") { !chat.isRunning }
        assertTrue(repo.unreadSessionIds.value.isEmpty())
        workstation.send(permissionEvent("last"))
        val next = repo.nextEvents(1).single() as AppNotificationEvent.PermissionNeeded
        assertEquals("last", next.permission.requestId)
    }

    @Test
    fun `a reload that was overtaken by a prompt does not hide it`() {
        openSession()
        val reload = CountDownLatch(1)
        val acceptance = CountDownLatch(1)
        workstation.handle("GET /api/sessions/$SESSION") {
            reload.await(5, TimeUnit.SECONDS)
            workstation.json(200, sessionDetail())
        }
        workstation.handle("POST /api/sessions/$SESSION/prompt") {
            acceptance.await(5, TimeUnit.SECONDS)
            workstation.json(202, """{"ok":true}""")
        }
        repo.reloadActiveSession(SESSION, error = "done")
        eventuallyTrue("reload") { workstation.count("GET /api/sessions/$SESSION") == 2 }
        repo.sendPrompt("hi")
        eventuallyTrue("prompt") { workstation.count("POST /api/sessions/$SESSION/prompt") == 1 }
        workstation.send("""{"type":"stream_text","sessionId":"$SESSION","delta":"first words"}""")
        eventuallyTrue("stream") { repo.streamingText.value == "first words" }
        reload.countDown()
        eventuallyTrue("answer from before the prompt") { chat.error == "done" }
        assertEquals(listOf("hi"), chat.messages.map { it.text })
        assertTrue(chat.isRunning)
        assertEquals("first words", repo.streamingText.value)

        acceptance.countDown()
        workstation.reply(
            "GET /api/sessions/$SESSION",
            """{"meta":{"id":"$SESSION","title":"t"},"live":{"running":true},"messages":[{"id":"1","role":"user","text":"hi"}]}""",
        )
        repo.reloadActiveSession(SESSION)
        eventuallyTrue("recorded prompt, shown once") { chat.messages.map { it.id } == listOf("1") }

        repo.sendPrompt("queued")
        workstation.reply("GET /api/sessions/$SESSION", sessionDetail())
        repo.reloadActiveSession(SESSION, error = "over")
        eventuallyTrue("end of the turn") { chat.error == "over" && !chat.isRunning }
        assertTrue(chat.messages.isEmpty())
    }

    @Test
    fun `an update from before a prompt does not hide it`() {
        openSession()
        val acceptance = CountDownLatch(1)
        workstation.handle("POST /api/sessions/$SESSION/prompt") {
            acceptance.await(5, TimeUnit.SECONDS)
            workstation.json(202, """{"ok":true}""")
        }
        repo.sendPrompt("hi")
        workstation.send(
            """{"type":"transcript_updated","sessionId":"$SESSION","messages":[{"id":"1","text":"old"}],"isRunning":false,"liveActivity":""}""",
        )
        eventuallyTrue("update") { chat.messages.any { it.id == "1" } }
        assertEquals(listOf("old", "hi"), chat.messages.map { it.text })
        assertTrue(chat.isRunning)
        acceptance.countDown()
    }

    @Test
    fun `a prompt the workstation queued is listed once`() {
        openSession()
        workstation.handle("POST /api/sessions/$SESSION/prompt") {
            workstation.send("""{"type":"queue_updated","sessionId":"$SESSION","queuedMessages":[{"id":"q1","text":"hi"}]}""")
            workstation.json(202, """{"ok":true,"queued":true,"id":"q1"}""")
        }
        repo.sendPrompt("hi")
        eventuallyTrue("queue") { chat.messages.isEmpty() && chat.queuedMessages.isNotEmpty() }
        Thread.sleep(100)
        assertEquals(listOf("q1"), chat.queuedMessages.map { it.id })
    }

    @Test
    fun `a queued message that is already gone is not handed to the editor`() {
        openSession()
        workstation.reply("POST /api/sessions/$SESSION/queue-remove", """{"error":"gone"}""", status = 409)
        val message = QueuedMessageItem("q1", "text")
        repo.editQueuedMessage(message)
        eventuallyTrue("error") { chat.error == "gone" }
        assertTrue(repo.unsentDrafts.value.isEmpty())
        workstation.reply("POST /api/sessions/$SESSION/queue-remove", """{"ok":true}""")
        repo.editQueuedMessage(message)
        eventuallyTrue("draft") { repo.unsentDrafts.value.singleOrNull()?.text == "text" }
    }

    @Test
    fun `an error ends the stream so the chat keeps updating`() {
        openSession()
        workstation.send("""{"type":"stream_text","sessionId":"$SESSION","delta":"half a rep"}""")
        eventuallyTrue("stream") { repo.streamingText.value == "half a rep" && chat.hasStreamingText }
        workstation.send("""{"type":"turn_error","sessionId":"$SESSION","error":"crashed"}""")
        eventuallyTrue("error") { chat.error == "crashed" && repo.streamingText.value.isEmpty() && !chat.isRunning }
        Thread.sleep(200)
        assertEquals("still shown after the reload", "crashed", chat.error)
        workstation.send(
            """{"type":"transcript_updated","sessionId":"$SESSION","messages":[{"id":"1","text":"later"}],"isRunning":false}""",
        )
        eventuallyTrue("update") { chat.messages.singleOrNull()?.text == "later" }
    }

    // ---- Live updates -----------------------------------------------------------------------

    private fun message(id: String, text: String) = """{"id":"$id","role":"assistant","text":"$text"}"""

    private fun openRevision5() {
        val messages = "${message("1", "one")},${message("2", "two")},${message("3", "three")}"
        workstation.handle("GET /api/sessions/$SESSION") {
            MockResponse().setBody(sessionDetail().dropLast(1) + ""","rev":5,"messages":[$messages]}""")
        }
        connect()
        repo.openSession(SESSION)
        eventuallyTrue("session") { !chat.isLoading && chat.rev == 5L }
    }

    private fun delta(baseRev: Int, rev: Int, upserts: String = "", order: String, session: String = SESSION) =
        """{"type":"session_delta","sessionId":"$session","baseRev":$baseRev,"rev":$rev,"payload":{"rev":$rev,""" +
            """"upserts":[$upserts],"removedIds":[],"messageOrder":[$order],"isRunning":true}}"""

    @Test
    fun `an open chat is watched for changes until it is closed`() {
        openRevision5()
        eventuallyTrue("watch") {
            workstation.messages.lastOrNull() == """{"type":"watch","sessionId":"$SESSION","delta":true,"rev":5}"""
        }
        repo.closeActiveSession()
        eventuallyTrue("unwatch") { workstation.messages.lastOrNull() == """{"type":"unwatch","sessionId":"$SESSION"}""" }
    }

    @Test
    fun `a delta changes, adds, removes and orders messages without loading the chat again`() {
        openRevision5()
        val untouched = chat.messages[0]
        val loads = workstation.count("GET /api/sessions/$SESSION")
        workstation.send(delta(5, 6, "${message("3", "changed")},${message("4", "four")}", """"4","1","3""""))
        eventuallyTrue("delta") { chat.rev == 6L }
        assertEquals(listOf("four", "one", "changed"), chat.messages.map { it.text })
        assertTrue("unchanged messages are recognised by identity", untouched === chat.messages[1])
        assertTrue(chat.isRunning)
        assertEquals("not mentioned", "t", chat.title)
        workstation.send(delta(6, 7, order = """"1""""))
        eventuallyTrue("next delta") { chat.rev == 7L }
        assertEquals(loads, workstation.count("GET /api/sessions/$SESSION"))
    }

    @Test
    fun `a gap between deltas loads the chat once`() {
        openRevision5()
        val loads = workstation.count("GET /api/sessions/$SESSION")
        val release = CountDownLatch(1)
        workstation.handle("GET /api/sessions/$SESSION") {
            release.await(5, TimeUnit.SECONDS)
            MockResponse().setBody(sessionDetail().dropLast(1) + ""","rev":9,"messages":[${message("9", "nine")}]}""")
        }
        workstation.send(delta(7, 8, message("8", "eight"), """"1","8""""))
        workstation.send(delta(8, 9, message("9", "nine"), """"9""""))
        eventuallyTrue("reload") { workstation.count("GET /api/sessions/$SESSION") > loads }
        assertEquals("nothing is guessed", listOf("one", "two", "three"), chat.messages.map { it.text })
        Thread.sleep(200)
        release.countDown()
        eventuallyTrue("new state") { chat.rev == 9L }
        assertEquals(listOf("nine"), chat.messages.map { it.text })
        assertEquals(loads + 1, workstation.count("GET /api/sessions/$SESSION"))
    }

    @Test
    fun `updates of other chats and older updates are ignored`() {
        openRevision5()
        val other = "00000000-4f89-11d3-9a0c-0305e82c3301"
        workstation.send(delta(5, 6, order = "", session = other))
        workstation.send("""{"type":"transcript_updated","sessionId":"$other","rev":9,"messages":[]}""")
        workstation.send("""{"type":"stream_text","sessionId":"$other","delta":"x"}""")
        workstation.send("""{"type":"transcript_updated","sessionId":"$SESSION","rev":4,"messages":[]}""")
        workstation.send(delta(5, 6, order = """"2""""))
        eventuallyTrue("own delta") { chat.rev == 6L }
        assertEquals(listOf("two"), chat.messages.map { it.text })
        assertEquals("", repo.streamingText.value)
    }

    @Test
    fun `an update does not reopen a closed chat`() {
        openRevision5()
        repo.closeActiveSession()
        workstation.send(delta(5, 6, order = """"1""""))
        workstation.send("""{"type":"transcript_updated","sessionId":"$SESSION","rev":7,"messages":[]}""")
        workstation.send(permissionEvent("after"))
        eventuallyTrue("later event") { repo.pendingPermissions.value.isNotEmpty() }
        assertNull(repo.activeChat.value)
    }

    @Test
    fun `a chat that has not changed is confirmed without sending it again`() {
        workstation.handle("GET /api/sessions/$SESSION") { request ->
            if (request.getHeader("If-None-Match") == "W/\"5\"") MockResponse().setResponseCode(304)
            else MockResponse().setHeader("ETag", "W/\"5\"")
                .setBody(sessionDetail().dropLast(1) + ""","rev":5,"messages":[${message("1", "one")}]}""")
        }
        connect()
        repo.openSession(SESSION)
        eventuallyTrue("session") { !chat.isLoading }
        repo.closeActiveSession()
        repo.openSession(SESSION)
        eventuallyTrue("conditional request") {
            workstation.requests.any { it.getHeader("If-None-Match") == "W/\"5\"" }
        }
        repo.reloadActiveSession(SESSION, error = "done")
        eventuallyTrue("reload") { chat.error == "done" }
        assertEquals(listOf("one"), chat.messages.map { it.text })
    }

    @Test
    fun `a new reload replaces the one before`() {
        openSession()
        val first = CountDownLatch(1)
        workstation.handle("GET /api/sessions/$SESSION") {
            first.await(5, TimeUnit.SECONDS)
            MockResponse().setBody(sessionDetail().replace("\"t\"", "\"outdated\""))
        }
        repo.reloadActiveSession(SESSION)
        eventuallyTrue("first reload") { workstation.count("GET /api/sessions/$SESSION") >= 2 }
        workstation.reply("GET /api/sessions/$SESSION", sessionDetail().replace("\"t\"", "\"latest\""))
        repo.reloadActiveSession(SESSION)
        eventuallyTrue("second reload") { chat.title == "latest" }
        first.countDown()
        Thread.sleep(200)
        assertEquals("latest", chat.title)
    }

    // ---- Notifications ----------------------------------------------------------------------

    @Test
    fun `no event is lost while nobody is listening, and their order is kept`() {
        connect()
        val ids = (1..300).map { "p$it" }
        ids.forEach { workstation.send(permissionEvent(it)) }
        eventuallyTrue("all requests") { repo.pendingPermissions.value.size == ids.size }
        val received = runBlocking { withTimeout(5_000) { repo.notifications.take(ids.size).toList() } }
        assertEquals(ids, received.map { (it as AppNotificationEvent.PermissionNeeded).permission.requestId })
    }

    @Test
    fun `notifications are only taken back when there can be one`() {
        openSession()
        repo.closeActiveSession()
        repo.openSession(SESSION)
        repo.closeActiveSession()
        repo.isForeground = false
        workstation.send("""{"type":"turn_completed","sessionId":"$SESSION","title":"Done","finalText":"x"}""")
        eventuallyTrue("unread") { SESSION in repo.unreadSessionIds.value }
        repo.isForeground = true
        repo.openSession(SESSION)
        eventuallyTrue("read") { SESSION !in repo.unreadSessionIds.value }
        val received = runBlocking { withTimeout(5_000) { repo.notifications.take(2).toList() } }
        assertTrue("$received", received[0] is AppNotificationEvent.TurnCompleted)
        assertEquals(AppNotificationEvent.ClearSession(SESSION), received[1])
    }

    private fun GrawdRepository.nextEvents(count: Int) =
        runBlocking { withTimeout(5_000) { notifications.take(count).toList() } }

    private fun hello(vararg permissionIds: String) = """{"type":"hello","pendingPermissions":[""" +
        permissionIds.joinToString(",") { """{"requestId":"$it","sessionId":"$SESSION","title":"$it"}""" } + "]}"

    private fun AppNotificationEvent.requestId() = when (this) {
        is AppNotificationEvent.PermissionNeeded -> permission.requestId
        is AppNotificationEvent.QuestionNeeded -> question.requestId
        else -> toString()
    }

    @Test
    fun `a request made while disconnected is announced once, however often the phone reconnects`() {
        connect()
        workstation.send(permissionEvent("known"))
        workstation.send(hello("known", "missed"))
        workstation.send(hello("known", "missed"))
        workstation.send(permissionEvent("last"))
        assertEquals(listOf("known", "missed", "last"), repo.nextEvents(3).map { it.requestId() })
        assertTrue(SESSION in repo.unreadSessionIds.value)

        val restarted = GrawdRepository(ApplicationProvider.getApplicationContext())
        eventuallyTrue("its own socket") { workstation.socketCount == 2 }
        workstation.send(hello("known", "missed"))
        workstation.send(permissionEvent("after restart"))
        assertEquals(listOf("after restart"), restarted.nextEvents(1).map { it.requestId() })
        restarted.unpair()
    }

    @Test
    fun `a question asked while disconnected is announced once, and not after it was answered`() {
        connect()
        fun question(id: String) = """{"requestId":"$id","sessionId":"$SESSION","questions":[{"key":"a","question":"?"}]}"""
        workstation.reply("GET /api/sessions", """{"sessions":[{"id":"$SESSION","title":"mine","hasPendingQuestion":true}]}""")
        workstation.reply("GET /api/sessions/$SESSION", sessionDetail(""","pendingQuestion":${question("q1")}"""))
        workstation.send(hello())
        val announced = repo.nextEvents(1).single() as AppNotificationEvent.QuestionNeeded
        assertEquals("q1", announced.question.requestId)
        assertEquals("mine", announced.sessionTitle)

        val asked = workstation.count("GET /api/sessions/$SESSION")
        workstation.send(hello())
        eventuallyTrue("another look") { workstation.count("GET /api/sessions/$SESSION") > asked }
        workstation.send("""{"type":"question_resolved","sessionId":"$SESSION","requestId":"q1"}""")
        assertEquals(AppNotificationEvent.ClearSession(SESSION), repo.nextEvents(1).single())
        workstation.send(hello())
        eventuallyTrue("a list from before the answer") { workstation.count("GET /api/sessions/$SESSION") > asked + 1 }
        Thread.sleep(200)
        workstation.send("""{"type":"question_request","sessionId":"$SESSION","sessionTitle":"","question":${question("q1")}}""")
        workstation.send(permissionEvent("last"))
        assertEquals("only what the workstation asks again", listOf("q1", "last"), repo.nextEvents(2).map { it.requestId() })
    }

    @Test
    fun `a failed turn is reported like a finished one, each under its own title`() {
        openSession() // Its title is "t"
        val other = "00000000-4f89-11d3-9a0c-0305e82c3301"
        workstation.reply("GET /api/sessions", """{"sessions":[{"id":"$other","title":"other"}]}""")
        repo.refreshSessions()
        eventuallyTrue("list") { repo.sessions.value.isNotEmpty() }
        workstation.send("""{"type":"turn_error","sessionId":"$other","error":"quota exhausted"}""")
        eventuallyTrue("unread") { other in repo.unreadSessionIds.value }
        workstation.send("""{"type":"turn_completed","sessionId":"$other","title":"","finalText":"x"}""")
        workstation.send("""{"type":"turn_error","sessionId":"$SESSION","error":"crashed"}""")
        val events = repo.nextEvents(3)
        assertEquals(AppNotificationEvent.TurnFailed(other, "other", "quota exhausted"), events[0])
        assertEquals(AppNotificationEvent.TurnCompleted(other, "other", "x"), events[1])
        assertEquals(AppNotificationEvent.TurnFailed(SESSION, "t", "crashed"), events[2])
        assertEquals("the open chat shows it itself", setOf(other), repo.unreadSessionIds.value)
    }

    // ---- Mode, permissions and questions ----------------------------------------------------

    @Test
    fun `a refused mode change shows the mode the agent is really in`() {
        openSession()
        assertEquals("bypass", chat.currentModeId)
        workstation.reply("POST /api/sessions/$SESSION/config", """{"error":"turn running"}""", status = 409)
        // Even when the workstation cannot be asked for its state afterwards
        workstation.reply("GET /api/sessions/$SESSION", """{"error":"busy"}""", status = 503)
        repo.updateActiveConfig(modeId = "default")
        eventuallyTrue("revert") { chat.error == "turn running" }
        assertEquals("bypass", chat.currentModeId)
    }

    @Test
    fun `a permission stays until the workstation accepts the answer`() {
        openSession()
        workstation.send(permissionEvent("p1"))
        workstation.send(permissionEvent("p2"))
        eventuallyTrue("both requests") { repo.pendingPermissions.value.size == 2 }
        workstation.reply(
            "GET /api/sessions/$SESSION",
            sessionDetail(""","pendingPermissions":[{"requestId":"p1","sessionId":"$SESSION"},{"requestId":"p2","sessionId":"$SESSION"}]"""),
        )

        workstation.reply("POST /api/permissions/p1", """{"error":"busy"}""", status = 503)
        repo.respondToPermission(permission, "yes")
        eventuallyTrue("failure") { chat.error == "busy" && repo.respondingPermissionIds.value.isEmpty() }
        assertEquals(listOf("p1", "p2"), repo.pendingPermissions.value.map { it.requestId })

        val release = CountDownLatch(1)
        workstation.handle("POST /api/permissions/p1") {
            release.await(5, TimeUnit.SECONDS)
            workstation.json(200, "{}")
        }
        repo.respondToPermission(permission, "yes")
        repo.respondToPermission(permission, "yes")
        eventuallyTrue("request") { workstation.count("POST /api/permissions/p1") == 2 }
        assertEquals(setOf("p1"), repo.respondingPermissionIds.value)
        assertEquals(2, repo.pendingPermissions.value.size)
        release.countDown()
        eventuallyTrue("removal") { repo.pendingPermissions.value.map { it.requestId } == listOf("p2") }
        assertEquals("a double tap answers once", 2, workstation.count("POST /api/permissions/p1"))
    }

    @Test
    fun `a request that arrives during a reload is not lost`() {
        openSession()
        workstation.handle("GET /api/sessions/$SESSION") {
            workstation.send(permissionEvent("late"))
            eventuallyTrue("event") { repo.pendingPermissions.value.isNotEmpty() }
            MockResponse().setBody(sessionDetail())
        }
        repo.reloadActiveSession(SESSION, error = "done")
        eventuallyTrue("reload") { chat.error == "done" }
        assertEquals(listOf("late"), repo.pendingPermissions.value.map { it.requestId })
    }

    @Test
    fun `a request answered elsewhere disappears with the next reload`() {
        openSession(""","pendingPermissions":[{"requestId":"p1","sessionId":"$SESSION"}]""")
        assertEquals(1, repo.pendingPermissions.value.size)
        workstation.reply("GET /api/sessions/$SESSION", sessionDetail())
        workstation.reply("POST /api/permissions/p1", """{"error":"answered"}""", status = 404)
        repo.respondToPermission(permission, "yes")
        eventuallyTrue("removal") { repo.pendingPermissions.value.isEmpty() }
    }

    @Test
    fun `a question that could not be skipped comes back`() {
        val question = """{"requestId":"q1","sessionId":"$SESSION","questions":[{"key":"a","question":"?","options":["x"]}]}"""
        openSession(""","pendingQuestion":$question""")
        assertEquals("q1", chat.pendingQuestion?.requestId)
        workstation.reply("POST /api/sessions/$SESSION/question-answer", """{"error":"terminal closed"}""", status = 409)
        repo.dismissQuestion("q1")
        eventuallyTrue("return") { chat.pendingQuestion?.requestId == "q1" && chat.error == "terminal closed" }
    }

    // ---- Home -------------------------------------------------------------------------------

    @Test
    fun `the last list is shown before the workstation answers, but not after unpairing`() {
        workstation.reply("GET /api/sessions", """{"sessions":[{"id":"$SESSION","title":"saved","status":"running"}]}""")
        connect()
        eventuallyTrue("list") { repo.sessions.value.isNotEmpty() }
        val context = ApplicationProvider.getApplicationContext<Application>()
        val cache = SessionListCache(context, repo.api.json)
        eventuallyTrue("saved") { cache.load(workstation.pin).isNotEmpty() }

        val release = CountDownLatch(1)
        workstation.handle("GET /api/sessions") {
            release.await(5, TimeUnit.SECONDS)
            workstation.json(200, """{"sessions":[]}""")
        }
        val restarted = GrawdRepository(context)
        eventuallyTrue("saved list") { restarted.sessions.value.singleOrNull()?.title == "saved" }
        assertTrue(restarted.areSessionsLoaded.value)
        assertEquals("not known to be still running", "idle", restarted.sessions.value.single().status)
        release.countDown()
        eventuallyTrue("current list") { restarted.sessions.value.isEmpty() }
        restarted.unpair()
        assertTrue(cache.load(workstation.pin).isEmpty())
    }

    @Test
    fun `only a refresh by the user shows the indicator`() {
        connect()
        val release = CountDownLatch(1)
        workstation.handle("GET /api/sessions") {
            release.await(5, TimeUnit.SECONDS)
            workstation.json(200, """{"sessions":[]}""")
        }
        repo.refreshSessions()
        assertFalse(repo.isRefreshingSessions.value)
        repo.refreshSessions(showIndicator = true)
        assertTrue(repo.isRefreshingSessions.value)
        release.countDown()
        eventuallyTrue("end") { !repo.isRefreshingSessions.value }
    }

    @Test
    fun `failures on the home screen are reported`() {
        connect()
        workstation.reply("DELETE /api/sessions/$SESSION", """{"error":"open in terminal"}""", status = 409)
        repo.deleteSession(SESSION)
        eventuallyTrue("error") { repo.homeError.value == "open in terminal" }
    }

    @Test
    fun `a late response does not reopen a closed chat`() {
        openSession()
        val release = CountDownLatch(1)
        val answered = CountDownLatch(1)
        workstation.handle("GET /api/sessions/$SESSION") {
            release.await(5, TimeUnit.SECONDS)
            answered.countDown()
            MockResponse().setBody(sessionDetail())
        }
        repo.reloadActiveSession(SESSION)
        repo.closeActiveSession()
        release.countDown()
        answered.await(5, TimeUnit.SECONDS)
        Thread.sleep(200)
        assertNull(repo.activeChat.value)
    }

    @Test
    fun `a session that starts at the PC appears without reopening the app`() {
        connect()
        eventuallyTrue("first list") { repo.areSessionsLoaded.value && repo.sessions.value.isEmpty() }
        workstation.reply("GET /api/sessions", """{"sessions":[{"id":"$SESSION","title":"from the PC","isActive":true}]}""")
        workstation.send("""{"type":"sessions_changed"}""")
        eventuallyTrue("new session") { repo.sessions.value.map { it.title } == listOf("from the PC") }
    }

    @Test
    fun `subagents and tasks of a running turn appear before it ends`() {
        openSession()
        workstation.send(
            """{"type":"stream_overview","sessionId":"$SESSION","subagents":[{"id":"a","title":"helper","status":"running"}],"backgroundTasks":[],"artifacts":[]}""",
        )
        eventuallyTrue("subagent") { repo.activeChat.value?.subagents?.singleOrNull()?.title == "helper" }
        assertEquals(SESSION, repo.activeChat.value?.sessionId)
    }
}
