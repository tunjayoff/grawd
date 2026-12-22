package com.tunjayoff.grawd.ui.components

import android.app.Application
import android.content.ComponentName
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tunjayoff.grawd.data.ApiClient
import com.tunjayoff.grawd.data.FakeWorkstation
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.util.UUID

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // The other mode "decodes" anything
class ThumbnailLoadingTest {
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
    private val api = ApiClient()
    private val path = "/w/${UUID.randomUUID()}.png" // The cache is shared by all tests

    @Before
    fun setUp() {
        serve(png(8))
    }

    @After
    fun tearDown() = workstation.close()

    private fun connect() = runBlocking { api.discoverBestEndpoint(workstation.pairing) }

    private fun png(size: Int): ByteArray = ByteArrayOutputStream().also {
        Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
    }.toByteArray()

    private fun serve(content: ByteArray) {
        workstation.reply("GET /api/file-meta", """{"kind":"image","size":${content.size}}""")
        workstation.handle("GET /api/file") { MockResponse().setBody(Buffer().write(content)) }
    }

    private fun load() = runBlocking { ActivityThumbnailCache.load(api, "/w", path) }

    @Test
    fun `a thumbnail appears once the connection is back`() {
        compose.setContent { RemoteImageThumbnail(path, api, "/w", 60.dp, 40.dp) }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(0, compose.onAllNodesWithContentDescription(path).fetchSemanticsNodes().size)
        connect()
        compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription(path).fetchSemanticsNodes().size == 1 }
    }

    @Test
    fun `an image that was replaced is loaded again, an unchanged one is not`() {
        connect()
        assertEquals(8, load()?.width)
        assertEquals(8, load()?.width)
        assertEquals(1, workstation.count("GET /api/file"))
        serve(png(16))
        assertEquals(16, load()?.width)
        assertEquals(16, ActivityThumbnailCache.peek("/w", path)?.width)
    }

    @Test
    fun `a file that is no image is not downloaded twice`() {
        connect()
        serve("not an image".toByteArray())
        repeat(2) { assertNull(load()) }
        assertEquals(1, workstation.count("GET /api/file"))
    }

    private fun frames() = compose.onAllNodesWithTag("frame").fetchSemanticsNodes().size

    @Test
    fun `a file that cannot be shown leaves no empty frame`() {
        connect()
        workstation.handle("GET /api/file-meta") { MockResponse().setResponseCode(403).setBody("""{"error":"no"}""") }
        compose.setContent { RemoteImageThumbnail(path, api, "/w", 60.dp, 40.dp, modifier = Modifier.testTag("frame")) }
        compose.waitUntil(15_000) { frames() == 0 }
        assertEquals(1, workstation.count("GET /api/file-meta"))
    }

    @Test
    fun `a file that the agent has yet to write appears later`() {
        connect()
        workstation.handle("GET /api/file-meta") { MockResponse().setResponseCode(404).setBody("""{"error":"no"}""") }
        compose.setContent { RemoteImageThumbnail(path, api, "/w", 60.dp, 40.dp, modifier = Modifier.testTag("frame")) }
        compose.waitUntil(15_000) { frames() == 0 }
        serve(png(8))
        compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription(path).fetchSemanticsNodes().size == 1 }
        assertEquals(1, frames())
    }
}
