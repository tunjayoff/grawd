package com.tunjayoff.grawd.ui

import android.app.Application
import android.content.ClipboardManager
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tunjayoff.grawd.FakeKeystore
import com.tunjayoff.grawd.data.AppLanguage
import com.tunjayoff.grawd.data.ConnectionState
import com.tunjayoff.grawd.data.FakeWorkstation
import com.tunjayoff.grawd.data.GrawdRepository
import com.tunjayoff.grawd.data.ThemeMode
import com.tunjayoff.grawd.data.eventuallyTrue
import com.tunjayoff.grawd.ui.screens.ChatScreen
import com.tunjayoff.grawd.ui.theme.EnglishStrings
import com.tunjayoff.grawd.ui.theme.GrawdTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private const val SESSION = "3f2504e0-4f89-11d3-9a0c-0305e82c3301"

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, qualifiers = "w400dp-h800dp")
class ScreensTest {
    private val compose = createComposeRule()

    private val hostActivity = object : ExternalResource() {
        override fun before() {
            val app = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
        }
    }

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(hostActivity).around(compose)

    private val workstation = FakeWorkstation()
    private lateinit var repo: GrawdRepository

    @Before
    fun setUp() {
        FakeKeystore.install()
        repo = GrawdRepository(ApplicationProvider.getApplicationContext())
        repo.isForeground = true
        repo.settings.savePairing(workstation.pairing)
        repo.connect()
        eventuallyTrue("connection") { repo.connectionState.value is ConnectionState.Connected }
    }

    @After
    fun tearDown() {
        repo.unpair()
        workstation.close()
    }

    private fun message(i: Int) = """{"id":"$i","role":"${if (i % 2 == 0) "assistant" else "user"}","text":"message $i"}"""

    private fun showChat(messages: Int) {
        workstation.reply(
            "GET /api/sessions/$SESSION",
            """{"rev":1,"meta":{"id":"$SESSION","title":"t","cwd":"/w","isActive":true},"live":{},""" +
                """"messages":[${(1..messages).joinToString(",", transform = ::message)}]}""",
        )
        repo.openSession(SESSION)
        eventuallyTrue("session") { repo.activeChat.value?.isLoading == false }
        compose.setContent {
            GrawdTheme(themeMode = ThemeMode.DARK, language = AppLanguage.ENGLISH) { ChatScreen(repo, onBack = {}) }
        }
    }

    private fun waitForText(text: String) =
        compose.waitUntil(30_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun delta(rev: Int, last: Int) = workstation.send(
        """{"type":"session_delta","sessionId":"$SESSION","baseRev":${rev - 1},"rev":$rev,"payload":{"rev":$rev,""" +
            """"upserts":[${message(last)}],"removedIds":[],"messageOrder":[${(1..last).joinToString(",") { "\"$it\"" }}]}}""",
    )

    @Test
    fun `a chat opens at its end and follows new messages until the user scrolls away`() {
        showChat(messages = 40)
        waitForText("message 40")
        compose.onNodeWithText("message 40").assertIsDisplayed()
        compose.onNodeWithText("message 1").assertDoesNotExist()

        delta(rev = 2, last = 41)
        waitForText("message 41")
        compose.waitForIdle()
        compose.onNodeWithText("message 41").assertIsDisplayed()

        compose.onNode(hasScrollToIndexAction()).performTouchInput { swipeDown() }
        compose.waitForIdle()
        compose.onNodeWithText("message 41").assertDoesNotExist()
        delta(rev = 3, last = 42)
        eventuallyTrue("delta") { repo.activeChat.value?.rev == 3L }
        compose.waitForIdle()
        compose.onNodeWithText("message 42").assertDoesNotExist()
        compose.onNodeWithContentDescription("Scroll to bottom").performClick()
        waitForText("message 42")
    }

    @Test
    fun `a streamed reply stays in view while it grows`() {
        showChat(messages = 40)
        waitForText("message 40")
        // The spinners of a running turn never come to rest
        compose.mainClock.autoAdvance = false
        for (i in 1..30) {
            workstation.send("""{"type":"stream_text","sessionId":"$SESSION","delta":"line $i\n\n"}""")
            eventuallyTrue("line $i") { repo.streamingText.value.endsWith("line $i\n\n") }
            eventuallyTrue("line $i on screen") {
                compose.mainClock.advanceTimeByFrame()
                runCatching { compose.onNodeWithText("line $i").assertIsDisplayed() }.isSuccess
            }
        }
    }

    @Test
    fun `commands that need a panel in the terminal open a sheet instead of being sent`() {
        workstation.reply("POST /api/sessions/$SESSION/prompt", """{"ok":true}""")
        workstation.reply("GET /api/sessions/$SESSION/git", """{"isRepo":true,"diff":""}""")
        showChat(messages = 2)
        waitForText("message 2")
        val input = compose.onNode(hasSetTextAction())
        val sheets = listOf(
            "/tasks" to EnglishStrings.noBackgroundTasks,
            "/agents" to EnglishStrings.noActiveSubagents,
            "/artifact" to EnglishStrings.noArtifacts,
            "/diff" to EnglishStrings.workingTreeClean,
        )
        for ((command, shown) in sheets) {
            input.performTextInput(command)
            compose.onNodeWithContentDescription("Send").performClick()
            waitForText(shown)
            input.assertTextContains(EnglishStrings.composerHint) // Empty again
            compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss)).performSemanticsAction(SemanticsActions.Dismiss)
            compose.waitUntil(30_000) { compose.onAllNodesWithText(shown).fetchSemanticsNodes().isEmpty() }
        }
        assertEquals(0, workstation.count("POST /api/sessions/$SESSION/prompt"))
    }

    @Test
    fun `a refused command goes back to the composer with the reason`() {
        workstation.reply(
            "POST /api/sessions/$SESSION/prompt",
            """{"error":"/rewind only works in the terminal on the PC. Nothing was sent.","code":"terminal_only_command","details":{"command":"rewind"}}""",
            status = 409,
        )
        showChat(messages = 2)
        waitForText("message 2")
        compose.onNode(hasSetTextAction()).performTextInput("/rewind")
        compose.onNodeWithContentDescription("Send").performClick()
        waitForText("/rewind only works in the terminal on the PC. Nothing was sent.")
        compose.onNode(hasSetTextAction()).assertTextEquals("/rewind")
        assertFalse(repo.activeChat.value!!.isRunning)
    }

    @Test
    fun `typing suggests commands, and sending empties the composer`() {
        workstation.reply("POST /api/sessions/$SESSION/prompt", """{"ok":true}""")
        showChat(messages = 2)
        waitForText("message 2")
        compose.onNodeWithContentDescription("Send").assertIsDisplayed()
        val input = compose.onNode(hasSetTextAction())
        input.performTextInput("/gri")
        compose.onNodeWithText("/grill-me").performClick()
        input.performTextInput("now")
        compose.onNodeWithText("/grill-me now").assertIsDisplayed()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription("Send").performClick()
        eventuallyTrue("prompt") { workstation.count("POST /api/sessions/$SESSION/prompt") == 1 }
        val sent = workstation.requests.last { it.method == "POST" }.body.readUtf8()
        assertTrue(sent, "/grill-me now" in sent)
        compose.mainClock.advanceTimeBy(100)
        assertEquals(0, compose.onAllNodesWithText("/grill-me now").fetchSemanticsNodes().count { it.config.contains(androidx.compose.ui.semantics.SemanticsActions.SetText) })
    }

    private fun showMessages(vararg messages: String, live: String = "") {
        workstation.reply(
            "GET /api/sessions/$SESSION",
            """{"rev":1,"meta":{"id":"$SESSION","title":"t","cwd":"/w","isActive":true},"live":{$live},"messages":[${messages.joinToString(",")}]}""",
        )
        repo.openSession(SESSION)
        eventuallyTrue("session") { repo.activeChat.value?.isLoading == false }
        compose.setContent {
            GrawdTheme(themeMode = ThemeMode.DARK, language = AppLanguage.ENGLISH) { ChatScreen(repo, onBack = {}) }
        }
    }

    private fun longPress(text: String) = compose.onNodeWithText(text).performTouchInput { longClick() }

    private val clipboardText
        get() = ApplicationProvider.getApplicationContext<Application>().getSystemService(ClipboardManager::class.java)
            .primaryClip?.getItemAt(0)?.text?.toString()

    @Test
    fun `a long press on an own message copies it`() {
        showChat(messages = 3)
        waitForText("message 3")
        longPress("message 1")
        compose.onNodeWithText(EnglishStrings.reuseTextOnly).assertDoesNotExist()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText(EnglishStrings.copy).performClick()
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(100)
        assertEquals("message 1", clipboardText)
        compose.onNodeWithText(EnglishStrings.copied).assertIsDisplayed()
        compose.mainClock.autoAdvance = true
        compose.waitUntil(30_000) { compose.onAllNodesWithText(EnglishStrings.copied).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText(EnglishStrings.reuseMessage).assertDoesNotExist()
    }

    @Test
    fun `a message is reused after what has been typed, and not sent by itself`() {
        showChat(messages = 3)
        waitForText("message 3")
        val input = compose.onNode(hasSetTextAction())
        longPress("message 1")
        compose.onNodeWithText(EnglishStrings.reuseMessage).performClick()
        compose.waitForIdle()
        input.assertTextEquals("message 1").assertIsFocused()
        longPress("message 3")
        compose.onNodeWithText(EnglishStrings.reuseMessage).performClick()
        input.assertTextEquals("message 1\nmessage 3")
        assertEquals(0, workstation.count("POST /api/sessions/$SESSION/prompt"))
    }

    @Test
    fun `a tap on an own message still leaves the message box`() {
        showChat(messages = 3)
        waitForText("message 3")
        val input = compose.onNode(hasSetTextAction())
        input.performClick().assertIsFocused()
        compose.onNodeWithText("message 1").performClick()
        input.assertIsNotFocused()
        input.performClick().assertIsFocused()
        compose.onNodeWithText("message 2").performClick()
        input.assertIsNotFocused()
    }

    @Test
    fun `the menu only offers what the message has`() {
        showMessages(
            """{"id":"1","role":"user","text":"","imageCount":2}""",
            """{"id":"2","role":"user","text":"look at this","attachments":["/w/shot.png"]}""",
        )
        waitForText("look at this")
        longPress(EnglishStrings.imagesAttachedCount(2))
        compose.onNodeWithText(EnglishStrings.copy).assertDoesNotExist()
        longPress(EnglishStrings.imageAttachment)
        compose.onNodeWithText(EnglishStrings.reuseTextOnly).assertIsDisplayed()
        compose.onNodeWithText(EnglishStrings.reuseMessage).performClick()
        compose.onNode(hasSetTextAction()).assertTextEquals("look at this")
        // A tap still opens the attachment
        compose.onNodeWithText(EnglishStrings.imageAttachment).performClick()
        waitForText("shot.png")
    }

    @Test
    fun `without a message box there is nothing to reuse a message in`() {
        val question = """"pendingQuestion":{"requestId":"q","questions":[{"key":"k","question":"Which?","options":["one"]}]}"""
        showMessages(message(1), live = question)
        waitForText("message 1")
        longPress("message 1")
        compose.onNodeWithText(EnglishStrings.copy).assertIsDisplayed()
        compose.onNodeWithText(EnglishStrings.reuseMessage).assertDoesNotExist()
    }

    @Test
    fun `the menu of a message that is rewound on the PC closes`() {
        showChat(messages = 3)
        waitForText("message 3")
        longPress("message 3")
        compose.onNodeWithText(EnglishStrings.copy).assertIsDisplayed()
        workstation.send(
            """{"type":"session_delta","sessionId":"$SESSION","baseRev":1,"rev":2,"payload":{"rev":2,""" +
                """"upserts":[],"removedIds":["2","3"],"messageOrder":["1"]}}""",
        )
        eventuallyTrue("rewind") { repo.activeChat.value?.rev == 2L }
        compose.waitUntil(30_000) { compose.onAllNodesWithText(EnglishStrings.copy).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("message 3").assertDoesNotExist()
        longPress("message 1")
        compose.onNodeWithText(EnglishStrings.copy).assertIsDisplayed()
    }

    @Test
    fun `a screen reader offers the actions of a message by name`() {
        showChat(messages = 3)
        waitForText("message 3")
        val config = compose.onNodeWithText("message 1").fetchSemanticsNode().config
        assertEquals(EnglishStrings.messageActions, config[SemanticsActions.OnLongClick].label)
        val actions = config[SemanticsActions.CustomActions]
        assertEquals(listOf(EnglishStrings.copyMessage, EnglishStrings.reuseMessage), actions.map { it.label })
        compose.runOnIdle { actions.forEach { it.action() } }
        assertEquals("message 1", clipboardText)
        compose.onNode(hasSetTextAction()).assertTextEquals("message 1")
    }

    @Test
    fun `an @ searches the files of the session`() {
        workstation.reply(
            "GET /api/sessions/$SESSION/files",
            """{"files":[{"path":"src/çalışma notu.txt","kind":"file"}],"truncated":false}""",
        )
        showChat(messages = 2)
        waitForText("message 2")
        val input = compose.onNode(hasSetTextAction())
        input.performTextInput("mail a@b.com about @çal&ış")
        waitForText("çalışma notu.txt")
        compose.onNodeWithText("çalışma notu.txt").performClick()
        input.assertTextEquals("mail a@b.com about @src/çalışma notu.txt ")
        val asked = workstation.requests.filter { "/files" in it.path.orEmpty() }.map { it.requestUrl!!.queryParameter("q") }
        assertEquals(listOf("çal&ış"), asked)
    }

    @Test
    fun `with an older daemon an @ is just a character`() {
        workstation.reply("POST /api/sessions/$SESSION/prompt", """{"ok":true}""")
        showChat(messages = 2)
        waitForText("message 2")
        val input = compose.onNode(hasSetTextAction())
        val searches = { workstation.count("GET /api/sessions/$SESSION/files") }
        input.performTextInput("see @al")
        compose.waitUntil(30_000) { searches() == 1 }
        input.performTextInput("pha")
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        assertEquals("is not asked again", 1, searches())
        compose.onNodeWithText(EnglishStrings.noFilesFound).assertDoesNotExist()
        assertEquals(null, repo.activeChat.value!!.error)
        input.assertTextEquals("see @alpha")
        compose.onNodeWithContentDescription("Send").performClick()
        eventuallyTrue("prompt") { workstation.count("POST /api/sessions/$SESSION/prompt") == 1 }
    }
}
