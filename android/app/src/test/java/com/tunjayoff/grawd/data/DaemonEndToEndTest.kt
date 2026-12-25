package com.tunjayoff.grawd.data

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tunjayoff.grawd.FakeKeystore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

/** The app's data layer against the real daemon, which runs in a temporary home with a scripted `agy`. */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class DaemonEndToEndTest {
    @Serializable
    private data class Started(val link: String, val home: String, val sessionId: String)

    private lateinit var daemon: Process
    private lateinit var started: Started
    private lateinit var repo: GrawdRepository

    @Before
    fun setUp() {
        val directory = File("../../daemon").canonicalFile
        assumeTrue("run `npm ci` in daemon/ first", File(directory, "node_modules/ws").isDirectory)
        daemon = try {
            ProcessBuilder("node", "test/helpers/serve.js").directory(directory)
                .redirectError(ProcessBuilder.Redirect.INHERIT).start()
        } catch (e: IOException) {
            assumeTrue("node is not installed: ${e.message}", false)
            return
        }
        started = Json.decodeFromString(daemon.inputStream.bufferedReader().readLine())
        FakeKeystore.install()
        repo = GrawdRepository(ApplicationProvider.getApplicationContext())
        repo.isForeground = true
        assertTrue(repo.proposePairing(started.link))
        repo.confirmProposedPairing()
        awaitConnection()
    }

    @After
    fun tearDown() {
        if (::repo.isInitialized) repo.unpair()
        if (::daemon.isInitialized) {
            daemon.outputStream.close()
            daemon.waitFor()
        }
    }

    private fun awaitConnection() =
        eventuallyTrue("connection") { repo.connectionState.value is ConnectionState.Connected }

    private val chat get() = repo.activeChat.value!!

    @Test
    fun `pairs, creates a session, approves requests and renews the token`() {
        eventuallyTrue("sessions") { repo.sessions.value.any { it.title == "Merhaba dünya" } }

        val sessionId = runBlocking { repo.createAndOpenSession(started.home, "model-b", "default", null) }
        assertEquals("model-b", chat.currentModelId)

        repo.sendPrompt("PERMISSIONS please")
        for (command in listOf("first", "second")) {
            val permission = eventually(command) {
                repo.pendingPermissions.value.firstOrNull { it.rawInput["CommandLine"] == JsonPrimitive(command) }
            }
            assertEquals(sessionId, permission.sessionId)
            repo.respondToPermission(permission, "yes")
        }
        eventuallyTrue("turn end") { repo.pendingPermissions.value.isEmpty() && !chat.isRunning }

        val oldToken = repo.settings.pairing.value.token
        runBlocking { repo.renewToken() }
        assertNotEquals(oldToken, repo.settings.pairing.value.token)
        awaitConnection()

        // A client that still has the old token is out
        val stale = ApiClient()
        val stalePairing = repo.settings.pairing.value.copy(token = oldToken)
        assertEquals(Discovery.SignedOut, runBlocking { stale.discoverBestEndpoint(stalePairing) })
    }

    @Test
    fun `refused changes and failed prompts leave the phone in step with the daemon`() {
        runBlocking { repo.createAndOpenSession(started.home, null, "bypass", null) }
        repo.sendPrompt("SLOW")
        eventuallyTrue("running") { runBlocking { repo.api.getSession(chat.sessionId) }.live?.running == true }
        repo.updateActiveConfig(modeId = "default")
        eventuallyTrue("refusal") { chat.error != null && !chat.isLoading }
        assertEquals("bypass", chat.currentModeId)

        repo.sendPrompt("queued")
        val queued = eventually("queue") { chat.queuedMessages.singleOrNull { !it.id.startsWith("local-") } }
        repo.editQueuedMessage(queued)
        eventuallyTrue("draft") { repo.takeUnsentDrafts(chat.sessionId).singleOrNull()?.text == "queued" }
        repo.cancelActiveTurn()
        eventuallyTrue("stopped") { !chat.isRunning }

        repo.updateActiveConfig(modeId = "default")
        eventuallyTrue("safe mode") {
            runBlocking { repo.api.getSession(chat.sessionId) }.live?.currentModeId == "default"
        }
    }

    @Test
    fun `a long conversation is loaded back to its beginning`() {
        val logs = File(started.home, ".gemini/antigravity-cli/brain/${started.sessionId}/.system_generated/logs").apply { mkdirs() }
        File(logs, "transcript.jsonl").writeText(
            """{"step_index":0,"type":"USER_INPUT","source":"USER_EXPLICIT","content":"the task"}""" + "\n" +
                (1..600).joinToString("") { """{"step_index":$it,"type":"PLANNER_RESPONSE","content":"r$it"}""" + "\n" },
        )
        repo.openSession(started.sessionId)
        eventuallyTrue("end") { chat.messages.lastOrNull()?.text == "r600" && !chat.isLoading }
        while (chat.hasMoreEarlier) {
            val oldest = chat.oldestMessageId
            repo.loadEarlierMessages()
            eventuallyTrue("page") { chat.oldestMessageId != oldest }
        }
        assertEquals(listOf("the task") + (1..600).map { "r$it" }, (chat.earlier.messages + chat.messages).map { it.text })
    }

    @Test
    fun `files of the session are searched by name`() = runBlocking {
        val folder = File(started.home, "proje").apply { mkdirs() }
        File(folder, "alt klasör").mkdirs()
        File(folder, "alt klasör/çıktı.txt").writeText("")
        val sessionId = repo.createAndOpenSession(folder.path, null, null, null)
        assertEquals(listOf(WorkspaceFile("alt klasör/çıktı.txt", "file")), repo.searchFiles(sessionId, "çıktı"))
        assertEquals(listOf(WorkspaceFile("alt klasör/", "directory")), repo.searchFiles(sessionId, ""))
        assertEquals(emptyList<WorkspaceFile>(), repo.searchFiles(sessionId, "../"))
        assertEquals("not a daemon without this route", null, repo.searchFiles("3f2504e0-4f89-11d3-9a0c-0305e82c3301", "a"))
        assertEquals(1, repo.searchFiles(sessionId, "alt")?.count { it.isDirectory })
    }

    @Test
    fun `files are read with ranges over the pinned connection`() = runBlocking {
        val log = File(started.home, "task çıktı.log").apply { writeText("begin\n" + "x".repeat(5000) + "\nend") }
        assertEquals("begin", String(repo.api.readFileBytes(log.path, "", 5)))
        assertEquals("end", String(repo.api.readFileTail(log.path, "", 3)))
    }
}
