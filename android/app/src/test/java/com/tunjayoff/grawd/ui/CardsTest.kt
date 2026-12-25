package com.tunjayoff.grawd.ui

import android.app.Application
import android.content.ComponentName
import android.speech.RecognizerIntent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsEqualTo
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
import com.tunjayoff.grawd.data.ChatMatch
import com.tunjayoff.grawd.data.ChatMatchesResponse
import com.tunjayoff.grawd.data.PairingConfig
import com.tunjayoff.grawd.data.PendingQuestion
import com.tunjayoff.grawd.data.PermissionOption
import com.tunjayoff.grawd.data.PermissionRequest
import com.tunjayoff.grawd.data.RenameResponse
import com.tunjayoff.grawd.data.QuestionAnswerInput
import com.tunjayoff.grawd.data.QuestionItem
import com.tunjayoff.grawd.data.SlashCommandInfo
import com.tunjayoff.grawd.data.ThemeMode
import com.tunjayoff.grawd.data.WorkspaceFile
import com.tunjayoff.grawd.ui.components.ChatComposer
import com.tunjayoff.grawd.ui.components.ChatDraft
import com.tunjayoff.grawd.ui.components.MarkdownView
import com.tunjayoff.grawd.ui.components.PairingConfirmDialog
import com.tunjayoff.grawd.ui.components.PermissionDockPanel
import com.tunjayoff.grawd.ui.components.QuestionDockPanel
import com.tunjayoff.grawd.ui.components.ChatSearch
import com.tunjayoff.grawd.ui.components.ChatSearchBar
import com.tunjayoff.grawd.ui.components.MAX_TITLE_CHARS
import com.tunjayoff.grawd.ui.components.RenameDialog
import com.tunjayoff.grawd.ui.components.SheetCommand
import com.tunjayoff.grawd.ui.components.StreamingMarkdownView
import com.tunjayoff.grawd.ui.components.permissionDetails
import com.tunjayoff.grawd.ui.components.speechIntent
import com.tunjayoff.grawd.ui.theme.EnglishStrings
import com.tunjayoff.grawd.ui.theme.GrawdTheme
import com.tunjayoff.grawd.ui.theme.TurkishStrings
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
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
        val paths = listOf("/home/me/a.md", "C:\\Users\\me\\a.md")
        show { Column { paths.forEach { MarkdownView("see $it now") } } }
        for (path in paths) {
            val text = compose.onNodeWithText("see $path now").fetchSemanticsNode().config
                .getOrNull(SemanticsProperties.Text)!!.single()
            val link = text.getLinkAnnotations(0, text.length).single()
            assertEquals(path, text.substring(link.start, link.end))
        }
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
                it.forkSharesFolder, it.searchInChat, it.olderMatch, it.newerMatch, it.closeSearch, it.noMatches, it.searchUnsupported)
        }
        assertTrue(pairs[0].zip(pairs[1]).none { (en, tr) -> en == tr })
        assertEquals("Bu ad yalnızca Grawd’da görünür", TurkishStrings.renamedOnlyInGrawd)
        assertTrue(EnglishStrings.fallbackCommands.zip(TurkishStrings.fallbackCommands).none { (en, tr) -> en.description == tr.description })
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
    fun `voice input listens in the language of the settings`() {
        fun languageOf(choice: AppLanguage) = speechIntent(choice).getStringExtra(RecognizerIntent.EXTRA_LANGUAGE)
        assertEquals("tr", languageOf(AppLanguage.TURKISH))
        assertEquals("en", languageOf(AppLanguage.ENGLISH))
        assertNull(languageOf(AppLanguage.SYSTEM))
    }
}

