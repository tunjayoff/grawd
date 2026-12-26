package com.tunjayoff.grawd.ui.components

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tunjayoff.grawd.FakeKeystore
import com.tunjayoff.grawd.data.AppLanguage
import com.tunjayoff.grawd.data.FakeWorkstation
import com.tunjayoff.grawd.data.GrawdRepository
import com.tunjayoff.grawd.data.ThemeMode
import com.tunjayoff.grawd.ui.theme.EnglishStrings
import com.tunjayoff.grawd.ui.theme.GrawdTheme
import com.tunjayoff.grawd.ui.theme.TurkishStrings
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class FilePreviewSheetTest {
    // With the default dispatcher, what waits for the network goes on in its thread, and a change of state can get lost
    @OptIn(ExperimentalTestApi::class)
    private val compose = createComposeRule(StandardTestDispatcher())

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
    private var dismissed by mutableIntStateOf(0)
    private var opened by mutableStateOf("file:///w/out")

    private fun entry(path: String, size: Long = 0, ext: String = "", kind: String = "directory") =
        """{"name":"${path.substringAfterLast('/')}","path":"$path","isDirectory":${kind == "directory"},"size":$size,"ext":"$ext","kind":"$kind"}"""

    private fun folder(name: String, vararg entries: String, truncated: Boolean = false) =
        """{"name":"$name","kind":"directory","mimeType":"inode/directory","entries":[${entries.joinToString(",")}],"truncated":$truncated}"""

    private val metas = mutableMapOf(
        "file:///w/out" to folder(
            "out", entry("/w/out/sub"), entry("/w/out/none"),
            entry("/w/out/song.wav", 2048, ".wav", "audio"), entry("/w/out/LICENSE", 12, "", "other"),
        ),
        "/w/out/sub" to folder("sub", entry("/w/out/sub/main.rs", 12, ".rs", "text")),
        "/w/out/none" to folder("none"),
        "/w/out/sub/main.rs" to """{"name":"main.rs","ext":".rs","size":12,"kind":"text"}""",
        "/w/out/LICENSE" to """{"name":"LICENSE","size":12,"kind":"other"}""",
        "/w/many" to folder("many", *Array(250) { entry("/w/many/$it.txt", 1, ".txt", "text") }, truncated = true),
        "/w/many/200.txt" to """{"name":"200.txt","ext":".txt","size":1,"kind":"text"}""",
        // From a workstation that knows no folders
        "/w/old.bin" to """{"name":"old.bin","ext":".bin","size":3,"kind":"other"}""",
    )

    @Before
    fun setUp() {
        FakeKeystore.install()
        repo = GrawdRepository(ApplicationProvider.getApplicationContext())
        workstation.handle("GET /api/file-meta") { request ->
            metas[request.requestUrl!!.queryParameter("path")]?.let { workstation.json(200, it) } ?: workstation.json(404, """{"error":"File not found"}""")
        }
        workstation.handle("GET /api/file") { MockResponse().setBody("fn main() {}") }
        runBlocking { repo.api.discoverBestEndpoint(workstation.pairing) }
    }

    @After
    fun tearDown() = workstation.close()

    private fun show(path: String = opened, language: AppLanguage = AppLanguage.ENGLISH) {
        opened = path
        compose.setContent {
            GrawdTheme(themeMode = ThemeMode.DARK, language = language) {
                if (dismissed == 0) FilePreviewSheet(repo, opened, cwd = "/w", onDismiss = { dismissed++ })
            }
        }
    }

    private fun waitForText(text: String) =
        compose.waitUntil(30_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun pressBack() {
        compose.runOnIdle { (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    private fun assertBackButton(exists: Boolean) =
        compose.onAllNodesWithContentDescription(EnglishStrings.back).assertCountEquals(if (exists) 1 else 0)

    @Test
    fun `a folder shows what is in it`() {
        show()
        waitForText("sub")
        compose.onNodeWithText("out").assertExists()
        compose.onNodeWithText("4 items").assertExists()
        compose.onNodeWithText("2.0 KB · WAV").assertExists()
        compose.onNodeWithText("12 B · other").assertExists()
        compose.onAllNodesWithContentDescription(EnglishStrings.folder).assertCountEquals(2)
        assertBackButton(exists = false)
        assertEquals("a folder has no content to load", 0, workstation.count("GET /api/file"))
    }

    @Test
    fun `folders and files open in the same sheet, and Back leads up before it closes`() {
        show()
        waitForText("sub")
        compose.onNodeWithText("sub").performClick()
        waitForText("main.rs")
        compose.onNodeWithText("1 item").assertExists()
        compose.onNodeWithText("song.wav").assertDoesNotExist()
        assertBackButton(exists = true)

        compose.onNodeWithText("main.rs").performClick()
        waitForText("fn main() {}")
        compose.onNodeWithText("12 B · RS").assertExists()

        pressBack()
        waitForText("1 item")
        compose.onNodeWithText("fn main() {}").assertDoesNotExist()
        compose.onNodeWithContentDescription(EnglishStrings.back).performClick()
        waitForText("4 items")
        assertBackButton(exists = false)
        assertEquals(0, dismissed)
        pressBack()
        compose.waitUntil(30_000) { dismissed == 1 }
    }

    @Test
    fun `another link starts from the beginning`() {
        show()
        waitForText("sub")
        compose.onNodeWithText("sub").performClick()
        waitForText("main.rs")
        opened = "/w/out/none"
        waitForText(EnglishStrings.emptyFolder)
        compose.onNodeWithText("0 items").assertExists()
        assertBackButton(exists = false)
    }

    @Test
    fun `a folder that was cut says so, and keeps its place`() {
        show("/w/many")
        waitForText("250+ items")
        val list = compose.onNode(hasScrollToIndexAction())
        list.performScrollToIndex(250)
        waitForText("Only the first 250 items are shown")
        list.performScrollToIndex(200)
        waitForText("200.txt")
        compose.onNodeWithText("200.txt").performClick()
        waitForText("fn main() {}")
        pressBack()
        waitForText("200.txt")
        compose.onNodeWithText("0.txt").assertDoesNotExist()
    }

    @Test
    fun `an entry that is gone is an error, and the way back stays open`() {
        metas -= "/w/out/sub"
        show()
        waitForText("sub")
        compose.onNodeWithText("sub").performClick()
        waitForText("File not found")
        pressBack()
        waitForText("4 items")
    }

    @Test
    fun `files are shown as before`() {
        show("/w/old.bin")
        waitForText("3 B · BIN")
        compose.onNodeWithText(EnglishStrings.previewUnsupported(".bin", "3 B")).assertExists()
        pressBack()
        compose.waitUntil(30_000) { dismissed == 1 }
    }

    @Test
    fun `folders are described in Turkish as well`() {
        show("/w/out/none", AppLanguage.TURKISH)
        waitForText("Boş klasör")
        compose.onNodeWithText("0 öğe").assertExists()
        assertEquals("250+ öğe", TurkishStrings.itemCount(250, isCut = true))
        assertEquals("1 öğe", TurkishStrings.itemCount(1, isCut = false))
        assertEquals("Yalnızca ilk 250 öğe gösteriliyor", TurkishStrings.folderIsCut(250))
    }
}
