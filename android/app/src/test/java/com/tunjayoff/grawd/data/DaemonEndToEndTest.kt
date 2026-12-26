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
    private data class Started(val link: String, val home: String, val sessionId: String, val threeTurnsId: String, val terminalId: String, val rewindId: String, val nextId: String)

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
    fun `the setting of agy that turns approvals off and the number of sessions arrive`() {
        eventuallyTrue("counts") { repo.sessionCounts.value?.all == repo.sessions.value.size }
        assertTrue(repo.sessions.value.size >= 3)
        assertEquals(false, repo.alwaysProceed.value)
        File(started.home, ".gemini/antigravity-cli/settings.json").writeText("""{"toolPermission":"always-proceed"}""")
        repo.refreshStatus(forceUsage = false)
        eventuallyTrue("setting") { repo.alwaysProceed.value }
        repo.unpair()
        assertEquals(false to null, repo.alwaysProceed.value to repo.sessionCounts.value)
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

    private fun open(sessionId: String) {
        repo.openSession(sessionId)
        eventuallyTrue("session") { chat.sessionId == sessionId && !chat.isLoading }
    }

    @Test
    fun `a match that is far away is loaded in one go`() {
        val logs = File(started.home, ".gemini/antigravity-cli/brain/${started.sessionId}/.system_generated/logs").apply { mkdirs() }
        File(logs, "transcript.jsonl").writeText(
            """{"step_index":0,"type":"USER_INPUT","source":"USER_EXPLICIT","content":"İLK görev (a.*b)"}""" + "\n" +
                (1..1200).joinToString("") { """{"step_index":$it,"type":"PLANNER_RESPONSE","content":"r$it"}""" + "\n" },
        )
        open(started.sessionId)
        val found = runBlocking { repo.searchMessages(started.sessionId, "ilk gorev (A.*") }
        val match = found.matches.single()
        assertEquals("user" to "İLK görev (a.*b)", match.role to match.snippet)
        assertTrue(runBlocking { repo.searchMessages(started.sessionId, "r.2") }.matches.isEmpty())
        assertTrue(chat.oldestMessageId != match.messageId)
        assertTrue(runBlocking { repo.loadMessagesUntil(started.sessionId, match.messageId) })
        assertEquals(match.messageId, chat.oldestMessageId)
        assertEquals(1201, chat.earlier.messages.size + chat.messages.size)
        assertEquals(1201, (chat.earlier.messages + chat.messages).distinctBy { it.id }.size)
    }

    @Test
    fun `a session is renamed and found by its new name`() {
        eventuallyTrue("capabilities") { repo.capabilities.value.containsAll(setOf("rename", "fork", "search")) }
        open(started.sessionId)
        assertTrue(chat.actions.canRename)
        val renamed = runBlocking { repo.renameSession(started.sessionId, "  Yeni\nIŞIK  ") }
        assertEquals("Yeni IŞIK" to true, renamed.title to renamed.isOnlyInGrawd)
        assertEquals("Yeni IŞIK", chat.title)
        repo.searchSessions("ışık")
        eventuallyTrue("search") { repo.sessions.value.singleOrNull()?.title == "Yeni IŞIK" }
        val refusal = runCatching { runBlocking { repo.renameSession(started.sessionId, " ") } }.exceptionOrNull()
        assertEquals("title_empty", (refusal as ApiException).code)
    }

    @Test
    fun `a fork has the history before the message and leads back to where it came from`() {
        open(started.threeTurnsId)
        eventuallyTrue("version of agy") {
            repo.reloadActiveSession(started.threeTurnsId)
            chat.actions.fork
        }
        val message = chat.messages.first { it.text == "üç" }
        val fork = runBlocking { repo.forkSession(started.threeTurnsId, message.id) }!!
        assertEquals("üç", fork.text)
        open(fork.session.sessionId)
        assertEquals(listOf("bir", "yanıt 1", "IŞIK nerede", "yanıt 2"), chat.messages.map { it.text })
        assertEquals(ForkedFrom(started.threeTurnsId, "Üç tur", exists = true), chat.forkedFrom)
        val inherited = runBlocking { repo.searchMessages(chat.sessionId, "isik") }.matches.single()
        assertEquals(chat.messages[2].id, inherited.messageId)

        val gone = runCatching { runBlocking { repo.forkSession(started.threeTurnsId, "step-9-zz") } }.exceptionOrNull()
        assertEquals("fork_target_gone", (gone as ApiException).code)
        assertTrue(repo.forkingMessageIds.value.isEmpty())
    }

    @Test
    fun `a task is stopped in the terminal, and a panel there is seen and closed`() {
        eventuallyTrue("capabilities") { repo.capabilities.value.containsAll(setOf("terminal_panel", "stop_tasks")) }
        val sessionId = started.terminalId
        open(sessionId)
        assertTrue(chat.actions.canStopEach && !chat.actions.canStopAll)
        val task = chat.backgroundTasks.single()
        assertTrue(task.isRunning && task.isCommand)
        runBlocking { repo.stopTasks(sessionId, StopTarget.Task(task.id)) }
        eventuallyTrue("the stopped task") { chat.backgroundTasks.single().status == "stopped" }
        val again = runCatching { runBlocking { repo.stopTasks(sessionId, StopTarget.Task(task.id)) } }.exceptionOrNull()
        assertEquals("task_not_running", (again as ApiException).code)
        val everything = runCatching { runBlocking { repo.stopTasks(sessionId, StopTarget.Everything) } }.exceptionOrNull()
        assertEquals("stop_not_supported", (everything as ApiException).code)

        fun openPanel() = daemon.outputStream.run {
            write("panel\n".toByteArray())
            flush()
        }
        assertEquals(null, chat.terminalPanel)
        openPanel()
        val panel = eventually("the panel, without asking for it") { chat.terminalPanel }
        assertEquals(TerminalPanel("panel", "Tasks", listOf("escape")), panel)
        val screen = runBlocking { repo.loadTerminalScreen(sessionId) }
        assertTrue(screen.canClose && screen.cols > 0 && screen.lines.any { "npm run dev" in it && "cancelled" in it })
        val refusals = listOf("enter" to screen.screenId, "escape" to "something else").map { (key, screenId) ->
            (runCatching { runBlocking { repo.api.pressTerminalKey(sessionId, key, screenId) } }.exceptionOrNull() as ApiException).code
        }
        assertEquals(listOf("key_not_allowed", "terminal_screen_changed"), refusals)
        assertTrue(runBlocking { repo.closeTerminalPanel(sessionId, screen) }.isPanelGone)
        eventuallyTrue("the end of the panel") { chat.terminalPanel == null }

        openPanel()
        eventuallyTrue("the panel again") { chat.terminalPanel == panel }
        runBlocking { repo.closeTerminalPanel(sessionId, panel) }
        eventuallyTrue("its end") { chat.terminalPanel == null }
        runBlocking { repo.closeTerminalPanel(sessionId, panel) } // Closed at the PC meanwhile: nothing is pressed then
        assertEquals("composer", runBlocking { repo.loadTerminalScreen(sessionId) }.kind)
    }

    @Test
    fun `images wait in the terminal for the next message, once each`() {
        eventuallyTrue("capabilities") { "stage_attachments" in repo.capabilities.value }
        val sessionId = started.terminalId
        open(sessionId)
        assertTrue(chat.canStageAttachments)
        assertEquals(null, chat.terminalAttachments)
        val image = ImageAttachmentPayload("AAAA", "image/png", "a.png")
        assertTrue(runBlocking { repo.stageAttachments(sessionId, listOf(image)) })
        assertEquals(TerminalAttachments(1, "95 KB, image/png"), chat.terminalAttachments)
        val twice = runBlocking { List(2) { repo.api.stageAttachments(sessionId, listOf(image), "same-id") } }
        assertEquals("a repeated request adds nothing", listOf(2, 2), twice.map { it.terminalAttachments?.count })
        eventuallyTrue("the other one, without asking for it") { chat.terminalAttachments?.count == 2 }
        repo.sendPrompt("look at these")
        eventuallyTrue("they went along") { chat.terminalAttachments == null }
    }

    @Test
    fun `a conversation is rewound in the terminal, and the phone hears of the session that follows`() {
        eventuallyTrue("capabilities") { "rewind" in repo.capabilities.value }
        val sessionId = started.rewindId
        open(sessionId)
        assertTrue(chat.actions.canRewind)
        fun messageOf(text: String) = chat.messages.first { it.text == text }.id
        val file = File(started.home, "çıktı.txt").path
        val preview = runBlocking { repo.loadRewindPreview(sessionId, messageOf("devam et")) }
        assertEquals(RewindPreview(removedMessages = 3, files = listOf(file), startsNewSession = false, canRestoreFiles = true), preview)

        val last = messageOf("son\nmesaj")
        val result = runBlocking { repo.rewindSession(sessionId, last, RewindScope.CHAT_AND_FILES) }
        assertEquals(RewindResponse("son\nmesaj", startsNewSession = false, isBoxClear = true), result)
        eventuallyTrue("the shorter chat") { chat.messages.none { it.id == last } && chat.messages.size == 4 }
        val again = runCatching { runBlocking { repo.rewindSession(sessionId, last, RewindScope.CHAT) } }.exceptionOrNull()
        assertEquals("rewind_target_gone", (again as ApiException).code)
        assertEquals("devam et", runBlocking { repo.rewindSession(sessionId, messageOf("devam et"), RewindScope.CHAT) }.text)

        val first = runBlocking { repo.rewindSession(sessionId, messageOf("başla"), RewindScope.CHAT) }
        assertTrue(first.startsNewSession)
        Thread.sleep(2_500) // Until the daemon has seen what the terminal has open
        repo.sendPrompt("yeniden")
        assertEquals(started.nextId, eventually("the move of the terminal") { chat.terminalMovedTo })
        assertEquals("which nobody else has asked for", listOf(true, false), List(2) { repo.takeOwnMove(sessionId) })
        eventuallyTrue("no turn here") { !chat.isRunning }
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
