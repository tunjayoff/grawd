package com.tunjayoff.grawd.ui

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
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
            input.assertTextContains(EnglishStrings.typeSlashForCommands) // Empty again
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
}
