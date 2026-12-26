package com.tunjayoff.grawd.ui

import android.app.Application
import android.content.ComponentName
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tunjayoff.grawd.FakeGitHub
import com.tunjayoff.grawd.FakeKeystore
import com.tunjayoff.grawd.data.AppLanguage
import com.tunjayoff.grawd.data.ConnectionState
import com.tunjayoff.grawd.data.FakeWorkstation
import com.tunjayoff.grawd.data.GrawdRepository
import com.tunjayoff.grawd.data.ThemeMode
import com.tunjayoff.grawd.data.eventually
import com.tunjayoff.grawd.data.eventuallyTrue
import com.tunjayoff.grawd.ui.screens.ChatScreen
import com.tunjayoff.grawd.ui.screens.PairingScreen
import com.tunjayoff.grawd.ui.screens.SessionsScreen
import com.tunjayoff.grawd.ui.screens.SettingsScreen
import com.tunjayoff.grawd.ui.theme.EnglishStrings
import com.tunjayoff.grawd.ui.theme.GrawdTheme
import com.tunjayoff.grawd.ui.theme.TurkishStrings
import java.util.concurrent.CountDownLatch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowBuild
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast

private const val SESSION = "3f2504e0-4f89-11d3-9a0c-0305e82c3301"
private const val EARLIER = "/api/sessions/$SESSION/earlier"
private const val GIT = """"git":{"isRepo":true,"branch":"main","dirty":true,"changedCount":1,"files":[{"status":"?","path":"new.txt"}]}"""

/** What the screens show while something loads, after it failed, and when there is little room. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, qualifiers = "w360dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE) // Real text sizes
class ScreenStatesTest {
    private val compose = createComposeRule()
    private val s = EnglishStrings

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
    private val releases = FakeGitHub().checker(ApplicationProvider.getApplicationContext())

    @Before
    fun setUp() {
        FakeKeystore.install()
        repo = GrawdRepository(ApplicationProvider.getApplicationContext())
        repo.isForeground = true
        repo.settings.setShowGrawd(false) // It never stops moving
    }

    @After
    fun tearDown() {
        repo.unpair()
        workstation.close()
    }

    private fun connect() {
        repo.settings.savePairing(workstation.pairing)
        repo.connect()
        eventuallyTrue("connection") { repo.connectionState.value is ConnectionState.Connected }
    }

    private fun show(language: AppLanguage = AppLanguage.ENGLISH, content: @Composable () -> Unit) = compose.setContent {
        GrawdTheme(themeMode = ThemeMode.DARK, language = language, content = content)
    }

    private fun message(i: Int) = """{"id":"$i","role":"${if (i % 2 == 0) "assistant" else "user"}","text":"message $i"}"""

    private fun showChat(live: String = "", extra: String = "", messages: Int = 2, language: AppLanguage = AppLanguage.ENGLISH) {
        workstation.reply(
            "GET /api/sessions/$SESSION",
            """{"rev":1,"meta":{"id":"$SESSION","title":"t","cwd":"/w","isActive":true},"live":{$live},$extra""" +
                """"messages":[${(1..messages).joinToString(",", transform = ::message)}]}""",
        )
        connect()
        repo.openSession(SESSION)
        eventuallyTrue("session") { repo.activeChat.value?.isLoading == false }
        show(language) { ChatScreen(repo, onBack = {}) }
        waitForText("message $messages")
    }

    private fun showHome(language: AppLanguage = AppLanguage.ENGLISH) =
        show(language) { SessionsScreen(repo, onOpenSession = {}, onOpenCreatedSession = {}, onOpenSettings = {}) }

    private fun waitForText(text: String) =
        compose.waitUntil(30_000) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    private fun waitForDescription(text: String) =
        compose.waitUntil(30_000) { compose.onAllNodesWithContentDescription(text).fetchSemanticsNodes().isNotEmpty() }

    // ---- Chat -------------------------------------------------------------------------------

    @Test
    fun `what is being read stays in place when a long session loses its oldest messages`() {
        showChat(messages = 40)
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(20)
        val before = compose.onNodeWithText("message 22").getUnclippedBoundsInRoot().top
        val order = (4..42).joinToString(",") { "\"$it\"" }
        workstation.send(
            """{"type":"session_delta","sessionId":"$SESSION","baseRev":1,"rev":2,"payload":{"rev":2,""" +
                """"upserts":[${message(41)},${message(42)}],"removedIds":["1","2","3"],"messageOrder":[$order]}}""",
        )
        eventuallyTrue("delta") { repo.activeChat.value?.rev == 2L }
        compose.waitForIdle()
        assertEquals(before, compose.onNodeWithText("message 22").getUnclippedBoundsInRoot().top)
    }

    @Test
    fun `messages without a usable id do not break the list`() {
        val twice = """{"id":"","role":"user","text":"same"}"""
        showChat(extra = "") // Renders normally first; the duplicates arrive while the list is on screen
        workstation.send("""{"type":"transcript_updated","sessionId":"$SESSION","rev":2,"messages":[$twice,$twice]}""")
        compose.waitUntil(30_000) { compose.onAllNodesWithText("same").fetchSemanticsNodes().size == 2 }
    }

    @Test
    fun `an answer that could not be sent is still there`() {
        val question = """{"requestId":"q1","sessionId":"$SESSION","questions":[{"key":"a","question":"Which?","options":["x"]}]}"""
        val answered = CountDownLatch(1)
        workstation.handle("POST /api/sessions/$SESSION/question-answer") {
            answered.await()
            workstation.json(409, """{"error":"not confirmed"}""")
        }
        showChat(live = """"pendingQuestion":$question""")
        compose.onNodeWithText(s.otherOption).performClick()
        compose.onNode(hasSetTextAction()).performTextInput("my own answer")
        compose.onNodeWithText(s.submit).performClick()
        eventuallyTrue("locked") { "q1" in repo.answeringQuestionIds.value }
        compose.onNodeWithText(s.submit).assertIsNotEnabled()
        compose.onNodeWithText(s.skip).assertIsNotEnabled()
        answered.countDown()
        waitForText("not confirmed")
        compose.onNodeWithText("my own answer").assertIsDisplayed()
        eventuallyTrue("unlocked") { repo.answeringQuestionIds.value.isEmpty() }
        compose.onNodeWithText(s.submit).performClick()
        eventuallyTrue("second try") { workstation.count("POST /api/sessions/$SESSION/question-answer") == 2 }
    }

    @Test
    fun `the git sheet tells loading, failure and changes without a diff apart`() {
        val loaded = CountDownLatch(1)
        workstation.handle("GET /api/sessions/$SESSION/git") {
            loaded.await()
            workstation.json(404, """{"error":"git is gone"}""")
        }
        showChat(extra = "$GIT,")
        compose.onNodeWithContentDescription(s.moreOptions).performClick()
        compose.onNodeWithText(s.gitDiff, substring = true).performClick()
        waitForDescription(s.loading)
        compose.onNodeWithText(s.untrackedOrBinaryOnly).assertDoesNotExist()

        loaded.countDown()
        waitForText("git is gone")
        compose.onNodeWithText(s.untrackedOrBinaryOnly).assertDoesNotExist()

        workstation.reply("GET /api/sessions/$SESSION/git", "{${GIT.removePrefix("\"git\":{")}")
        compose.onNodeWithText("git is gone", substring = true).performClick()
        waitForText(s.untrackedOrBinaryOnly)
    }

    @Test
    fun `a chat without a title yet says so in the language of the app`() {
        val loaded = CountDownLatch(1)
        workstation.handle("GET /api/sessions/$SESSION") {
            loaded.await()
            workstation.json(404, "{}")
        }
        connect()
        repo.openSession(SESSION)
        show(AppLanguage.TURKISH) { ChatScreen(repo, onBack = {}) }
        waitForText(TurkishStrings.loading)
        loaded.countDown()
    }

    @Test
    fun `the buttons of a chat are described in the language of the app`() {
        showChat(language = AppLanguage.TURKISH)
        val t = TurkishStrings
        for (label in listOf(t.send, t.attachImage, t.executionMode, t.voiceInput, t.contextWindow)) {
            compose.onNodeWithContentDescription(label).assertExists()
        }
    }

    @Test
    fun `a phone without voice input says so`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        showChat()
        shadowOf(app).checkActivities(true)
        compose.onNodeWithContentDescription(s.voiceInput).performClick()
        assertEquals(s.noSpeechApp, ShadowToast.getTextOfLatestToast())
    }

    // ---- Home -------------------------------------------------------------------------------

    @Test
    fun `home says so when the phone has no voice input`() {
        showHome()
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).checkActivities(true)
        compose.onNodeWithContentDescription(s.voiceInput).performClick()
        compose.onNodeWithText(s.noSpeechApp).assertIsDisplayed()
    }

    @Test
    fun `a long model name leaves the start button its room`() {
        workstation.reply(
            "GET /api/status",
            """{"ok":true,"machineName":"pc","models":[{"modelId":"a","name":"Claude Sonnet 5.5 (Medium) with a long name"}]}""",
        )
        connect()
        showHome()
        compose.onNode(hasSetTextAction()).performTextInput("hi")
        compose.onNodeWithContentDescription(s.startSession).assertWidthIsEqualTo(38.dp)
    }

    @Test
    @Config(qualifiers = "w800dp-h360dp-land")
    fun `on its side a phone shows the approval instead of a squeezed composer`() {
        showChat()
        compose.onNodeWithContentDescription(s.send).assertIsDisplayed()
        fun event(type: String, rest: String) = workstation.send("""{"type":"$type","sessionId":"$SESSION",$rest}""")
        event("permission_request", """"permission":{"requestId":"p","sessionId":"$SESSION","title":"rm","options":[{"optionId":"y","name":"Allow it"}]}""")
        waitForText(s.allow)
        compose.onNodeWithText(s.allow).assertIsDisplayed()
        compose.onNodeWithContentDescription(s.send).assertDoesNotExist()
        event("permission_resolved", """"requestId":"p"""")
        waitForDescription(s.send)
    }

    @Test
    fun `staying connected asks Android to spare the app while the phone sleeps`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        connect()
        show { SettingsScreen(repo, releases, onBack = {}, onOpenReleaseNotes = {}, onToggleKeepAlive = {}) }
        compose.onNodeWithText(s.notifications).performClick()
        waitForText(s.backgroundLinkTitle)
        compose.onNodeWithText(s.sleepHint).assertDoesNotExist()
        compose.onNodeWithText(s.backgroundLinkTitle).performClick()
        waitForText(s.sleepHint)
        assertTrue(repo.settings.backgroundLink.value)
        val asked = shadowOf(app).nextStartedActivity
        assertEquals(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, asked.action)
        assertEquals("package:${app.packageName}", asked.dataString)
    }

    @Test
    fun `on a Xiaomi phone staying connected points to its autostart setting`() {
        ShadowBuild.setManufacturer("Xiaomi")
        val app = ApplicationProvider.getApplicationContext<Application>()
        connect()
        show { SettingsScreen(repo, releases, onBack = {}, onOpenReleaseNotes = {}, onToggleKeepAlive = {}) }
        compose.onNodeWithText(s.notifications).performClick()
        waitForText(s.backgroundLinkTitle)
        compose.onNodeWithText(s.autostartHint).assertDoesNotExist()
        compose.onNodeWithText(s.backgroundLinkTitle).performClick()
        waitForText(s.autostartHint)
        shadowOf(app).clearNextStartedActivities()
        compose.onNodeWithText(s.autostartHint).performClick()
        assertEquals("miui.intent.action.OP_AUTO_START", shadowOf(app).nextStartedActivity.action)
    }

    @Test
    fun `a workstation that cannot send earlier messages is not asked again`() {
        showChat(extra = """"hasEarlierMessages":true,""")
        waitForText(s.earlierMessagesOnPc)
        assertEquals(1, workstation.count("GET $EARLIER"))
    }

    @Test
    fun `scrolling to the top loads what came before and keeps the place`() {
        fun page(ids: IntRange, more: Boolean) =
            """{"messages":[${ids.joinToString(",") { message(it).replace("message $it", "older $it") }}],"hasEarlierMessages":$more}"""
        val isMeasured = CountDownLatch(1)
        workstation.handle("GET $EARLIER") { request ->
            isMeasured.await()
            val before = request.requestUrl!!.queryParameter("before")
            workstation.json(200, if (before == "1") page(-30..0, more = true) else page(-31..-31, more = false))
        }
        showChat(extra = """"hasEarlierMessages":true,""", messages = 40)
        compose.waitForIdle()
        assertEquals("not before it is needed", 0, workstation.count("GET $EARLIER"))

        val list = compose.onNode(hasScrollToIndexAction())
        list.performScrollToIndex(0)
        val before = compose.onNodeWithText("message 1").getUnclippedBoundsInRoot().top
        isMeasured.countDown()
        eventuallyTrue("page") { repo.activeChat.value!!.earlier.messages.size == 31 }
        compose.waitForIdle()
        assertEquals(before.value, compose.onNodeWithText("message 1").getUnclippedBoundsInRoot().top.value, 1f)
        assertEquals("one page at a time", 1, workstation.count("GET $EARLIER"))

        list.performScrollToIndex(0)
        eventuallyTrue("beginning") { !repo.activeChat.value!!.hasMoreEarlier }
        compose.waitForIdle()
        compose.onNodeWithText("older -30").assertIsDisplayed()
        list.performScrollToIndex(0)
        compose.onNodeWithText("older -31").assertIsDisplayed()
        assertEquals(2, workstation.count("GET $EARLIER"))
    }

    @Test
    fun `the task of an agent that has only used tools since is shown without scrolling`() {
        fun call(i: Int) = """{"id":"$i","role":"assistant","toolCalls":[{"id":"c$i","name":"run_command","kind":"execute","status":"completed"}]}"""
        workstation.reply(
            "GET $EARLIER",
            """{"messages":[{"id":"0","role":"user","text":"the task"},${call(1)},${call(2)}],"hasEarlierMessages":false}""",
        )
        workstation.reply(
            "GET /api/sessions/$SESSION",
            """{"rev":1,"meta":{"id":"$SESSION","title":"t","cwd":"/w","isActive":true},"live":{"running":true},""" +
                """"hasEarlierMessages":true,"messages":[${call(3)},${call(4)}]}""",
        )
        connect()
        repo.openSession(SESSION)
        show { ChatScreen(repo, onBack = {}) }
        waitForText("the task")
        compose.onNodeWithText("the task").assertIsDisplayed()
        compose.onNodeWithText("4", substring = true).assertIsDisplayed() // One row for all four commands
    }

    @Test
    fun `earlier messages that could not be loaded can be asked for again`() {
        workstation.reply("GET $EARLIER", """{"error":"busy"}""", status = 503)
        showChat(extra = """"hasEarlierMessages":true,""")
        waitForText(s.earlierMessagesFailed)
        workstation.reply("GET $EARLIER", """{"messages":[${message(0)}],"hasEarlierMessages":false}""")
        compose.onNodeWithText(s.earlierMessagesFailed, substring = true).performClick()
        waitForText("message 0")
        compose.onNodeWithText(s.earlierMessagesFailed, substring = true).assertDoesNotExist()
    }

    @Test
    fun `a new session never starts with the model or folder of another workstation`() {
        fun offers(target: FakeWorkstation, model: String, folder: String) {
            target.reply("GET /api/status", """{"ok":true,"machineName":"pc","models":[{"modelId":"$model","name":"$model"}]}""")
            target.reply("GET /api/workspaces", """{"workspaces":[{"path":"$folder","name":"${folder.drop(1)}"}]}""")
        }
        offers(workstation, "model-a", "/first")
        connect()
        showHome()
        compose.onNode(hasSetTextAction()).performTextInput("hi")
        waitForText("model-a")
        waitForText("first")
        offers(workstation, "model-b", "/first") // An update of agy
        repo.refreshStatus()
        waitForText("model-b")

        FakeWorkstation().use { other ->
            offers(other, "model-c", "/second")
            other.reply("POST /api/sessions", """{"error":"enough"}""", status = 500)
            repo.proposePairing(other.link)
            repo.confirmProposedPairing()
            waitForText("model-c")
            waitForText("second")
            compose.onNodeWithContentDescription(s.startSession).performClick()
            val request = eventually("request") { other.requests.firstOrNull { it.method == "POST" } }
            val body = request.body.readUtf8()
            assertTrue(body, "model-c" in body && "/second" in body)
        }
    }

    private fun folder(path: String, vararg entries: String) =
        """{"home":"/h","current":"$path","entries":[${entries.joinToString(",") { """{"name":"$it","path":"$path/$it"}""" }}]}"""

    @Test
    fun `a folder that is not a recent one is shown first and selected`() {
        val recent = (1..10).joinToString(",") { """{"path":"/h/recent$it","name":"recent$it"}""" }
        workstation.reply("GET /api/workspaces", """{"workspaces":[$recent]}""")
        workstation.handle("GET /api/fs") { request ->
            val path = request.path!!
            val shown = when {
                "recent10" in path -> folder("/h/recent10")
                "fresh" in path -> folder("/h/fresh", "recent10")
                else -> folder("/h", "fresh")
            }
            workstation.json(200, shown)
        }
        connect()
        eventuallyTrue("workspaces") { repo.workspaces.value.size == 10 }
        showHome()
        compose.onNodeWithContentDescription(s.workspaceAndOptions).performClick()
        compose.onNodeWithText("recent1").assertIsSelected()

        fun choose(name: String) {
            compose.onNodeWithText(s.browsePc).performScrollTo().performClick()
            waitForText(name)
            compose.onNodeWithText(name).performClick()
            waitForText(s.useFolder(name))
            compose.onNodeWithText(s.useFolder(name)).performScrollTo().performClick()
            waitForText(s.newSession)
            compose.onNodeWithText(name).assertIsDisplayed().assertIsSelected()
            val first = compose.onNodeWithText("recent2").getUnclippedBoundsInRoot().top
            assertTrue(compose.onNodeWithText(name).getUnclippedBoundsInRoot().top < first)
        }
        choose("fresh")
        choose("recent10") // A recent one, but beyond those that are listed
        compose.onNodeWithText("recent2").performClick()
        compose.onNodeWithText("recent2").assertIsSelected()
        compose.onNodeWithText("recent10").assertExists()
    }

    @Test
    fun `the folder browser shows why it is empty and can be asked again`() {
        workstation.reply("GET /api/fs", """{"error":"no folders today"}""", status = 404)
        connect()
        showHome()
        compose.onNodeWithContentDescription(s.workspaceAndOptions).performClick()
        compose.onNodeWithText(s.browsePc).performClick()
        waitForText("no folders today")

        workstation.handle("GET /api/fs") { request ->
            if ("locked" in request.path!!) workstation.json(403, """{"error":"keep out"}""")
            else workstation.json(200, folder("/h", "locked"))
        }
        compose.onNodeWithText(s.tapToRetry).performClick()
        waitForText("locked")
        compose.onNodeWithText("no folders today").assertDoesNotExist()
        compose.onNodeWithText("locked").performClick()
        waitForText("keep out")
        compose.onNodeWithText("locked").assertExists()
    }

    // ---- Little room ------------------------------------------------------------------------

    @Test
    @Config(qualifiers = "w640dp-h360dp")
    fun `the last quota can be reached in landscape`() {
        val items = (1..5).joinToString(",") { """{"group":"Group $it","window":"Daily","remainingPercent":50}""" }
        workstation.reply("GET /api/status", """{"ok":true,"machineName":"pc","usage":{"items":[$items]}}""")
        connect()
        show { SettingsScreen(repo, releases, onBack = {}, onOpenReleaseNotes = {}, onToggleKeepAlive = {}) }
        compose.onNodeWithText(s.usage).performScrollTo().performClick()
        compose.onNodeWithText("Group 5", substring = true).performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp")
    fun `a pairing can be saved in landscape`() {
        connect()
        show { SettingsScreen(repo, releases, onBack = {}, onOpenReleaseNotes = {}, onToggleKeepAlive = {}) }
        compose.onAllNodesWithText(s.workstation).onFirst().performScrollTo().performClick()
        compose.onNodeWithText(s.edit).performScrollTo().performClick()
        compose.onNodeWithText(s.saveAndReconnect).performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp")
    fun `every execution mode of a chat can be reached in landscape`() {
        showChat()
        compose.onNodeWithContentDescription(s.executionMode).performClick()
        compose.onNodeWithText(s.modeName("plan", "")).performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp")
    fun `a new session can be set up in landscape`() {
        connect()
        showHome()
        compose.onNode(hasSetTextAction()).performTextInput("hi")
        compose.onNodeWithText(s.modeName("auto", "")).performClick()
        compose.onNodeWithText(s.modeName("plan", "")).performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription(s.moreOptions).performClick()
        compose.onNodeWithText("“hi”").assertExists()
        compose.onNodeWithText(s.startSession).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `everything about a new session is chosen on one sheet`() {
        val models = listOf("Neon (Low)", "Neon (High)", "Solo").joinToString(",") { """{"modelId":"$it","name":"$it"}""" }
        workstation.reply("GET /api/status", """{"ok":true,"machineName":"pc","models":[$models]}""")
        workstation.reply("GET /api/workspaces", """{"workspaces":[{"path":"/home/me/app","name":"app"},{"path":"/home/me/web","name":"web"}]}""")
        workstation.reply("POST /api/sessions", """{"error":"enough"}""", status = 500)
        connect()
        showHome()
        compose.onNodeWithContentDescription(s.workspaceAndOptions).performClick()
        waitForText("~/app")
        compose.onNodeWithText("web").performClick().assertIsSelected()

        compose.onNodeWithText("Neon", substring = true).performScrollTo().performClick()
        waitForText("Solo")
        compose.onNodeWithText("Solo").performClick() // It has no efforts to choose from, so this leads back
        waitForText(s.modelAndMode)
        compose.onNodeWithText(s.modeName("auto", "")).performScrollTo().performClick()
        waitForText(s.modeName("plan", ""))
        compose.onNodeWithText(s.modeName("plan", "")).performScrollTo().performClick()
        waitForText(s.modelAndMode)
        compose.onNodeWithText(s.modeName("plan", "")).assertExists()

        compose.onNodeWithText(s.openSession).performScrollTo().performClick()
        val body = eventually("request") { workstation.requests.firstOrNull { it.method == "POST" } }.body.readUtf8()
        assertTrue(body, listOf("/home/me/web", "Solo", "plan").all { it in body })
    }

    @Test
    fun `a model is only set once the finger has come to rest`() {
        val models = listOf("Low", "Medium", "High").joinToString(",") { """{"modelId":"m-$it","name":"Neon ($it)"}""" }
        workstation.reply("GET /api/status", """{"ok":true,"machineName":"pc","models":[$models]}""")
        workstation.reply("POST /api/sessions/$SESSION/config", """{"state":{"currentModelId":"m-High","currentModeId":"plan"}}""")
        showChat(live = """"currentModelId":"m-Low","currentModeId":"auto"""")
        eventuallyTrue("models") { repo.models.value.size == 3 }
        compose.onNodeWithText("Neon", substring = true).performClick()
        waitForText(s.model)
        compose.onAllNodesWithText("Neon").onLast().performClick()
        for (effort in listOf("Medium", "High")) compose.onNodeWithText(s.effortLabel(effort)).performClick()
        val sent = { workstation.requests.filter { it.path!!.endsWith("/config") } }
        eventuallyTrue("change") { compose.mainClock.advanceTimeBy(100); sent().isNotEmpty() }
        assertEquals(1, sent().size)
        assertTrue("m-High" in sent().single().body.readUtf8())
    }

    // ---- Pairing ----------------------------------------------------------------------------

    @Test
    fun `a wrong link is reported next to its field`() {
        show { PairingScreen(repo) }
        compose.onAllNodes(hasSetTextAction()).onFirst().performTextInput("nonsense")
        compose.onNodeWithText(s.connectWithLink).performClick()
        val error = compose.onNodeWithText(s.invalidPairingUri).getUnclippedBoundsInRoot()
        assertTrue(error.bottom <= compose.onNodeWithText(s.connectWithLink).getUnclippedBoundsInRoot().top)
        compose.onNodeWithText(s.saveAndConnect).performScrollTo().performClick()
        compose.onNodeWithText(s.enterEndpointAndToken).assertExists()
    }
}
