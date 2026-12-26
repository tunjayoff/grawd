package com.tunjayoff.grawd.ui

import android.app.Application
import android.content.ComponentName
import android.speech.RecognizerIntent
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tunjayoff.grawd.data.ApiException
import com.tunjayoff.grawd.data.AppLanguage
import com.tunjayoff.grawd.data.BackgroundTaskInfo
import com.tunjayoff.grawd.data.ChatMatch
import com.tunjayoff.grawd.data.ChatMatchesResponse
import com.tunjayoff.grawd.data.GrawdRepository
import com.tunjayoff.grawd.data.ImageAttachmentPayload
import com.tunjayoff.grawd.data.PairingConfig
import com.tunjayoff.grawd.data.PendingQuestion
import com.tunjayoff.grawd.data.PermissionOption
import com.tunjayoff.grawd.data.PermissionRequest
import com.tunjayoff.grawd.data.RenameResponse
import com.tunjayoff.grawd.data.QuestionAnswerInput
import com.tunjayoff.grawd.data.QuestionItem
import com.tunjayoff.grawd.data.RewindPreview
import com.tunjayoff.grawd.data.RewindScope
import com.tunjayoff.grawd.data.SlashCommandInfo
import com.tunjayoff.grawd.data.StopTarget
import com.tunjayoff.grawd.data.SubagentSummary
import com.tunjayoff.grawd.data.TerminalKeyReceipt
import com.tunjayoff.grawd.data.TerminalPanel
import com.tunjayoff.grawd.data.TerminalScreen
import com.tunjayoff.grawd.data.ThemeMode
import com.tunjayoff.grawd.data.ToolCallItem
import com.tunjayoff.grawd.data.WorkspaceFile
import com.tunjayoff.grawd.ui.components.ActivityInspectorSheet
import com.tunjayoff.grawd.ui.components.AgentRow
import com.tunjayoff.grawd.ui.components.BYPASS_MODE
import com.tunjayoff.grawd.ui.components.ChatComposer
import com.tunjayoff.grawd.ui.components.ChatDraft
import com.tunjayoff.grawd.ui.components.MarkdownView
import com.tunjayoff.grawd.ui.components.PairingConfirmDialog
import com.tunjayoff.grawd.ui.components.PermissionDockPanel
import com.tunjayoff.grawd.ui.components.QuestionDockPanel
import com.tunjayoff.grawd.ui.components.SessionOverviewSheet
import com.tunjayoff.grawd.ui.components.ChatSearch
import com.tunjayoff.grawd.ui.components.ChatSearchBar
import com.tunjayoff.grawd.ui.components.MAX_TITLE_CHARS
import com.tunjayoff.grawd.ui.components.RenameDialog
import com.tunjayoff.grawd.ui.components.RewindSheet
import com.tunjayoff.grawd.ui.components.SheetCommand
import com.tunjayoff.grawd.ui.components.StopDialog
import com.tunjayoff.grawd.ui.components.StopRequest
import com.tunjayoff.grawd.ui.components.StreamingMarkdownView
import com.tunjayoff.grawd.ui.components.TerminalPanelBanner
import com.tunjayoff.grawd.ui.components.TerminalScreenSheet
import com.tunjayoff.grawd.ui.components.agentRows
import com.tunjayoff.grawd.ui.components.busyBranches
import com.tunjayoff.grawd.ui.components.modeIcon
import com.tunjayoff.grawd.ui.components.permissionDetails
import com.tunjayoff.grawd.ui.components.speechIntent
import com.tunjayoff.grawd.ui.theme.EnglishStrings
import com.tunjayoff.grawd.ui.theme.GrawdTheme
import com.tunjayoff.grawd.ui.theme.TurkishStrings
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class CardsTest {
    private val compose = createComposeRule()

    /** The compose rule needs an empty activity that the app itself does not ship. */
    private val hostActivity = object : ExternalResource() {
        override fun before() {
            val app = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
        }
    }

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(hostActivity).around(compose)

    @Test
    fun `file paths in a message are links on every platform`() {
        val paths = listOf("/home/me/a.md", "~/notes/b.md", "C:\\Users\\me\\a.md")
        show { Column { paths.forEach { MarkdownView("see $it now") } } }
        for (path in paths) {
            val text = compose.onNodeWithText("see $path now").fetchSemanticsNode().config
                .getOrNull(SemanticsProperties.Text)!!.single()
            val link = text.getLinkAnnotations(0, text.length).single()
            assertEquals(path, text.substring(link.start, link.end))
        }
    }

    @Test
    fun `relative code paths are plain code while explicit links stay clickable`() {
        val md = "yeni `widgets/accordion.rs`, `shell/sidebar.rs`, `sidebar.rs` ve [gerçek](file:///home/me/sidebar.rs)"
        show { MarkdownView(md) }
        val text = compose.onNodeWithText("widgets/accordion.rs", substring = true).fetchSemanticsNode().config
            .getOrNull(SemanticsProperties.Text)!!.single()
        val links = text.getLinkAnnotations(0, text.length)
        assertEquals(1, links.size)
        assertEquals("gerçek", text.substring(links.single().start, links.single().end))
    }

    @Test
    fun `a tap on a link reaches the current listener`() {
        val opened = mutableListOf<String>()
        var prefix by mutableStateOf("old ")
        show { MarkdownView("[docs](https://example.com)", onLinkClick = { opened += prefix + it }) }
        prefix = "new "
        compose.waitForIdle()
        compose.onNodeWithText("docs").performClick()
        assertEquals(listOf("new https://example.com"), opened)
    }

    @Test
    fun `a long table starts with its first rows`() {
        val rows = (1..45).joinToString("\n") { "| row $it | x |" }
        show { Column(Modifier.verticalScroll(rememberScrollState())) { MarkdownView("| a | b |\n|---|---|\n$rows") } }
        compose.onNodeWithText("row 30").assertExists()
        compose.onNodeWithText("row 31").assertDoesNotExist()
        compose.onNodeWithText(EnglishStrings.showAllRows(45)).performScrollTo().performClick()
        compose.onNodeWithText("row 45").assertExists()
        compose.onNodeWithText(EnglishStrings.showAllRows(45)).assertDoesNotExist()
    }

    @Test
    fun `a streamed reply shows its latest text`() {
        val text = MutableStateFlow("first")
        show { StreamingMarkdownView(text) }
        compose.onNodeWithText("first").assertIsDisplayed()
        text.value = "first **second**"
        compose.waitUntil(30_000) { compose.onAllNodesWithText("first second").fetchSemanticsNodes().size == 1 }
    }

    private fun show(content: @Composable () -> Unit) = compose.setContent {
        GrawdTheme(themeMode = ThemeMode.DARK, language = AppLanguage.ENGLISH, content = content)
    }

    @Test
    fun `permission details list the command first and every parameter`() {
        val details = permissionDetails(
            mapOf(
                "Cwd" to JsonPrimitive("/etc"),
                "Env" to JsonArray(listOf(JsonPrimitive("A=1"))),
                "CommandLine" to JsonPrimitive("rm -rf x"),
                "Elevated" to JsonPrimitive(true),
                "Timeout" to JsonPrimitive(5),
            ),
        )
        assertEquals("rm -rf x\nCwd: /etc\nEnv: [\"A=1\"]\nElevated: true\nTimeout: 5", details)
    }

    @Test
    fun `permission buttons are locked while an answer is on its way`() {
        val request = PermissionRequest(
            requestId = "1",
            title = "Run",
            options = listOf(PermissionOption("yes", "Allow once"), PermissionOption("no", "Deny it", "reject_once")),
        )
        var responding by mutableStateOf(false)
        val chosen = mutableListOf<String>()
        show { PermissionDockPanel(request, onSelect = { chosen += it }, onCancel = {}, waitingCount = 2, isResponding = responding) }
        compose.onNodeWithText(EnglishStrings.approvalsWaiting(2)).assertIsDisplayed()
        compose.onNodeWithText(EnglishStrings.deny).performClick()
        assertEquals(listOf("no"), chosen)
        responding = true
        compose.waitForIdle()
        compose.onNodeWithText(EnglishStrings.allow).assertIsNotEnabled().performClick()
        assertEquals(listOf("no"), chosen)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `permission buttons stay whole in a low window`() {
        val request = PermissionRequest(
            requestId = "1",
            title = "Run",
            rawInput = mapOf("CommandLine" to JsonPrimitive((1..40).joinToString("\n") { "step $it" })),
            options = listOf(PermissionOption("yes", "Allow once"), PermissionOption("no", "Deny it", "reject_once")),
        )
        show { Box(Modifier.height(240.dp)) { PermissionDockPanel(request, onSelect = {}, onCancel = {}) } }
        for (name in listOf(EnglishStrings.allow, EnglishStrings.deny)) {
            compose.onNodeWithText(name).assertIsDisplayed().assertHeightIsAtLeast(40.dp)
        }
        compose.onNodeWithText("Run").assertIsDisplayed()
    }

    @Test
    fun `lasting answers are kept apart from the answer to this request`() {
        val request = PermissionRequest(
            requestId = "1",
            title = "Run this command?",
            options = listOf(
                PermissionOption("1", "Yes, run command", "allow_once"),
                PermissionOption("2", "Yes, and always allow in this conversation for commands that start with 'touch'", "allow_always"),
                PermissionOption("3", "Yes, and always allow for commands that start with 'touch' (Persist to settings.json)", "allow_always"),
                PermissionOption("4", "Yes, and always allow non-workspace access", "allow_always"),
                PermissionOption("5", "No, cancel", "reject_once"),
            ),
        )
        val chosen = mutableListOf<String>()
        show { PermissionDockPanel(request, onSelect = { chosen += it }, onCancel = {}) }
        compose.onNodeWithText("Always allow: touch").assertDoesNotExist()
        compose.onNodeWithText(EnglishStrings.rememberAnswer).performClick()
        for (label in listOf("Allow", "Always allow in this session: touch", "Always allow: touch", "Yes, and always allow non-workspace access", "Deny")) {
            compose.onNodeWithText(label).performClick()
        }
        assertEquals(listOf("1", "2", "3", "4", "5"), chosen)
        assertEquals("Bu oturumda hep izin ver: touch", TurkishStrings.lastingAnswer(request.options[1].name))
        assertEquals("Her zaman reddet: a/b", TurkishStrings.lastingAnswer("No, and always deny tool 'a/b' (Persist to settings.json)"))
    }

    @Test
    fun `a request that could not be verified says where to allow it`() {
        val request = PermissionRequest(requestId = "1", title = "Run", options = listOf(PermissionOption("2", "No, cancel", "reject_once")), isVerified = false)
        show { PermissionDockPanel(request, onSelect = {}, onCancel = {}) }
        compose.onNodeWithText(EnglishStrings.allowOnPcOnly).assertIsDisplayed()
        compose.onNodeWithText(EnglishStrings.allow).assertDoesNotExist()
        compose.onNodeWithText(EnglishStrings.deny).assertIsDisplayed()
    }

    @Composable
    private fun Composer(draft: ChatDraft, model: String, effort: String, commands: List<SlashCommandInfo> = emptyList()) =
        ChatComposer(draft, commands, isRunning = false, "auto", model, effort, {}, {}, {}, {}, {}, { _, _, _ -> })

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // Real text sizes
    fun `a long model name leaves the send button its room`() {
        var model by mutableStateOf("Sonnet 5.5" to "Medium")
        show { Box(Modifier.width(320.dp)) { Composer(ChatDraft(), model.first, model.second) } }
        val names = listOf(model, "Neon" to "High", "gemini-4-hydrogen-tiered-high" to "")
        for (name in names) {
            model = name
            compose.waitForIdle()
            compose.onNodeWithContentDescription(EnglishStrings.send).assertWidthIsEqualTo(38.dp)
            compose.onNodeWithContentDescription(EnglishStrings.voiceInput).assertWidthIsEqualTo(38.dp)
        }
    }

    @Test
    fun `a command that is reported twice is suggested once`() {
        val draft = ChatDraft().apply { append("/") }
        show { Composer(draft, "Neon", "High", List(2) { SlashCommandInfo("deploy", "Ship it") }) }
        compose.onNodeWithText("/deploy").assertIsDisplayed()
    }

    @Test
    fun `a suggested command that has a sheet opens it, any other one is typed`() {
        val draft = ChatDraft().apply { append("/") }
        val opened = mutableListOf<SheetCommand>()
        val commands = listOf(SlashCommandInfo("usage", "Quota"), SlashCommandInfo("compact", "Free context"))
        show { ChatComposer(draft, commands, false, "auto", "Neon", "High", {}, {}, {}, {}, {}, { _, _, _ -> }, onOpenSheet = { opened += it }) }
        compose.onNodeWithText("/usage").performClick()
        assertEquals(listOf(SheetCommand.USAGE), opened)
        assertEquals("", draft.text.text.toString())
        draft.append("/")
        compose.waitForIdle()
        compose.onNodeWithText("/compact").performClick()
        assertEquals("/compact ", draft.text.text.toString())
        assertEquals(1, opened.size)
    }

    @Test
    fun `a new name in the message box is not sent, unless the workstation cannot rename`() {
        val draft = ChatDraft()
        val names = mutableListOf<String>()
        val sent = mutableListOf<String>()
        var onRename by mutableStateOf<((String) -> Unit)?>({ names += it })
        show { ChatComposer(draft, emptyList(), false, "auto", "Neon", "High", {}, {}, {}, {}, {}, { text, _, _ -> sent += text }, onRename = onRename) }
        fun send(text: String) {
            draft.append(text)
            compose.waitForIdle()
            compose.onNodeWithContentDescription(EnglishStrings.send).performClick()
            assertEquals("", draft.text.text.toString())
        }
        send("/rename Yeni ad")
        send("/rename a\nand do b")
        onRename = null
        send("/rename again")
        assertEquals(listOf("Yeni ad"), names)
        assertEquals(listOf("/rename a\nand do b", "/rename again"), sent)
    }

    @Test
    fun `the rename dialog stays open until the name is accepted`() {
        val asked = mutableListOf<String>()
        var closed = 0
        var answer: () -> RenameResponse = { throw ApiException(409, "The terminal is in use right now.", "terminal_busy") }
        show { RenameDialog("Old name", rename = { asked += it; answer() }, onDismiss = { closed++ }) }
        val field = compose.onNodeWithContentDescription(EnglishStrings.sessionName)
        val save = compose.onNodeWithText(EnglishStrings.rename)
        field.performTextReplacement("   ")
        save.assertIsNotEnabled()
        field.performTextReplacement("x".repeat(500))
        field.assertTextEquals("x".repeat(MAX_TITLE_CHARS))
        field.performTextReplacement(" New name ")
        save.performClick()
        waitForText("The terminal is in use right now.")
        field.assertTextEquals(" New name ")
        assertEquals(0, closed)

        answer = { RenameResponse("New name", "grawd") }
        save.performClick()
        compose.waitUntil(30_000) { compose.waitForIdle(); closed == 1 }
        assertEquals(listOf("New name", "New name"), asked)
        assertEquals(EnglishStrings.renamedOnlyInGrawd, ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun `the search bar counts the matches and goes from one to the next`() {
        val search = ChatSearch().apply { open() }
        var answer: suspend (String) -> ChatMatchesResponse = { ChatMatchesResponse(List(3) { ChatMatch("m$it") }, truncated = true) }
        show {
            LaunchedEffect(search.query) { search.run { answer(it) } }
            if (search.isOpen) ChatSearchBar(search, onClose = search::close)
        }
        val field = compose.onNodeWithContentDescription(EnglishStrings.searchInChat)
        val older = compose.onNodeWithContentDescription(EnglishStrings.olderMatch)
        val newer = compose.onNodeWithContentDescription(EnglishStrings.newerMatch)
        older.assertIsNotEnabled()
        field.performTextInput("x")
        waitForText("3/3+")
        assertEquals("the latest one first", "m2", search.current?.messageId)
        newer.assertIsNotEnabled()
        older.performClick()
        older.performClick()
        compose.onNodeWithText("1/3+").assertIsDisplayed()
        older.assertIsNotEnabled()
        newer.performClick()
        assertEquals("m1", search.current?.messageId)

        answer = { ChatMatchesResponse() }
        field.performTextInput("y")
        waitForText(EnglishStrings.noMatches)
        answer = { throw ApiException(503, "The Antigravity database is busy, try again.", "database_busy") }
        field.performTextInput("z")
        waitForText("The Antigravity database is busy, try again.")
        answer = { throw ApiException(404, "Not found") }
        field.performTextInput("w")
        waitForText(EnglishStrings.searchUnsupported)
        compose.onNodeWithContentDescription(EnglishStrings.closeSearch).performClick()
        compose.waitForIdle()
        field.assertDoesNotExist()
        assertNull(search.error)
    }

    private fun showComposer(draft: ChatDraft, searchFiles: suspend (String) -> List<WorkspaceFile>?) = show {
        ChatComposer(draft, emptyList(), false, "auto", "Neon", "High", {}, {}, {}, {}, {}, { _, _, _ -> }, searchFiles = searchFiles)
    }

    private fun waitForText(text: String) =
        compose.waitUntil(30_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun `an @ suggests files, and a folder leads to what is in it`() {
        val draft = ChatDraft()
        val asked = mutableListOf<String>()
        showComposer(draft) { query ->
            asked += query
            if (query == "my docs/") listOf(WorkspaceFile("my docs/plan.md")) else listOf(WorkspaceFile("my docs/", "directory"), WorkspaceFile("lib/my.kt"))
        }
        draft.append("see @my")
        waitForText("my docs/")
        compose.onNodeWithText("lib").assertIsDisplayed()
        compose.onNodeWithContentDescription(EnglishStrings.folder).assertExists()
        compose.onNodeWithText("my docs/").performClick()
        assertEquals("see @my docs/", draft.text.text.toString())
        waitForText("plan.md")
        compose.onNodeWithText("plan.md").performClick()
        assertEquals("see @my docs/plan.md ", draft.text.text.toString())
        compose.waitForIdle()
        compose.onNodeWithText("plan.md").assertDoesNotExist()
        assertEquals(listOf("my", "my docs/"), asked)
    }

    @Test
    fun `only the name that is typed last is searched for`() {
        val draft = ChatDraft()
        val asked = mutableListOf<String>()
        val finished = mutableListOf<String>()
        val answers = mapOf("a" to CompletableDeferred(), "abc" to CompletableDeferred<List<WorkspaceFile>?>())
        compose.mainClock.autoAdvance = false
        showComposer(draft) { query -> asked += query; answers.getValue(query).await().also { finished += query } }
        fun type(text: String, forMs: Long) {
            draft.text.setTextAndPlaceCursorAtEnd(text)
            Snapshot.sendApplyNotifications()
            compose.mainClock.advanceTimeBy(forMs)
        }
        type("@a", 300)
        assertEquals(listOf("a"), asked)
        type("@ab", 60)
        type("@abc", 300)
        assertEquals("the one in between was never sent", listOf("a", "abc"), asked)
        answers.getValue("a").complete(listOf(WorkspaceFile("outdated.txt")))
        answers.getValue("abc").complete(emptyList())
        compose.mainClock.advanceTimeBy(300)
        assertEquals(listOf("abc"), finished)
        compose.onNodeWithText("outdated.txt").assertDoesNotExist()
        compose.onNodeWithText(EnglishStrings.noFilesFound).assertIsDisplayed()
        type("@abc ", 300)
        compose.onNodeWithText(EnglishStrings.noFilesFound).assertDoesNotExist()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `the number of a list item stays on one line`() {
        show { MarkdownView("10. ten") }
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("10.").performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(1, layouts.single().lineCount)
    }

    @Test
    fun `a question cannot be submitted without an answer`() {
        val submitted = mutableListOf<List<QuestionAnswerInput>>()
        val pending = PendingQuestion(requestId = "q", questions = listOf(QuestionItem("k", "Which?", listOf("one", "two"))))
        show { QuestionDockPanel(pending, onSubmit = { submitted += it }, onSkipAll = {}) }
        compose.onNodeWithText(EnglishStrings.submit).performClick()
        assertTrue(submitted.isEmpty())
        compose.onNodeWithText("two").performClick()
        compose.onNodeWithText(EnglishStrings.submit).performClick()
        assertEquals(listOf(1), submitted.single().single().selectedIndices)
    }

    @Test
    fun `the pairing dialog names the workstation it would replace`() {
        val current = PairingConfig("my desk", "t", "A".repeat(43), listOf("https://10.0.0.1:7337"))
        val proposal = PairingConfig("intruder", "t", "B".repeat(43), listOf("https://6.6.6.6:7337"))
        var confirmed = 0
        var rejected = 0
        show { PairingConfirmDialog(proposal, current, onConfirm = { confirmed++ }, onReject = { rejected++ }) }
        compose.onNodeWithText(EnglishStrings.replacesPairing("my desk")).assertIsDisplayed()
        compose.onNodeWithText("B".repeat(43)).assertExists()
        compose.onNodeWithText("6.6.6.6:7337").assertExists()
        compose.onNodeWithText(EnglishStrings.cancel).performClick()
        assertEquals(0 to 1, confirmed to rejected)
        compose.onNodeWithText(EnglishStrings.pairBtn).performClick()
        assertEquals(1, confirmed)
    }

    @Test
    fun `every new text exists in both languages`() {
        assertTrue(EnglishStrings.confirmPairingBody != TurkishStrings.confirmPairingBody)
        assertTrue(EnglishStrings.signedOutReason != TurkishStrings.signedOutReason)
        assertEquals("Yeniden kullan" to "Dosya bulunamadı", TurkishStrings.reuseMessage to TurkishStrings.noFilesFound)
        assertEquals("Komutlar için /, dosyalar için @", TurkishStrings.composerHint)
        val pairs = listOf(EnglishStrings, TurkishStrings).map {
            listOf(it.rename, it.renameSession, it.sessionName, it.renamedOnlyInGrawd, it.renameCommandHint, it.sessionActions, it.forkFromHere, it.forking,
                it.forkSharesFolder, it.searchInChat, it.olderMatch, it.newerMatch, it.closeSearch, it.noMatches, it.searchUnsupported,
                it.terminalProgramOpen, it.showTerminal, it.closePanel, it.terminalIsEmpty, it.stopAll, it.stopAllTitle, it.stopAllBody,
                it.alwaysProceedNotice, it.olderSessionsNotListed)
        }
        assertTrue(pairs[0].zip(pairs[1]).none { (en, tr) -> en == tr })
        assertEquals("Bu ad yalnızca Grawd’da görünür", TurkishStrings.renamedOnlyInGrawd)
        assertTrue(EnglishStrings.fallbackCommands.zip(TurkishStrings.fallbackCommands).none { (en, tr) -> en.description == tr.description })
    }

    @Test
    fun `what is written while something else has the keyboard waits in the message box`() {
        val draft = ChatDraft()
        val sent = mutableListOf<String>()
        val opened = mutableListOf<SheetCommand>()
        var isBlocked by mutableStateOf(true)
        show {
            ChatComposer(
                draft, emptyList(), false, "auto", "Neon", "High", {}, {}, {}, {}, {}, { text, _, _ -> sent += text },
                onOpenSheet = { opened += it }, isSendingBlocked = isBlocked,
            )
        }
        val send = compose.onNodeWithContentDescription(EnglishStrings.send)
        draft.text.setTextAndPlaceCursorAtEnd("half a thought")
        send.performClick()
        assertEquals("half a thought", draft.text.text.toString())
        draft.text.setTextAndPlaceCursorAtEnd("/tasks")
        send.performClick()
        assertEquals("a sheet of the phone is no matter of the terminal", listOf(SheetCommand.TASKS), opened)
        draft.text.setTextAndPlaceCursorAtEnd("go on")
        isBlocked = false
        compose.waitForIdle()
        send.performClick()
        assertEquals(listOf("go on"), sent)
    }

    @Test
    fun `the banner names what is open, and only closes what can be closed`() {
        var panel by mutableStateOf(TerminalPanel("panel", "Tasks", listOf("escape")))
        var isClosing by mutableStateOf(false)
        val pressed = mutableListOf<String>()
        show { TerminalPanelBanner(panel, isClosing, onClose = { pressed += "close" }, onShow = { pressed += "show" }) }
        compose.onNodeWithText("A panel is open on PC: Tasks").assertIsDisplayed()
        compose.onNodeWithText(EnglishStrings.close).performClick()
        compose.onNodeWithText(EnglishStrings.showTerminal).performClick()
        assertEquals(listOf("close", "show"), pressed)
        isClosing = true
        compose.waitForIdle()
        compose.onNodeWithText(EnglishStrings.close).assertIsNotEnabled()
        isClosing = false
        for (other in listOf(TerminalPanel("unknown"), TerminalPanel("panel", "Agents"))) {
            panel = other
            compose.waitForIdle()
            compose.onNodeWithText(EnglishStrings.close).assertDoesNotExist()
            compose.onNodeWithText(EnglishStrings.showTerminal).assertIsDisplayed()
        }
        panel = TerminalPanel("unknown")
        compose.waitForIdle()
        compose.onNodeWithText("Another program is open in the terminal. Close it on the PC.").assertIsDisplayed()
    }

    @Test
    fun `the terminal is shown as it is, and looked at again before anything else is pressed`() {
        val panel = TerminalScreen("panel", "Tasks", listOf("", "Tasks", "> npm run dev   running", ""), 80, "id-1", listOf("escape"))
        val screens = ArrayDeque(listOf(panel, panel.copy(title = "Agents", screenId = "id-2"), TerminalScreen("unknown", lines = listOf("~"), screenId = "id-3")))
        val pressed = mutableListOf<String>()
        var closed = 0
        show {
            TerminalScreenSheet(
                load = { screens.removeFirst() },
                close = { screen ->
                    pressed += screen.screenId
                    if (pressed.size == 1) throw ApiException(409, "The terminal shows something else by now.", "terminal_screen_changed")
                    TerminalKeyReceipt("panel")
                },
                onDismiss = { closed++ },
            )
        }
        val close = compose.onNodeWithText(EnglishStrings.closePanel)
        compose.onNodeWithText("Tasks\n> npm run dev   running").assertIsDisplayed()
        close.performClick()
        compose.waitUntil(30_000) { compose.onAllNodesWithText("Agents").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("The terminal shows something else by now.").assertIsDisplayed()
        close.performClick()
        compose.waitUntil(30_000) { compose.onAllNodesWithText("~").fetchSemanticsNodes().isNotEmpty() }
        assertEquals("each time only what has just been seen", listOf("id-1", "id-2"), pressed)
        close.assertDoesNotExist()
        compose.onNodeWithText(EnglishStrings.terminalScreen).assertIsDisplayed()
        assertEquals(0, closed)
    }

    @Test
    fun `stopping waits for the workstation, and says why it did not work`() {
        val asked = mutableListOf<StopTarget>()
        var answer = CompletableDeferred<Unit>()
        var closed = 0
        val target = StopTarget.Task("s/task-1")
        show { StopDialog(StopRequest(target, "npm run dev"), stop = { asked += it; answer.await() }, onDismiss = { closed++ }) }
        compose.onNodeWithText("Stop \"npm run dev\"?").assertIsDisplayed()
        val stop = compose.onNodeWithText(EnglishStrings.stop)
        stop.performClick()
        compose.waitForIdle()
        stop.assertIsNotEnabled().performClick()
        assertEquals(listOf<StopTarget>(target) to 0, asked to closed)
        answer.completeExceptionally(ApiException(409, "This has already ended.", "task_not_running"))
        compose.waitUntil(30_000) { compose.onAllNodesWithText("This has already ended.").fetchSemanticsNodes().isNotEmpty() }
        answer = CompletableDeferred(Unit)
        stop.performClick()
        compose.waitUntil(30_000) { closed == 1 }
        assertEquals(2, asked.size)
    }

    private val chatOnly get() = compose.onNode(isSelectable() and hasText(EnglishStrings.rewindChatOnly))
    private val chatAndFiles get() = compose.onNode(isSelectable() and hasText(EnglishStrings.rewindChatAndFiles))

    @Test
    fun `a rewind leaves files alone unless that is chosen, and names what would be lost`() {
        val asked = mutableListOf<RewindScope>()
        var answer = CompletableDeferred<Unit>()
        var closed = 0
        val files = (1..8).map { "/home/me/app/src/file$it.kt" } + "/home/me/elsewhere.txt"
        show {
            RewindSheet(
                text = "line one\nline two\nline three",
                cwd = "/home/me/app",
                load = { RewindPreview(removedMessages = 4, files = files) },
                rewind = { asked += it; answer.await() },
                onDismiss = { closed++ },
            )
        }
        compose.onNodeWithText(EnglishStrings.rewindRemoves(4)).assertIsDisplayed()
        compose.onNodeWithText(EnglishStrings.rewindStartsNewSession).assertDoesNotExist()
        chatOnly.assertIsSelected()
        chatAndFiles.assertIsNotSelected()
        for (text in listOf("src/file1.kt", "src/file6.kt", "and 3 more", EnglishStrings.rewindFilesCaveat, EnglishStrings.rewindLosesOwnEdits)) {
            compose.onNodeWithText(text, substring = true).assertExists()
        }
        compose.onNodeWithText("src/file7.kt", substring = true).assertDoesNotExist()

        compose.onNodeWithText(EnglishStrings.rewindConfirm).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(listOf(RewindScope.CHAT), asked)
        compose.onNodeWithText(EnglishStrings.rewinding).assertIsNotEnabled().performClick()
        compose.onNodeWithText(EnglishStrings.cancel).assertIsNotEnabled()
        chatAndFiles.assertIsNotEnabled()
        answer.completeExceptionally(ApiException(409, "The terminal is in use right now.", "terminal_busy"))
        compose.waitUntil(30_000) { compose.onAllNodesWithText("The terminal is in use right now.").fetchSemanticsNodes().isNotEmpty() }
        assertEquals("nothing is asked twice", 1, asked.size)

        answer = CompletableDeferred(Unit)
        chatAndFiles.performScrollTo().performClick().assertIsSelected()
        chatOnly.assertIsNotSelected()
        compose.onNodeWithText(EnglishStrings.rewindConfirm).performScrollTo().performClick()
        compose.waitUntil(30_000) { asked.size == 2 }
        assertEquals(RewindScope.CHAT_AND_FILES, asked.last())
        assertEquals("whoever rewinds closes it", 0, closed)
    }

    @Test
    fun `a rewind says when it begins another session, and when files cannot be restored`() {
        val answers = ArrayDeque(listOf({ throw ApiException(409, "This message is no longer part of the session.", "rewind_target_gone") }, {
            RewindPreview(removedMessages = 1, files = listOf("/w/a.txt"), startsNewSession = true, canRestoreFiles = false)
        }))
        show { RewindSheet(text = "first", cwd = "/w", load = { answers.removeFirst()() }, rewind = {}, onDismiss = {}) }
        compose.onNodeWithText("This message is no longer part of the session.").assertIsDisplayed()
        compose.onNodeWithText(EnglishStrings.rewindConfirm).assertDoesNotExist()
        compose.onNodeWithText(EnglishStrings.tapToRetry).performClick()
        compose.waitUntil(30_000) { compose.onAllNodesWithText(EnglishStrings.rewindStartsNewSession).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("This message is no longer part of the session.").assertDoesNotExist()
        compose.onNodeWithText(EnglishStrings.rewindFilesInherited, substring = true).assertExists()
        compose.onNodeWithText("a.txt", substring = true).assertDoesNotExist()
        chatAndFiles.assertIsNotEnabled().performClick()
        chatOnly.assertIsSelected()
    }

    @Test
    fun `counts and groups read naturally`() {
        assertEquals(listOf("1 approval waiting", "2 approvals waiting"), listOf(1, 2).map(EnglishStrings::approvalsWaiting))
        assertEquals(listOf("1 image attached", "2 images attached"), listOf(1, 2).map(EnglishStrings::imagesAttachedCount))
        assertEquals(listOf("1 step", "2 steps"), listOf(1, 2).map(EnglishStrings::stepsCount))
        val t = TurkishStrings
        assertEquals(
            listOf("Tarihe göre", "Duruma göre", "Klasöre göre"),
            listOf(t.groupDate, t.groupStatus, t.groupFolder).map(t::groupedByBadge),
        )
        assertEquals("By date", EnglishStrings.groupedByBadge(EnglishStrings.groupDate))
    }

    /** Most of them belong to buttons that only a screen reader names, so nobody would notice. */
    @Test
    fun `no icon has a description in a fixed language`() {
        val fixed = Regex("contentDescription = (?:if \\(.*\\) )?\"(?!Grawd\")")
        val found = File("src/main/java/com/tunjayoff/grawd/ui").walk().filter { it.extension == "kt" }
            .flatMap { file -> file.readLines().filter(fixed::containsMatchIn).map { "${file.name}: ${it.trim()}" } }
        assertEquals(emptyList<String>(), found.toList())
    }

    @Test
    fun `only skipping all permissions looks like a warning`() {
        val modes = GrawdRepository.DEFAULT_MODES.map { it.id } + "something new"
        assertEquals(listOf(BYPASS_MODE), modes.filter { modeIcon(it) == Icons.Rounded.WarningAmber })
        // The buttons take the icon from there as well
        val own = Regex("Icons\\.Rounded\\.(?:WarningAmber|Shield)")
        val found = listOf("components/ChatComposer.kt", "screens/SessionsScreen.kt").filter { own.containsMatchIn(File("src/main/java/com/tunjayoff/grawd/ui/$it").readText()) }
        assertEquals(emptyList<String>(), found)
    }

    @Test
    fun `Back leads from the details of an activity to its overview, and from there out`() {
        var dismissed by mutableIntStateOf(0)
        val call = ToolCallItem(id = "1", name = "run_command", title = "npm test", kind = "execute")
        val thoughts = mutableStateOf(listOf("a first thought"))
        val calls = mutableStateOf(listOf(call))
        compose.setContent {
            GrawdTheme(themeMode = ThemeMode.DARK, language = AppLanguage.ENGLISH) {
                if (dismissed == 0) ActivityInspectorSheet(calls.value, thoughts.value, onOpenFile = {}, onDismiss = { dismissed++ })
            }
        }
        fun pressBack() {
            compose.runOnIdle { (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed() }
            compose.waitForIdle()
        }
        val overview = compose.onNodeWithContentDescription(EnglishStrings.close)
        for (row in listOf("npm test", "a first thought")) {
            compose.onNodeWithText(row).performClick()
            overview.assertDoesNotExist()
            pressBack()
            overview.assertExists()
            assertEquals(row, 0, dismissed)
        }
        pressBack()
        assertEquals(1, dismissed)

        // Without a tool, the thoughts are all there is
        calls.value = emptyList()
        dismissed = 0
        thoughts.value = listOf("nothing but a thought")
        compose.onNodeWithText("nothing but a thought").assertExists()
        pressBack()
        assertEquals(1, dismissed)
    }

    @Test
    fun `Back leads from the details of a task to the list, and from there out`() {
        val repo = GrawdRepository(ApplicationProvider.getApplicationContext())
        val tasks = listOf(BackgroundTaskInfo(id = "s/task-1", shortId = "task-1", title = "Dev server", command = "npm run dev"))
        val agents = listOf(SubagentSummary(id = "a", title = "Runner", status = "active"))
        var dismissed by mutableIntStateOf(0)
        compose.setContent {
            GrawdTheme(themeMode = ThemeMode.DARK, language = AppLanguage.ENGLISH) {
                if (dismissed == 0) {
                    SessionOverviewSheet(
                        repo, cwd = "/w", backgroundTasks = tasks, plan = emptyList(), subagents = agents, artifacts = emptyList(),
                        onOpenSubagent = {}, onOpenArtifact = {}, onDismiss = { dismissed++ },
                    )
                }
            }
        }
        fun pressBack() {
            compose.runOnIdle { (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed() }
            compose.waitForIdle()
        }
        repeat(2) {
            compose.onNodeWithText("Dev server").performClick()
            compose.onNodeWithText("npm run dev").assertExists()
            pressBack()
            compose.onNodeWithText("npm run dev").assertDoesNotExist()
            compose.onNodeWithText(EnglishStrings.agents).assertExists()
            assertEquals(0, dismissed)
        }
        compose.onNodeWithText(EnglishStrings.agents).performClick()
        compose.onNodeWithText("Runner").assertExists()
        pressBack()
        assertEquals(1, dismissed)
    }

    @Test
    fun `subagents are a tree of those that are listed together`() {
        fun agent(id: String, parent: String, depth: Int, status: String = "running") = SubagentSummary(id = id, title = id, status = status, parentId = parent, depth = depth)
        val all = listOf(
            agent("lead", "s", 0, "idle"), agent("worker", "lead", 1), agent("helper", "worker", 2), agent("side", "lead", 1), agent("done", "lead", 1, "idle"),
            agent("other", "s", 0, "stopped"), agent("last", "other", 1, "stopped"),
        )
        val busy = busyBranches(all)
        assertEquals(setOf("lead", "worker", "helper", "side"), busy)
        val (active, past) = all.partition { it.id in busy }
        assertEquals(
            listOf(
                AgentRow(all[0], 0, emptyList(), ""), AgentRow(all[1], 1, listOf(true), "lead"), AgentRow(all[2], 2, listOf(true, false), "worker"),
                AgentRow(all[3], 1, listOf(false), "lead"),
            ),
            agentRows(active),
        )
        assertEquals("one whose parent is listed elsewhere is at the top", listOf(0, 0, 1), agentRows(past).map { it.level })
        val old = List(3) { SubagentSummary(id = "$it", status = "running") }
        assertEquals("an older workstation", listOf(0, 0, 0), agentRows(old).map { it.level })
    }

    @Test
    fun `images are handed over once, and those added meanwhile stay`() = runBlocking {
        val (first, second) = List(2) { ImageAttachmentPayload("AAAA", "image/png", "a.png") } // Equal, but not the same
        val draft = ChatDraft("typed").apply { images = listOf(first) }
        val answer = CompletableDeferred<Boolean>()
        val asked = mutableListOf<Int>()
        val staging = launch(start = CoroutineStart.UNDISPATCHED) { draft.stageImages { asked += it.size; answer.await() } }
        assertTrue(draft.isStaging)
        draft.images += second
        draft.stageImages { asked += it.size; true }
        answer.complete(true)
        staging.join()
        assertEquals(listOf(1), asked)
        assertTrue(!draft.isStaging && draft.images.single() === second)
        assertEquals("typed", draft.text.text.toString())
        draft.stageImages { false }
        assertTrue(!draft.isStaging && draft.images.single() === second)
    }

    @Test
    fun `texts about attachments fit their number`() {
        assertEquals(listOf("1 attachment ready on PC", "3 attachments ready on PC"), listOf(1, 3).map(EnglishStrings::attachedOnPc))
        assertEquals(listOf("PC'de 1 ek hazır", "PC'de 3 ek hazır"), listOf(1, 3).map(TurkishStrings::attachedOnPc))
        assertEquals("Send to PC" to "PC'ye ekle", EnglishStrings.sendToPc to TurkishStrings.sendToPc)
        assertEquals("Başlatan: Lead", TurkishStrings.startedBy("Lead"))
    }

    @Test
    fun `voice input listens in the language of the settings`() {
        fun languageOf(choice: AppLanguage) = speechIntent(choice).getStringExtra(RecognizerIntent.EXTRA_LANGUAGE)
        assertEquals("tr", languageOf(AppLanguage.TURKISH))
        assertEquals("en", languageOf(AppLanguage.ENGLISH))
        assertNull(languageOf(AppLanguage.SYSTEM))
    }
}

