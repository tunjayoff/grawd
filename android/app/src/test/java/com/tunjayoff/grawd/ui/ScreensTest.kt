package com.tunjayoff.grawd.ui

import android.app.Application
import android.content.ClipboardManager
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasAnySibling
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tunjayoff.grawd.FakeKeystore
import com.tunjayoff.grawd.data.AppLanguage
import com.tunjayoff.grawd.data.ConnectionState
import com.tunjayoff.grawd.data.FakeWorkstation
import com.tunjayoff.grawd.data.GrawdRepository
import com.tunjayoff.grawd.data.ImageAttachmentPayload
import com.tunjayoff.grawd.data.ThemeMode
import com.tunjayoff.grawd.data.eventuallyTrue
import com.tunjayoff.grawd.ui.screens.ChatScreen
import com.tunjayoff.grawd.ui.screens.SessionsScreen
import com.tunjayoff.grawd.ui.theme.EnglishStrings
import com.tunjayoff.grawd.ui.theme.GrawdTheme
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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
import org.robolectric.shadows.ShadowToast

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

    private val toBottom get() = compose.onAllNodesWithContentDescription(EnglishStrings.scrollToBottom).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `a sent message is shown, however far up the chat was`() {
        workstation.reply("POST /api/sessions/$SESSION/prompt", """{"ok":true}""")
        showChat(messages = 80)
        waitForText("message 80")
        val list = compose.onNode(hasScrollToIndexAction())
        list.performScrollToIndex(0)
        compose.onNodeWithText("message 1").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performTextInput("just sent")
        compose.onNodeWithText("message 80").assertDoesNotExist()
        compose.mainClock.autoAdvance = false // The spinners of a running turn never come to rest
        compose.onNodeWithContentDescription("Send").performClick()
        val shown = hasText("just sent") and hasSetTextAction().not()
        eventuallyTrue("the message on screen") {
            compose.mainClock.advanceTimeByFrame()
            runCatching { compose.onNode(shown).assertIsDisplayed() }.isSuccess
        }
        eventuallyTrue("the answer") { repo.activeChat.value!!.isRunning && workstation.count("POST /api/sessions/$SESSION/prompt") == 1 }
        compose.mainClock.advanceTimeBy(1_000)
        assertFalse("nothing is left below", toBottom)
    }

    @Test
    fun `the way to the bottom is offered within a single long reply`() {
        val long = (1..120).joinToString("\\n\\n") { "paragraph $it" }
        showMessages(message(1), """{"id":"2","role":"assistant","text":"$long"}""")
        waitForText("paragraph 120")
        compose.waitForIdle()
        assertFalse("at the end", toBottom)
        val list = compose.onNode(hasScrollToIndexAction())
        fun scrollUp(dp: Int) = list.performTouchInput {
            down(center)
            moveBy(Offset(0f, viewConfiguration.touchSlop + dp.dp.toPx()))
            advanceEventTime(500) // So that it does not go on by itself
            up()
        }
        scrollUp(40)
        compose.waitForIdle()
        assertFalse("a few lines are not worth a button", toBottom)
        repeat(3) { scrollUp(250) }
        compose.waitForIdle()
        compose.onNodeWithText("paragraph 120").assertIsNotDisplayed()
        assertTrue("a screen further up", toBottom)
        compose.onNodeWithContentDescription(EnglishStrings.scrollToBottom).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("paragraph 120").assertIsDisplayed()
        assertFalse(toBottom)
    }

    @Test
    fun `a message the terminal has no room for because of unsent text goes back to the composer`() {
        workstation.reply(
            "POST /api/sessions/$SESSION/prompt",
            """{"error":"There is unsent text in the input box of the terminal. Send or clear it there first.","code":"terminal_draft"}""",
            status = 409,
        )
        showChat(messages = 2)
        waitForText("message 2")
        compose.onNode(hasSetTextAction()).performTextInput("from the phone")
        compose.onNodeWithContentDescription("Send").performClick()
        waitForText("There is unsent text in the input box of the terminal. Send or clear it there first.")
        compose.onNode(hasSetTextAction()).assertTextEquals("from the phone")
        assertEquals(listOf("message 1", "message 2"), repo.activeChat.value!!.messages.map { it.text })
        assertFalse(repo.activeChat.value!!.isRunning)
    }

    @Test
    fun `the modes of a chat say so when agy asks for no approval at all`() {
        workstation.reply("GET /api/status", """{"ok":true,"endpoints":{"ordered":[]}}""")
        showChat(messages = 1)
        waitForText("message 1")
        openSheet("/mode")
        waitForText(EnglishStrings.executionMode)
        compose.onNodeWithText(EnglishStrings.alwaysProceedNotice).assertDoesNotExist() // Nor with an older workstation
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss)).performSemanticsAction(SemanticsActions.Dismiss)
        compose.waitUntil(30_000) { compose.onAllNodesWithText(EnglishStrings.executionMode).fetchSemanticsNodes().isEmpty() }

        // Changed on the PC since the phone has connected
        workstation.reply("GET /api/status", """{"ok":true,"endpoints":{"ordered":[]},"alwaysProceed":true}""")
        openSheet("/mode")
        awaitLoaded(EnglishStrings.alwaysProceedNotice)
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

    @Test
    fun `the best match is in full view, whatever the suggestions showed before`() {
        val others = (1..30).joinToString(",") { """{"name":"other$it","description":"works with agents"}""" }
        val own = """{"name":"agents-plus","description":"More of them"},{"name":"agents","description":"Lists them"}"""
        showMessages(message(1), live = """"availableCommands":[$others,$own]""")
        val input = compose.onNode(hasSetTextAction())
        fun suggested(command: String) = hasText(command) and hasSetTextAction().not()
        input.performTextInput("/")
        waitForText("/other1")
        val list = compose.onNode(hasScrollToIndexAction() and hasAnyDescendant(hasText("/other1")))
        list.performTouchInput { swipeUp(startY = bottom - 1f, endY = centerY, durationMillis = 400) }
        for (typed in listOf("agent", "s")) {
            input.performTextInput(typed)
            compose.waitForIdle()
            val row = compose.onNode(suggested("/agents")).assertIsDisplayed().fetchSemanticsNode()
            assertEquals("cut off after $typed", row.size.height.toFloat(), row.boundsInRoot.height, 0.5f)
        }
        val (exact, longer) = listOf("/agents", "/agents-plus").map { compose.onNode(suggested(it)).fetchSemanticsNode().boundsInRoot.top }
        assertTrue("the command itself comes first", exact < longer)
    }

    private fun showRing(live: String, vararg messages: String) {
        val items = """{"group":"Gemini Models","window":"Weekly","remainingPercent":92}"""
        workstation.reply("GET /api/status", """{"ok":true,"machineName":"pc","usage":{"items":[$items]}}""")
        repo.refreshStatus(forceUsage = true)
        eventuallyTrue("the limits of the plan") { repo.usage.value.items.isNotEmpty() }
        showMessages(*messages, live = live)
    }

    private fun assertRing(percent: Int) =
        compose.onNodeWithContentDescription("${EnglishStrings.contextWindow}: ${EnglishStrings.percentUsed(percent)}").assertIsDisplayed()

    @Test
    fun `the ring of an empty chat stands for its context, not for the limits of the plan`() {
        showRing("")
        assertRing(0)
        showsLimits()
    }

    @Test
    fun `the ring of a chat goes on with the same meaning after a reply`() {
        showRing(""""usage":{"used":10500,"size":1048576}""", message(1), message(2))
        waitForText("message 2")
        assertRing(1)
        showsLimits()
    }

    @Test
    fun `the ring does not claim an empty context when nobody knows`() {
        showRing("", message(1), message(2))
        waitForText("message 2")
        compose.onNodeWithContentDescription(EnglishStrings.contextWindow).assertIsDisplayed()
        compose.onNodeWithText("0").assertDoesNotExist()
    }

    /** They are still one tap away, with their names. */
    private fun showsLimits() {
        compose.onNodeWithContentDescription(EnglishStrings.contextWindow, substring = true).performClick()
        waitForText(EnglishStrings.percentUsed(8))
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

    private val fork = "11111111-4f89-11d3-9a0c-0305e82c3301"
    private val actions = """"actions":{"fork":true,"rename":"grawd"},"""

    private fun session(id: String, title: String, messages: String, extra: String = "") = workstation.reply(
        "GET /api/sessions/$id",
        """{"rev":1,"meta":{"id":"$id","title":"$title","cwd":"/w","isActive":true},"live":{},$extra"messages":[$messages]}""",
    )

    private fun openChat(vararg opened: MutableList<String>) {
        repo.openSession(SESSION)
        eventuallyTrue("session") { repo.activeChat.value?.isLoading == false }
        compose.setContent {
            GrawdTheme(themeMode = ThemeMode.DARK, language = AppLanguage.ENGLISH) {
                ChatScreen(repo, onBack = {}, onOpenRelated = { id -> opened.forEach { it += id }; repo.openSession(id) })
            }
        }
    }

    private fun lastBody(route: String) = workstation.requests.last { "${it.method} ${it.path.orEmpty().substringBefore('?')}" == route }.body.readUtf8()

    @Test
    fun `a fork opens with the message in its box and names its origin`() {
        session(SESSION, "Main", (1..3).joinToString(",", transform = ::message), actions)
        session(fork, "Copy", message(1) + "," + message(2), """$actions"forkedFrom":{"id":"$SESSION","title":"Main","exists":true},""")
        workstation.reply("POST /api/sessions/$SESSION/fork", """{"session":{"sessionId":"$fork","cwd":"/w"},"text":"message 3"}""", status = 201)
        val opened = mutableListOf<String>()
        openChat(opened)
        waitForText("message 3")
        longPress("message 3")
        compose.onNodeWithText(EnglishStrings.forkFromHere).performClick()
        waitForText("Forked from ‘Main’")
        assertEquals(listOf(fork), opened)
        compose.onNode(hasSetTextAction()).assertTextEquals("message 3")
        assertEquals(EnglishStrings.forkSharesFolder, ShadowToast.getTextOfLatestToast())
        val body = lastBody("POST /api/sessions/$SESSION/fork")
        assertTrue(body, """"messageId":"3","position":"before"""" in body)
        assertEquals("nothing is sent by itself", 0, workstation.count("POST /api/sessions/$fork/prompt"))

        compose.onNodeWithText("Forked from ‘Main’").performClick()
        waitForText("message 3")
        assertEquals(listOf(fork, SESSION), opened)
        compose.onNodeWithText("Forked from ‘Main’").assertDoesNotExist()
        compose.onNode(hasSetTextAction()).assertTextContains(EnglishStrings.composerHint)
    }

    @Test
    fun `a fork that fails says why, and trying again after a lost answer asks for the same one`() {
        session(SESSION, "Main", message(1), actions)
        val asked = mutableListOf<String>()
        val answers = ArrayDeque(
            listOf(
                502 to """{"error":"gone wrong"}""",
                409 to """{"error":"agy did not fork at this message.","code":"fork_mismatch"}""",
                409 to """{"error":"Still working.","code":"session_running"}""",
            ),
        )
        workstation.handle("POST /api/sessions/$SESSION/fork") {
            asked += Regex(""""clientId":"([^"]+)"""").find(it.body.readUtf8())!!.groupValues[1]
            val (status, body) = answers.removeFirst()
            workstation.json(status, body)
        }
        openChat()
        waitForText("message 1")
        for (reason in listOf("gone wrong", "agy did not fork at this message.", "Still working.")) {
            longPress("message 1")
            compose.onNodeWithText(EnglishStrings.forkFromHere).performClick()
            waitForText(reason)
        }
        assertEquals("nobody knows whether the first one worked", asked[0], asked[1])
        assertTrue("the second one did not", asked[1] != asked[2])
        assertEquals(SESSION, repo.activeChat.value?.sessionId)
    }

    @Test
    fun `an older workstation is not offered what it cannot do`() {
        showChat(messages = 1)
        waitForText("message 1")
        longPress("message 1")
        compose.onNodeWithText(EnglishStrings.copy).assertIsDisplayed()
        compose.onNodeWithText(EnglishStrings.forkFromHere).assertDoesNotExist()
        compose.onNodeWithText(EnglishStrings.reuseMessage).performClick()
        compose.onNodeWithContentDescription(EnglishStrings.moreOptions).performClick()
        compose.onNodeWithText(EnglishStrings.rename).assertDoesNotExist()
        compose.onNodeWithText(EnglishStrings.searchInChat).performClick()
        compose.onNodeWithContentDescription(EnglishStrings.searchInChat).performTextInput("x")
        waitForText(EnglishStrings.searchUnsupported)
    }

    @Test
    fun `a message that has not been recorded yet cannot be forked at`() {
        session(SESSION, "Main", message(1), actions)
        workstation.reply("POST /api/sessions/$SESSION/prompt", """{"ok":true}""")
        openChat()
        waitForText("message 1")
        compose.onNode(hasSetTextAction()).performTextInput("just sent")
        compose.mainClock.autoAdvance = false // The spinners of a running turn never come to rest
        compose.onNodeWithContentDescription("Send").performClick()
        eventuallyTrue("prompt") {
            compose.mainClock.advanceTimeByFrame()
            compose.onAllNodesWithText("just sent").fetchSemanticsNodes().any { SemanticsActions.CustomActions in it.config }
        }
        fun actionsOf(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes()
            .firstNotNullOf { it.config.getOrNull(SemanticsActions.CustomActions) }.map { it.label }
        assertTrue(EnglishStrings.forkFromHere in actionsOf("message 1"))
        assertFalse(EnglishStrings.forkFromHere in actionsOf("just sent"))
    }

    /** What a coroutine of the screen has loaded is last written on another thread, which only an idle screen notices. */
    private fun awaitShown(text: String, isShown: Boolean) = eventuallyTrue("$text: $isShown") {
        compose.waitForIdle()
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() == isShown
    }

    private fun awaitLoaded(text: String) = awaitShown(text, true)
    private fun awaitGone(text: String) = awaitShown(text, false)

    private val panelJson = """"terminalPanel":{"kind":"panel","title":"Tasks","keys":["escape"]},"""

    private fun screenJson(kind: String, title: String, id: String, keys: String = "") =
        """{"kind":"$kind","title":"$title","lines":["$title is here"],"cols":80,"screenId":"$id","keys":[$keys]}"""

    @Test
    fun `a panel that is open on the PC is named, and closed from the message box`() {
        session(SESSION, "Main", message(1), panelJson)
        workstation.reply("POST /api/sessions/$SESSION/prompt", """{"ok":true}""")
        workstation.reply("GET /api/sessions/$SESSION/terminal", screenJson("panel", "Tasks", "id-1", "\"escape\""))
        workstation.handle("POST /api/sessions/$SESSION/terminal") {
            session(SESSION, "Main", message(1))
            workstation.json(200, """{"ok":true,"kind":"composer"}""")
        }
        openChat()
        awaitLoaded("A panel is open on PC: Tasks")
        val input = compose.onNode(hasSetTextAction())
        input.performTextInput("written meanwhile")
        compose.onNodeWithContentDescription("Send").performClick()
        input.assertTextEquals("written meanwhile")
        assertEquals(0, workstation.count("POST /api/sessions/$SESSION/prompt"))

        compose.onNodeWithText(EnglishStrings.close).performClick()
        awaitGone("A panel is open on PC: Tasks")
        val pressed = workstation.requests.single { it.method == "POST" && it.path.orEmpty().endsWith("/terminal") }.body.readUtf8()
        assertEquals("""{"key":"escape","screenId":"id-1"}""", pressed)
        input.assertTextEquals("written meanwhile")
        compose.mainClock.autoAdvance = false // The spinners of a running turn never come to rest
        compose.onNodeWithContentDescription("Send").performClick()
        eventuallyTrue("prompt") { workstation.count("POST /api/sessions/$SESSION/prompt") == 1 }
    }

    @Test
    fun `nothing is pressed when something else is open by now`() {
        session(SESSION, "Main", message(1), panelJson)
        workstation.reply("GET /api/sessions/$SESSION/terminal", screenJson("panel", "Rewind Conversation", "id-1", "\"escape\""))
        openChat()
        awaitLoaded("A panel is open on PC: Tasks")
        val before = workstation.count("GET /api/sessions/$SESSION")
        compose.onNodeWithText(EnglishStrings.close).performClick()
        eventuallyTrue("another look") { workstation.count("GET /api/sessions/$SESSION") > before }
        assertEquals(0, workstation.count("POST /api/sessions/$SESSION/terminal"))
    }

    @Test
    fun `another program in the terminal can only be looked at`() {
        session(SESSION, "Main", message(1), """"terminalPanel":{"kind":"unknown","title":"","keys":[]},""")
        val isSheetDrawn = CountDownLatch(1)
        workstation.handle("GET /api/sessions/$SESSION/terminal") {
            isSheetDrawn.await(30, TimeUnit.SECONDS)
            workstation.json(200, screenJson("unknown", "vim", "id-1"))
        }
        openChat()
        awaitLoaded(EnglishStrings.terminalProgramOpen)
        compose.onNodeWithText(EnglishStrings.close).assertDoesNotExist()
        assertEquals("nobody has asked for the screen", 0, workstation.count("GET /api/sessions/$SESSION/terminal"))
        compose.onNodeWithText(EnglishStrings.showTerminal).performClick()
        compose.onNodeWithContentDescription(EnglishStrings.loading).assertExists()
        isSheetDrawn.countDown()
        awaitLoaded("vim is here")
        compose.onNodeWithText(EnglishStrings.closePanel).assertDoesNotExist()
        workstation.reply("GET /api/sessions/$SESSION/terminal", screenJson("panel", "Tasks", "id-2", "\"escape\""))
        compose.onNodeWithContentDescription(EnglishStrings.refresh).performClick()
        awaitLoaded("Tasks is here")
        workstation.reply("POST /api/sessions/$SESSION/terminal", """{"ok":true,"kind":"composer"}""")
        compose.onNodeWithText(EnglishStrings.closePanel).performClick()
        awaitGone("Tasks is here")
        assertEquals(1, workstation.count("POST /api/sessions/$SESSION/terminal"))
    }

    private fun attachedJson(count: Int, summary: String = "") = """"terminalAttachments":{"count":$count,"summary":"$summary"},"""

    @Test
    fun `what is attached on the PC is named above the message box`() {
        session(SESSION, "Main", message(1), attachedJson(1, "95 KB, image/png"))
        openChat()
        awaitLoaded("1 attachment ready on PC")
        compose.onNodeWithText("95 KB, image/png").assertIsDisplayed()
        workstation.send(
            """{"type":"session_delta","sessionId":"$SESSION","baseRev":1,"rev":2,"payload":{"rev":2,"upserts":[],"removedIds":[],""" +
                """"messageOrder":["1"],${attachedJson(3)}"status":"idle"}}""",
        )
        awaitLoaded("3 attachments ready on PC")
        compose.onNodeWithText(EnglishStrings.sendToPc).assertDoesNotExist() // Nothing here to add
        workstation.send(
            """{"type":"session_delta","sessionId":"$SESSION","baseRev":2,"rev":3,"payload":{"rev":3,"upserts":[],"removedIds":[],""" +
                """"messageOrder":["1"],"terminalAttachments":null}}""",
        )
        awaitGone("3 attachments ready on PC")
    }

    /** The only way to an image without the photo picker: a prompt that comes back. */
    private fun openChatWithImage(extra: String) {
        fun sessionJson(more: String) = """{"rev":1,"meta":{"id":"$SESSION","title":"Main","cwd":"/w","isActive":true,"terminalState":"synced"},""" +
            """"live":{},$more"messages":[${message(1)}]}"""
        workstation.reply("GET /api/sessions/$SESSION", sessionJson(extra))
        workstation.reply("POST /api/sessions/$SESSION/prompt", """{"error":"Try again."}""", status = 409)
        openChat()
        awaitLoaded("message 1")
        repo.sendPrompt("look at this", listOf(ImageAttachmentPayload("AAAA", "image/jpeg", "a.jpg")))
        eventuallyTrue("the prompt in the message box") {
            compose.waitForIdle()
            compose.onAllNodesWithContentDescription(EnglishStrings.removeImage).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private val stageRoute = "/api/sessions/$SESSION/stage-attachments"
    private val canStage = """"actions":{"stageAttachments":true},"""

    @Test
    fun `an image moves to the PC, and what was typed stays`() {
        openChatWithImage(canStage)
        val isAttached = CountDownLatch(1)
        workstation.handle("POST $stageRoute") {
            isAttached.await(30, TimeUnit.SECONDS)
            workstation.reply(
                "GET /api/sessions/$SESSION",
                """{"rev":2,"meta":{"id":"$SESSION","title":"Main","cwd":"/w","isActive":true,"terminalState":"synced"},"live":{},""" +
                    """$canStage${attachedJson(1)}"messages":[${message(1)}]}""",
            )
            workstation.json(200, """{"ok":true,"terminalAttachments":{"count":1,"summary":""}}""")
        }
        val sentBefore = workstation.count("POST /api/sessions/$SESSION/prompt")
        compose.mainClock.autoAdvance = false // The spinner never comes to rest
        compose.onNodeWithText(EnglishStrings.sendToPc).performClick()
        compose.mainClock.advanceTimeBy(100)
        compose.onNodeWithContentDescription(EnglishStrings.sendingToPc, useUnmergedTree = true).assertExists()
        compose.onNodeWithText(EnglishStrings.sendToPc).assertIsNotEnabled()
        compose.onNodeWithContentDescription("Send").assertIsNotEnabled() // Or it would go along twice
        compose.onNodeWithContentDescription(EnglishStrings.removeImage).assertIsNotEnabled()
        isAttached.countDown()
        eventuallyTrue("the image on the PC") {
            compose.mainClock.advanceTimeByFrame()
            compose.onAllNodesWithText("1 attachment ready on PC").fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithContentDescription(EnglishStrings.removeImage).fetchSemanticsNodes().isEmpty()
        }
        compose.mainClock.autoAdvance = true
        compose.onNodeWithText(EnglishStrings.sendToPc).assertDoesNotExist()
        compose.onNode(hasSetTextAction()).assertTextEquals("look at this")

        compose.mainClock.autoAdvance = false // The spinners of a running turn never come to rest
        workstation.reply("POST /api/sessions/$SESSION/prompt", """{"ok":true}""")
        compose.onNodeWithContentDescription("Send").performClick()
        eventuallyTrue("the prompt") { workstation.count("POST /api/sessions/$SESSION/prompt") == sentBefore + 1 }
        val prompt = lastBody("POST /api/sessions/$SESSION/prompt")
        assertTrue(prompt, "look at this" in prompt && "images" !in prompt)
    }

    @Test
    fun `an image that the PC does not take stays here, with the reason`() {
        openChatWithImage(canStage)
        workstation.reply("POST $stageRoute", """{"error":"Close this tab.","code":"terminal_tab_outdated"}""", status = 409)
        compose.onNodeWithText(EnglishStrings.sendToPc).performClick()
        awaitLoaded("Close this tab.")
        compose.onNodeWithContentDescription(EnglishStrings.removeImage).assertExists()
        compose.onNodeWithText(EnglishStrings.sendToPc).assertIsEnabled()
        compose.onNodeWithContentDescription("Send").assertIsEnabled()
        compose.onNode(hasSetTextAction()).assertTextEquals("look at this")
    }

    @Test
    fun `an image is only offered to a PC that can take it`() {
        openChatWithImage("")
        compose.onNodeWithText(EnglishStrings.sendToPc).assertDoesNotExist()
        compose.onNodeWithContentDescription(EnglishStrings.removeImage).assertExists()
    }

    private val isRewindSheetDrawn = CountDownLatch(1)

    /** Not before the sheet is there: a state that changes while it is drawn for the first time can get lost in a test. */
    private fun replyToPreview(preview: String) = workstation.handle("GET /api/sessions/$SESSION/rewind-preview") {
        isRewindSheetDrawn.await(30, TimeUnit.SECONDS)
        workstation.json(200, preview)
    }

    private fun openRewindSheet() {
        compose.onNodeWithText(EnglishStrings.rewindHere).performClick()
        compose.onNodeWithContentDescription(EnglishStrings.loading).assertExists()
        isRewindSheetDrawn.countDown()
    }

    private val rewindable = """"actions":{"fork":true,"rename":"agy","rewind":"terminal"},"""

    /** What a long press on this message offers besides copying it. */
    private fun assertOffers(text: String, rewind: Boolean, fork: Boolean = true) {
        val labels = compose.onNode(hasText(text) and hasSetTextAction().not()).fetchSemanticsNode()
            .config[SemanticsActions.CustomActions].map { it.label }
        assertEquals("rewind of $text" to rewind, "rewind of $text" to (EnglishStrings.rewindHere in labels))
        assertEquals("fork of $text" to fork, "fork of $text" to (EnglishStrings.forkFromHere in labels))
    }

    @Test
    fun `a rewind is offered in a terminal, but not over acp, during a turn or for a message that is not recorded yet`() {
        session(SESSION, "Main", message(1) + """,{"id":"local-9","role":"user","text":"just sent"}""", rewindable)
        session(fork, "Phone", message(1), actions)
        openChat()
        waitForText("message 1")
        assertOffers("message 1", rewind = true)
        assertOffers("just sent", rewind = false, fork = false)
        longPress("message 1")
        compose.onNodeWithText(EnglishStrings.rewindHere).assertIsDisplayed()

        repo.openSession(fork)
        eventuallyTrue("the other session") { repo.activeChat.value?.let { it.sessionId == fork && !it.isLoading } == true }
        awaitGone("just sent")
        awaitLoaded("message 1") // In between, neither of the two lists is there
        assertOffers("message 1", rewind = false)
        longPress("message 1")
        compose.onNodeWithText(EnglishStrings.forkFromHere).assertIsDisplayed()
        compose.onNodeWithText(EnglishStrings.rewindHere).assertDoesNotExist()

        val watchesBefore = workstation.messages.count { "\"watch\"" in it && SESSION in it }
        repo.openSession(SESSION)
        // Reopening a cached session shows it at once while its reload runs; wait for the reload to finish before sending turn_started
        eventuallyTrue("the first session reloaded") { workstation.messages.count { "\"watch\"" in it && SESSION in it } > watchesBefore }
        waitForText("just sent")
        compose.mainClock.autoAdvance = false // The spinners of a running turn never come to rest
        workstation.send("""{"type":"turn_started","sessionId":"$SESSION"}""")
        eventuallyTrue("turn") {
            compose.mainClock.advanceTimeByFrame()
            repo.activeChat.value?.isRunning == true
        }
        eventuallyTrue("no rewind during a turn") {
            compose.mainClock.advanceTimeByFrame()
            runCatching { assertOffers("message 1", rewind = false) }.isSuccess
        }
    }

    @Test
    fun `a rewind takes the chat only, and puts the message into the box`() {
        session(SESSION, "Main", (1..3).joinToString(",", transform = ::message), rewindable)
        replyToPreview("""{"removedMessages":0,"files":["/w/src/a.txt"],"startsNewSession":false,"canRestoreFiles":true}""")
        workstation.handle("POST /api/sessions/$SESSION/rewind") {
            session(SESSION, "Main", message(1) + "," + message(2), rewindable)
            workstation.json(200, """{"ok":true,"text":"message 3, as it was","startsNewSession":false,"isBoxClear":false}""")
        }
        openChat()
        waitForText("message 3")
        longPress("message 3")
        openRewindSheet()
        awaitLoaded("src/a.txt")
        val asked = workstation.requests.last { "rewind-preview" in it.path.orEmpty() }.path
        assertEquals("/api/sessions/$SESSION/rewind-preview?messageId=3", asked)
        assertEquals("nothing happens before it is confirmed", 0, workstation.count("POST /api/sessions/$SESSION/rewind"))
        compose.onNode(isSelectable() and hasText(EnglishStrings.rewindChatOnly)).assertIsSelected()
        compose.onNodeWithText(EnglishStrings.rewindConfirm).performClick()
        awaitGone(EnglishStrings.rewindTitle)
        awaitGone("message 3")
        compose.onNode(hasSetTextAction()).assertTextEquals("message 3, as it was")
        val body = lastBody("POST /api/sessions/$SESSION/rewind")
        assertTrue(body, """"messageId":"3","scope":"conversation","clientId":"""" in body)
        assertEquals(EnglishStrings.rewindBoxNotClear, ShadowToast.getTextOfLatestToast())
        assertEquals("nothing is sent by itself", 0, workstation.count("POST /api/sessions/$SESSION/prompt"))
    }

    @Test
    fun `after a rewind the last message that is left can be seen above the message box`() {
        val text = (1..7).joinToString("\\n") { "line $it" }
        session(SESSION, "Main", (1..60).joinToString(",", transform = ::message), rewindable)
        replyToPreview("""{"removedMessages":29,"startsNewSession":false}""")
        workstation.handle("POST /api/sessions/$SESSION/rewind") {
            session(SESSION, "Main", (1..30).joinToString(",", transform = ::message), rewindable)
            workstation.json(200, """{"ok":true,"text":"$text","startsNewSession":false,"isBoxClear":true}""")
        }
        openChat()
        waitForText("message 60")
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(28)
        longPress("message 31")
        openRewindSheet()
        awaitLoaded(EnglishStrings.rewindRemoves(29))
        compose.onNodeWithText(EnglishStrings.rewindConfirm).performClick()
        awaitGone(EnglishStrings.rewindTitle)
        awaitGone("message 31")
        compose.waitForIdle()
        /** How far the last message is above the edge of the chat; negative if it goes on behind the message box. */
        fun gapBelow(): Float {
            val last = compose.onNodeWithText("message 30").assertIsDisplayed().fetchSemanticsNode()
            val list = compose.onNode(hasScrollToIndexAction()).fetchSemanticsNode()
            return list.positionInRoot.y + list.size.height - last.positionInRoot.y - last.size.height
        }
        val gap = gapBelow()
        assertTrue("$gap", gap > 0)

        // It stays there while the box grows, but not against the user
        compose.onNode(hasSetTextAction()).performTextReplacement("short")
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).performTextReplacement(text.replace("\\n", "\n"))
        compose.waitForIdle()
        assertEquals(gap, gapBelow(), 1f)
        compose.onNode(hasSetTextAction()).performTextReplacement("short")
        compose.onNode(hasScrollToIndexAction()).performTouchInput { swipeDown() }
        compose.waitForIdle()
        compose.onNodeWithText("message 30").assertDoesNotExist()
        compose.onNode(hasSetTextAction()).performTextReplacement(text.replace("\\n", "\n"))
        compose.waitForIdle()
        compose.onNodeWithText("message 30").assertDoesNotExist()
    }

    @Test
    fun `a rewind that is refused says why and changes nothing`() {
        session(SESSION, "Main", message(1), rewindable)
        replyToPreview("""{"removedMessages":2,"files":[]}""")
        val asked = mutableListOf<String>()
        val answers = ArrayDeque(
            listOf(
                502 to """{"error":"gone wrong"}""",
                409 to """{"error":"There is unsent text.","code":"terminal_draft"}""",
                409 to """{"error":"Not offered here.","code":"rewind_not_offered"}""",
            ),
        )
        workstation.handle("POST /api/sessions/$SESSION/rewind") {
            asked += it.body.readUtf8()
            val (status, body) = answers.removeFirst()
            workstation.json(status, body)
        }
        openChat()
        waitForText("message 1")
        longPress("message 1")
        openRewindSheet()
        awaitLoaded(EnglishStrings.rewindRemoves(2))
        compose.onNodeWithText(EnglishStrings.rewindFilesCaveat, substring = true).assertDoesNotExist()
        compose.onNodeWithText(EnglishStrings.rewindNoFiles, substring = true).assertExists()
        compose.onNode(isSelectable() and hasText(EnglishStrings.rewindChatAndFiles)).performClick()
        for (reason in listOf("gone wrong", "There is unsent text.", "Not offered here.")) {
            compose.onNodeWithText(EnglishStrings.rewindConfirm).performClick()
            awaitLoaded(reason)
        }
        assertTrue(asked[0], """"scope":"conversation_and_files""" in asked[0])
        assertEquals("nobody knows whether the first one worked", asked[0], asked[1])
        assertTrue("the second one did not", asked[1] != asked[2])
        compose.onNodeWithText(EnglishStrings.cancel).performClick()
        awaitGone(EnglishStrings.rewindTitle)
        compose.onNodeWithText("message 1").assertExists()
        compose.onNode(hasSetTextAction()).assertTextContains(EnglishStrings.composerHint)
    }

    private fun moveTerminal(to: String) = workstation.send("""{"type":"terminal_moved","fromSessionId":"$SESSION","toSessionId":"$to"}""")

    @Test
    fun `a terminal that goes on with another session is only followed when that is asked for`() {
        session(SESSION, "Main", message(1), rewindable)
        session(fork, "Next", message(2), rewindable)
        val opened = mutableListOf<String>()
        openChat(opened)
        waitForText("message 1")
        workstation.send("""{"type":"terminal_moved","fromSessionId":"$fork","toSessionId":"$SESSION"}""")
        moveTerminal(fork)
        awaitLoaded(EnglishStrings.terminalMoved)
        repo.reloadActiveSession(SESSION)
        eventuallyTrue("reload") { repo.activeChat.value?.isLoading == false }
        compose.onNodeWithText(EnglishStrings.terminalMoved).assertIsDisplayed()
        assertEquals(SESSION, repo.activeChat.value?.sessionId)
        compose.onNodeWithText(EnglishStrings.openMoved).performClick()
        awaitLoaded("message 2")
        assertEquals(listOf(fork), opened)
        compose.onNodeWithText(EnglishStrings.terminalMoved).assertDoesNotExist()
    }

    @Test
    fun `after a rewind to the first message the phone goes along with its next one`() {
        session(SESSION, "Main", message(1), rewindable)
        session(fork, "Next", message(2), rewindable)
        replyToPreview("""{"removedMessages":14,"startsNewSession":true}""")
        workstation.reply("POST /api/sessions/$SESSION/rewind", """{"ok":true,"text":"message 1","startsNewSession":true,"isBoxClear":true}""")
        val opened = mutableListOf<String>()
        openChat(opened)
        waitForText("message 1")
        longPress("message 1")
        openRewindSheet()
        awaitLoaded(EnglishStrings.rewindStartsNewSession)
        compose.onNodeWithText(EnglishStrings.rewindRemoves(14)).assertDoesNotExist() // They all stay
        compose.onNodeWithText(EnglishStrings.rewindConfirm).performClick()
        awaitGone(EnglishStrings.rewindTitle)
        assertEquals("the chat looks the same as before", EnglishStrings.rewoundToStart, ShadowToast.getTextOfLatestToast())
        compose.onNode(hasSetTextAction()).assertTextEquals("message 1")
        moveTerminal(fork)
        awaitLoaded("message 2")
        assertEquals(fork, repo.activeChat.value?.sessionId)
        assertEquals("the old session is not what one goes back to", emptyList<String>(), opened)
        compose.onNode(hasSetTextAction()).assertTextEquals("message 1")

        repo.openSession(SESSION)
        eventuallyTrue("the old session") { repo.activeChat.value?.let { it.sessionId == SESSION && !it.isLoading } == true }
        moveTerminal(fork)
        awaitLoaded(EnglishStrings.terminalMoved)
        assertEquals("only once", SESSION, repo.activeChat.value?.sessionId)
    }

    @Test
    fun `a rewind to the first message says in one note what to do on the PC`() {
        session(SESSION, "Main", message(1), rewindable)
        replyToPreview("""{"removedMessages":0,"startsNewSession":true}""")
        workstation.reply("POST /api/sessions/$SESSION/rewind", """{"ok":true,"text":"message 1","startsNewSession":true,"isBoxClear":false}""")
        openChat()
        waitForText("message 1")
        longPress("message 1")
        openRewindSheet()
        awaitLoaded(EnglishStrings.rewindStartsNewSession)
        val before = ShadowToast.shownToastCount()
        compose.onNodeWithText(EnglishStrings.rewindConfirm).performClick()
        awaitGone(EnglishStrings.rewindTitle)
        assertEquals(before + 1, ShadowToast.shownToastCount())
        assertEquals(EnglishStrings.rewoundToStartBoxNotClear, ShadowToast.getTextOfLatestToast())
    }

    private fun work(stopTasks: String, status: String = "running") = """"actions":{"stopTasks":"$stopTasks"},"backgroundTasks":[""" +
        """{"id":"$SESSION/task-1","shortId":"task-1","title":"Dev server","command":"npm run dev","status":"$status"},""" +
        """{"id":"$SESSION/task-2","shortId":"task-2","title":"Wake up","command":"","status":"running"}],""" +
        """"subagents":[{"id":"a-1","title":"Runner","agentName":"self","status":"$status"}],"""

    private fun openSheet(command: String) {
        compose.onNode(hasSetTextAction()).performTextInput(command)
        compose.onNodeWithContentDescription("Send").performClick()
    }

    /** The chat behind the sheet has such a button as well. */
    private fun leaveDetails() = compose.onAllNodesWithContentDescription(EnglishStrings.back).onLast().performClick()

    private fun stopBodies() = workstation.requests.filter { it.path.orEmpty().endsWith("/tasks-stop") }.map { it.body.readUtf8() }

    @Test
    fun `a running command is stopped from its details, once the workstation has confirmed it`() {
        session(SESSION, "Main", message(1), work("each"))
        workstation.reply("POST /api/sessions/$SESSION/tasks-stop", """{"error":"Nothing was stopped.","code":"stop_ambiguous"}""", status = 409)
        openChat()
        awaitLoaded("message 1")
        openSheet("/tasks")
        awaitLoaded("Dev server")
        compose.onNodeWithText(EnglishStrings.stop).assertDoesNotExist() // Nothing to hit by mistake in the list
        compose.onNodeWithText(EnglishStrings.stopAll).assertDoesNotExist()
        compose.onNodeWithText("Wake up").performClick()
        awaitLoaded("task-2 · ${EnglishStrings.running}")
        compose.onNodeWithText(EnglishStrings.stop).assertDoesNotExist() // A timer
        leaveDetails()
        compose.onNodeWithText("Dev server").performClick()
        awaitLoaded(EnglishStrings.stop)
        compose.onNodeWithText(EnglishStrings.stop).performClick()
        awaitLoaded("Stop \"Dev server\"?")
        assertEquals("only after it is confirmed", 0, workstation.count("POST /api/sessions/$SESSION/tasks-stop"))
        val confirm = compose.onNode(hasText(EnglishStrings.stop) and hasClickAction() and hasAnyAncestor(isDialog()) and hasAnySibling(hasText(EnglishStrings.cancel)))
        confirm.performClick()
        awaitLoaded("Nothing was stopped.")
        compose.onNodeWithText("task-1 · ${EnglishStrings.running}").assertExists()

        workstation.handle("POST /api/sessions/$SESSION/tasks-stop") {
            session(SESSION, "Main", message(1), work("each", status = "stopped"))
            workstation.json(200, """{"ok":true,"via":"terminal"}""")
        }
        confirm.performClick()
        awaitLoaded("task-1 · ${EnglishStrings.stopped}")
        awaitGone(EnglishStrings.stop)
        assertEquals("""{"kind":"task","id":"$SESSION/task-1"}""", stopBodies().last())
    }

    @Test
    fun `a running subagent is stopped from its row`() {
        session(SESSION, "Main", message(1), work("each"))
        workstation.handle("POST /api/sessions/$SESSION/tasks-stop") {
            session(SESSION, "Main", message(1), work("each", status = "idle"))
            workstation.json(200, """{"ok":true,"via":"terminal"}""")
        }
        openChat()
        awaitLoaded("message 1")
        openSheet("/agents")
        awaitLoaded("Runner")
        compose.onNodeWithContentDescription("Stop Runner").performClick()
        awaitLoaded("Stop \"Runner\"?")
        compose.onNodeWithText(EnglishStrings.stop).performClick()
        awaitLoaded(EnglishStrings.noActiveSubagents)
        assertEquals(listOf("""{"kind":"agent","id":"a-1"}"""), stopBodies())
        compose.onNodeWithContentDescription("Stop Runner").assertDoesNotExist()
    }

    @Test
    fun `subagents of subagents are counted, listed below the one that has started them, opened and stopped`() {
        fun agent(id: String, title: String, status: String, parent: String, depth: Int) =
            """{"id":"$id","title":"$title","agentName":"self","status":"$status","parentId":"$parent","depth":$depth}"""
        val agents = listOf(
            agent("a-1", "Lead", "stopped", SESSION, 0), agent("a-2", "Worker", "running", "a-1", 1), agent("a-3", "Helper", "active", "a-2", 2),
            agent("a-4", "Finisher", "idle", "a-1", 1),
        )
        session(SESSION, "Main", message(1), """"actions":{"stopTasks":"each"},"subagents":[${agents.joinToString(",")}],""")
        session("a-3", "Helper", message(1))
        val opened = mutableListOf<String>()
        openChat(opened)
        awaitLoaded("message 1")
        compose.onNodeWithText(EnglishStrings.statusPillAgents(2)).assertExists()
        openSheet("/agents")
        awaitLoaded("Helper")
        fun left(title: String) = compose.onNodeWithText(title, useUnmergedTree = true).getUnclippedBoundsInRoot().left
        fun top(title: String) = compose.onNodeWithText(title, useUnmergedTree = true).getUnclippedBoundsInRoot().top
        assertTrue("each one further in", left("Lead") < left("Worker") && left("Worker") < left("Helper"))
        assertTrue("in this order", top("Lead") < top("Worker") && top("Worker") < top("Helper"))
        compose.onNode(hasText("Helper") and hasStateDescription(EnglishStrings.startedBy("Worker"))).assertExists()
        compose.onNodeWithText("Finisher").assertDoesNotExist()
        compose.onNodeWithText(EnglishStrings.pastSubagentsCount(1)).assertExists()

        compose.onNodeWithContentDescription("Stop Lead").assertDoesNotExist() // It is only there for those below it
        compose.onNodeWithContentDescription("Stop Helper").assertHasClickAction().performClick()
        awaitLoaded("Stop \"Helper\"?")
        assertTrue("the row behind the button was not meant", opened.isEmpty())
        compose.onNodeWithText(EnglishStrings.cancel).performClick()
        compose.onNodeWithText("Helper").performClick()
        eventuallyTrue("its transcript") { compose.waitForIdle(); opened == listOf("a-3") }
    }

    @Test
    fun `a subagent that waits for its own command is at work, and stopped afterwards instead of done`() {
        fun agents(first: String) = """"actions":{"stopTasks":"each"},"subagents":[{"id":"a-1","title":"Runner","agentName":"self","status":"$first"},""" +
            """{"id":"a-2","title":"Finisher","agentName":"self","status":"idle"}],"""
        session(SESSION, "Main", message(1), agents("active"))
        workstation.handle("POST /api/sessions/$SESSION/tasks-stop") {
            session(SESSION, "Main", message(1), agents("stopped"))
            workstation.json(200, """{"ok":true,"via":"terminal"}""")
        }
        openChat()
        awaitLoaded("message 1")
        compose.onNodeWithText(EnglishStrings.statusPillAgents(1)).assertExists()
        openSheet("/agents")
        awaitLoaded("Runner")
        compose.onNodeWithText("Finisher").assertDoesNotExist()
        compose.onNodeWithText(EnglishStrings.running, substring = true).assertExists()
        compose.onNodeWithText(EnglishStrings.pastSubagentsCount(1)).assertExists()
        compose.onNodeWithContentDescription("Stop Runner").performClick()
        awaitLoaded("Stop \"Runner\"?")
        compose.onNodeWithText(EnglishStrings.stop).performClick()
        awaitLoaded(EnglishStrings.noActiveSubagents)
        compose.onNodeWithText(EnglishStrings.pastSubagentsCount(2)).performClick()
        fun label(status: String) = "self · ${EnglishStrings.stepsCount(0)} · $status"
        awaitLoaded(label(EnglishStrings.stopped))
        compose.onNode(hasText("Runner") and hasText(label(EnglishStrings.stopped))).assertExists()
        compose.onNode(hasText("Finisher") and hasText(label(EnglishStrings.done))).assertExists()
    }

    @Test
    fun `everything can be stopped as long as a subagent waits for its own command`() {
        session(SESSION, "Main", message(1), """"actions":{"stopTasks":"all"},"subagents":[{"id":"a-1","title":"Runner","status":"active"}],""")
        openChat()
        awaitLoaded("message 1")
        openSheet("/agents")
        awaitLoaded(EnglishStrings.stopAll)
    }

    @Test
    fun `an agent of the phone only stops everything together, and says so`() {
        session(SESSION, "Main", message(1), work("all"))
        workstation.handle("POST /api/sessions/$SESSION/tasks-stop") {
            session(SESSION, "Main", message(1), """"actions":{"stopTasks":"all"},""")
            workstation.json(200, """{"ok":true,"via":"acp"}""")
        }
        openChat()
        awaitLoaded("message 1")
        openSheet("/agents")
        awaitLoaded(EnglishStrings.stopAllBody)
        compose.onNodeWithContentDescription("Stop Runner").assertDoesNotExist()
        compose.onNodeWithText(EnglishStrings.stopAll).performClick()
        awaitLoaded(EnglishStrings.stopAllTitle)
        compose.onNodeWithText(EnglishStrings.stop).performClick()
        awaitGone(EnglishStrings.stopAll)
        assertEquals(listOf("""{"kind":"all"}"""), stopBodies())
    }

    @Test
    fun `where nothing can be stopped, nothing offers it`() {
        session(SESSION, "Main", message(1), work("none"))
        openChat()
        awaitLoaded("message 1")
        openSheet("/tasks")
        awaitLoaded("Dev server")
        compose.onNodeWithText(EnglishStrings.stopAll).assertDoesNotExist()
        compose.onNodeWithText("Dev server").performClick()
        awaitLoaded("npm run dev")
        compose.onNodeWithText(EnglishStrings.stop).assertDoesNotExist()
        leaveDetails()
        compose.onNodeWithText(EnglishStrings.agents).performClick()
        awaitLoaded("Runner")
        compose.onNodeWithContentDescription("Stop Runner").assertDoesNotExist()
    }

    @Test
    fun `a parent that is gone is named, but leads nowhere`() {
        session(SESSION, "Main", message(1), """$actions"forkedFrom":{"id":"$fork","title":"","exists":false},""")
        val opened = mutableListOf<String>()
        openChat(opened)
        waitForText(EnglishStrings.forkedFrom(""))
        compose.onNodeWithText(EnglishStrings.forkedFrom("")).performClick()
        assertEquals(emptyList<String>(), opened)
    }

    @Test
    fun `a session is renamed from its title, its menu and the message box`() {
        session(SESSION, "Main", message(1), actions)
        workstation.handle("POST /api/sessions/$SESSION/rename") {
            val title = Regex(""""title":"([^"]*)"""").find(it.body.readUtf8())!!.groupValues[1]
            session(SESSION, title, message(1), actions)
            workstation.json(200, """{"ok":true,"title":"$title","scope":"grawd"}""")
        }
        openChat()
        waitForText("Main")
        val field = compose.onNodeWithContentDescription(EnglishStrings.sessionName)
        fun enter(title: String) {
            field.performTextReplacement(title)
            compose.onNode(hasText(EnglishStrings.rename) and hasClickAction()).performClick()
            compose.waitUntil(30_000) { compose.onAllNodesWithText(EnglishStrings.renameSession).fetchSemanticsNodes().isEmpty() }
            waitForText(title)
        }
        longPress("Main")
        field.assertTextEquals("Main")
        enter("First")
        assertEquals(EnglishStrings.renamedOnlyInGrawd, ShadowToast.getTextOfLatestToast())
        compose.onNodeWithContentDescription(EnglishStrings.moreOptions).performClick()
        compose.onNodeWithText(EnglishStrings.rename).performClick()
        enter("Second")

        val input = compose.onNode(hasSetTextAction())
        input.performTextInput("/rename")
        compose.onNodeWithContentDescription("Send").performClick()
        field.assertTextEquals("Second")
        enter("Third")
        input.performTextInput("/rename Fourth")
        compose.onNodeWithContentDescription("Send").performClick()
        waitForText("Fourth")
        input.assertTextContains(EnglishStrings.composerHint)
        assertEquals(4, workstation.count("POST /api/sessions/$SESSION/rename"))
        assertEquals(0, workstation.count("POST /api/sessions/$SESSION/prompt"))
    }

    @Test
    fun `a name from the message box that is refused can be corrected`() {
        session(SESSION, "Main", message(1), actions)
        workstation.reply(
            "POST /api/sessions/$SESSION/rename", """{"error":"There is unsent text in the terminal.","code":"terminal_draft"}""", status = 409,
        )
        openChat()
        waitForText("Main")
        compose.onNode(hasSetTextAction()).performTextInput("/rename Better")
        compose.onNodeWithContentDescription("Send").performClick()
        waitForText("There is unsent text in the terminal.")
        compose.onNodeWithContentDescription(EnglishStrings.sessionName).assertTextEquals("Better")
        assertEquals("Main", repo.activeChat.value?.title)
    }

    @Test
    fun `a search goes to the match, loads the chat back to there and points it out`() {
        val recent = (300..340).joinToString(",", transform = ::message)
        session(SESSION, "Main", recent, """$actions"hasEarlierMessages":true,""")
        workstation.reply(
            "GET /api/sessions/$SESSION/search",
            """{"matches":[{"messageId":"4","role":"assistant"},{"messageId":"301","role":"user"},{"messageId":"338","role":"assistant"}],"truncated":false}""",
        )
        workstation.handle("GET /api/sessions/$SESSION/earlier") { request ->
            val before = request.requestUrl!!.queryParameter("before")!!.toInt()
            val until = request.requestUrl!!.queryParameter("until")?.toInt() ?: (before - 5)
            // Too far for a single answer
            val from = maxOf(until, before - 200)
            workstation.json(
                200, """{"messages":[${(from until before).joinToString(",", transform = ::message)}],"hasEarlierMessages":true,"truncated":${from > until}}""",
            )
        }
        openChat()
        waitForText("message 340")
        compose.onNodeWithContentDescription(EnglishStrings.moreOptions).performClick()
        compose.onNodeWithText(EnglishStrings.searchInChat).performClick()
        compose.onNodeWithText("Main").assertDoesNotExist()
        compose.onNodeWithContentDescription("Send").assertDoesNotExist()
        compose.onNodeWithContentDescription(EnglishStrings.searchInChat).performTextInput("mes&age")
        waitForText("3/3")
        assertEquals("mes&age", workstation.requests.last { "/search" in it.path.orEmpty() }.requestUrl!!.queryParameter("q"))

        val pointedOut = SemanticsMatcher.expectValue(SemanticsProperties.Selected, true)
        compose.mainClock.autoAdvance = false
        fun step(description: String) {
            compose.onNodeWithContentDescription(description).performClick()
            compose.mainClock.advanceTimeByFrame()
        }
        step(EnglishStrings.olderMatch)
        eventuallyTrue("301") { compose.mainClock.advanceTimeByFrame(); runCatching { showsNow(pointedOut, "message 301") }.isSuccess }
        step(EnglishStrings.olderMatch)
        eventuallyTrue("4") { compose.mainClock.advanceTimeByFrame(); runCatching { showsNow(pointedOut, "message 4") }.isSuccess }
        val jumps = workstation.requests.mapNotNull { it.requestUrl?.takeIf { url -> url.queryParameter("until") != null } }
        assertTrue("$jumps", jumps.size >= 2 && jumps.all { it.queryParameter("until") == "4" })
        compose.mainClock.autoAdvance = true
        compose.mainClock.advanceTimeBy(3_000)
        compose.waitUntil(30_000) { compose.onAllNodes(pointedOut).fetchSemanticsNodes().isEmpty() }

        // New messages do not take the reader away, neither now nor after the search
        val order = (300..341).joinToString(",") { "\"$it\"" }
        workstation.send(
            """{"type":"session_delta","sessionId":"$SESSION","baseRev":1,"rev":2,"payload":{"rev":2,"upserts":[${message(341)}],"messageOrder":[$order]}}""",
        )
        eventuallyTrue("delta") { repo.activeChat.value?.rev == 2L }
        compose.onNodeWithContentDescription(EnglishStrings.closeSearch).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("message 4").assertIsDisplayed()
        compose.onNodeWithText("Main").assertIsDisplayed()
        compose.onNodeWithContentDescription("Send").assertIsDisplayed()
    }

    private fun showsNow(pointedOut: SemanticsMatcher, text: String) {
        compose.onNodeWithText(text).assertIsDisplayed()
        compose.onNode(pointedOut and (hasText(text) or hasAnyDescendant(hasText(text)))).assertExists()
    }

    private var isHomeVisible by mutableStateOf(true)
    private lateinit var backDispatcher: OnBackPressedDispatcher

    private var now: Instant = Instant.parse("2026-12-26T12:00:00Z")

    @Test
    fun `the ages in the list go on while it can be seen`() {
        showList("", """{"sessions":[{"id":"$SESSION","title":"Main","workspaceName":"grawd","updatedAt":"2026-12-26 11:59:30+00:00","isActive":true}]}""")
        waitForText("grawd · now")
        fun passMinutes(minutes: Long) {
            now += Duration.ofMinutes(minutes)
            compose.mainClock.advanceTimeBy(minutes * 60_000)
            compose.waitForIdle()
        }
        passMinutes(1)
        compose.onNodeWithText("grawd · 1m").assertExists()
        passMinutes(3)
        compose.onNodeWithText("grawd · 4m").assertExists()
        isHomeVisible = false
        compose.waitForIdle()
        passMinutes(5)
        compose.onNodeWithText("grawd · 4m").assertExists()
        isHomeVisible = true
        waitForText("grawd · 9m")
    }

    @Test
    fun `a session in which nothing has happened has no age`() {
        val never = """"updatedAt":"0001-01-01 00:00:00+00:00","isActive":true"""
        showList("", """{"sessions":[{"id":"$SESSION","title":"Main","workspaceName":"grawd",$never},{"id":"2","title":"Bare",$never}]}""")
        compose.onNodeWithText("grawd").assertExists()
        compose.onNodeWithText("grawd · ", substring = true).assertDoesNotExist()
        compose.onNode(hasText("Bare")).assert(SemanticsMatcher("has no second line") { it.config[SemanticsProperties.Text].size == 1 })
    }

    private fun showList(capabilities: String, sessions: String = """{"sessions":[{"id":"$SESSION","title":"Main","isActive":true}]}"""): MutableList<String> {
        workstation.reply("GET /api/status", """{"ok":true,"machineName":"test pc","endpoints":{"ordered":[]}$capabilities}""")
        workstation.reply("GET /api/sessions", sessions)
        repo.settings.setShowGrawd(false) // It has things of its own to do
        repo.connect()
        eventuallyTrue("list") { repo.sessions.value.isNotEmpty() && repo.connectionState.value is ConnectionState.Connected }
        val opened = mutableListOf<String>()
        compose.setContent {
            GrawdTheme(themeMode = ThemeMode.DARK, language = AppLanguage.ENGLISH) {
                backDispatcher = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
                SessionsScreen(repo, isVisible = isHomeVisible, onOpenSession = { opened += it.id }, onOpenCreatedSession = {}, onOpenSettings = {}, clock = { now })
            }
        }
        waitForText("Main")
        return opened
    }

    @Test
    fun `a long press on a session offers to rename or delete it`() {
        workstation.reply("POST /api/sessions/$SESSION/rename", """{"ok":true,"title":"Better","scope":"agy"}""")
        workstation.reply("DELETE /api/sessions/$SESSION", """{"ok":true}""")
        val opened = showList(""","capabilities":["rename"]""")
        eventuallyTrue("capabilities") { "rename" in repo.capabilities.value }
        longPress("Main")
        compose.onNodeWithText(EnglishStrings.deleteSessionTitle).assertDoesNotExist()
        workstation.reply("GET /api/sessions", """{"sessions":[{"id":"$SESSION","title":"Better","isActive":true}]}""")
        compose.onNodeWithText(EnglishStrings.rename).performClick()
        compose.onNodeWithContentDescription(EnglishStrings.sessionName).performTextReplacement("Better")
        compose.onNode(hasText(EnglishStrings.rename) and hasClickAction()).performClick()
        compose.waitUntil(30_000) { compose.onAllNodesWithText(EnglishStrings.renameSession).fetchSemanticsNodes().isEmpty() }
        waitForText("Better")

        longPress("Better")
        compose.onNodeWithText(EnglishStrings.delete).performClick()
        compose.onNodeWithText(EnglishStrings.deleteSessionTitle).assertIsDisplayed()
        assertEquals("only after it is confirmed", 0, workstation.count("DELETE /api/sessions/$SESSION"))
        compose.onNodeWithText(EnglishStrings.delete).performClick()
        eventuallyTrue("deletion") { workstation.count("DELETE /api/sessions/$SESSION") == 1 }
        assertEquals(emptyList<String>(), opened)
    }

    @Test
    fun `Back closes the search instead of the app, but only where the search can be seen`() {
        showList("")
        assertFalse("without a search, Back leaves", compose.runOnIdle { backDispatcher.hasEnabledCallbacks() })
        compose.onNodeWithContentDescription(EnglishStrings.searchSessions).performClick()
        val field = hasSetTextAction() and hasAnySibling(hasText(EnglishStrings.searchPlaceholder))
        compose.onNode(field).performTextInput("main")
        waitForText(EnglishStrings.resultsCount("1"))
        compose.waitUntil(30_000) { workstation.requests.any { it.requestUrl?.queryParameter("q") == "main" } }

        isHomeVisible = false // Behind a chat, which has a Back of its own
        assertFalse(compose.runOnIdle { backDispatcher.hasEnabledCallbacks() })
        isHomeVisible = true
        compose.runOnIdle { backDispatcher.onBackPressed() }
        awaitShown(EnglishStrings.resultsCount("1"), false)
        waitForText(EnglishStrings.activeSessions)
        assertFalse(compose.runOnIdle { backDispatcher.hasEnabledCallbacks() })
        compose.waitUntil(30_000) { workstation.requests.last { it.path.orEmpty().startsWith("/api/sessions?") }.requestUrl!!.queryParameter("q") == null }
        compose.onNodeWithContentDescription(EnglishStrings.searchSessions).performClick()
        compose.onNodeWithText(EnglishStrings.searchPlaceholder).assertExists()
    }

    private fun sessions(count: Int, counts: String = "") =
        (1..count).joinToString(",", """{"sessions":[""", "]$counts}") { """{"id":"$it","title":"${if (it == 1) "Main" else "s$it"}","isActive":${it == 1}}""" }

    private fun choose(filter: String) {
        compose.onNodeWithContentDescription(EnglishStrings.viewOptions).performClick()
        compose.onNodeWithText(filter).performClick()
    }

    @Test
    fun `the number of sessions is that of the workstation, not of the list`() {
        showList("", sessions(80, ""","counts":{"all":214,"active":1}"""))
        compose.onNodeWithText("213").assertIsDisplayed()
        choose(EnglishStrings.allSessionsFilter)
        compose.onNodeWithText("All sessions (214)").assertIsDisplayed()
        choose(EnglishStrings.archivedFilter)
        compose.onNodeWithText("Archived sessions (213)").assertIsDisplayed()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(EnglishStrings.olderSessionsNotListed))

        // A new session pushes one out of the list, and still adds to the number
        workstation.reply("GET /api/sessions", sessions(80, ""","counts":{"all":215,"active":2}"""))
        repo.refreshSessions()
        eventuallyTrue("counts") { repo.sessionCounts.value?.all == 215 }
        choose(EnglishStrings.allSessionsFilter)
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        waitForText("All sessions (215)")

        workstation.reply("DELETE /api/sessions/80", """{"ok":true}""")
        workstation.handle("GET /api/sessions") { workstation.json(500, "{}") }
        repo.deleteSession("80")
        waitForText("All sessions (214)")
    }

    @Test
    fun `an older workstation leaves open how many sessions there are`() {
        showList("", sessions(80))
        compose.onNodeWithText("79+").assertIsDisplayed()
        choose(EnglishStrings.allSessionsFilter)
        compose.onNodeWithText("All sessions (80+)").assertIsDisplayed()
        workstation.reply("GET /api/sessions", sessions(12))
        repo.refreshSessions()
        waitForText("All sessions (12)")
        compose.onNodeWithText(EnglishStrings.olderSessionsNotListed).assertDoesNotExist()
    }

    @Test
    fun `folders used since the phone has connected are offered`() {
        fun folders(vararg names: String) = workstation.reply(
            "GET /api/workspaces", """{"workspaces":[${names.joinToString(",") { """{"path":"/w/$it","name":"$it"}""" }}]}""",
        )
        folders("old")
        showList("")
        eventuallyTrue("folders") { repo.workspaces.value.size == 1 }
        folders("fresh", "old")
        compose.onNodeWithContentDescription(EnglishStrings.workspaceAndOptions).performClick()
        waitForText("fresh")
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss)).performSemanticsAction(SemanticsActions.Dismiss)
        compose.waitUntil(30_000) { compose.onAllNodesWithText("fresh").fetchSemanticsNodes().isEmpty() }

        folders("pulled", "old")
        compose.onNode(hasScrollToIndexAction()).performTouchInput { swipeDown() }
        compose.waitUntil(30_000) { repo.workspaces.value.firstOrNull()?.name == "pulled" }

        folders("newest", "old")
        compose.onNode(hasSetTextAction()).performTextInput("hi")
        compose.onNode(hasText("old") and hasClickAction()).performClick() // The folder, above the message box
        waitForText(EnglishStrings.chooseFolder)
        waitForText("newest")
    }

    @Test
    fun `with an older workstation a session can only be deleted`() {
        showList("")
        longPress("Main")
        compose.onNodeWithText(EnglishStrings.delete).assertIsDisplayed()
        compose.onNodeWithText(EnglishStrings.rename).assertDoesNotExist()
    }
}
