package com.tunjayoff.grawd.data

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tunjayoff.grawd.releaseJson
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

private const val HOUR_MS = 3_600_000L

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class ReleaseCheckerTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val server = MockWebServer().apply { start() }
    private var now = 1_800_000_000_000L
    private var releases = checker()

    /** Another one reads what the one before has saved, like the next start of the app. */
    private fun checker(currentVersion: String = "1.2.1") =
        ReleaseChecker(context, currentVersion, server.url("/latest").toString(), clock = { now })

    @After
    fun tearDown() = server.shutdown()

    private fun answer(body: String, etag: String? = null) =
        server.enqueue(MockResponse().setBody(body).apply { if (etag != null) setHeader("ETag", etag) })

    private fun check(force: Boolean = false) = runBlocking { releases.check(force) }

    private fun lastRequest(): RecordedRequest = server.takeRequest(5, TimeUnit.SECONDS)!!

    @Test
    fun `a newer release is found and kept across restarts`() {
        answer(releaseJson("v2.1.0", name = "Grawd 2.1.0", body = "**New**"))
        assertTrue(check())
        val request = lastRequest()
        assertEquals("application/vnd.github+json", request.getHeader("Accept"))
        assertEquals("Grawd/1.2.1", request.getHeader("User-Agent"))
        assertNull(request.getHeader("If-None-Match"))

        val expected = Release(
            "v2.1.0", "Grawd 2.1.0", "**New**", "https://github.com/tunjayoff/grawd/releases/tag/v2.1.0", "2027-01-03T12:00:00Z",
        )
        assertEquals(expected, releases.state.value.newRelease)
        assertTrue(releases.state.value.showBadge)
        releases = checker()
        assertEquals(expected, releases.state.value.newRelease)
        assertFalse("once it is installed", checker(currentVersion = "2.1.0").state.value.hasUpdate)
    }

    @Test
    fun `an equal or older release is no update`() {
        for (tag in listOf("v1.2.1", "v1.2.0")) {
            answer(releaseJson(tag))
            assertTrue(check(force = true))
            assertEquals(tag, releases.state.value.release?.tagName)
            assertFalse(releases.state.value.hasUpdate)
            assertFalse(releases.state.value.showBadge)
        }
    }

    @Test
    fun `an unchanged release is not sent again and counts as checked`() {
        answer(releaseJson("v2.1.0"), etag = "W/\"abc\"")
        check()
        lastRequest()
        val found = releases.state.value

        now += 7 * HOUR_MS
        releases = checker()
        server.enqueue(MockResponse().setResponseCode(304))
        assertTrue(check())
        assertEquals("W/\"abc\"", lastRequest().getHeader("If-None-Match"))
        assertEquals(found, releases.state.value)

        now += 5 * HOUR_MS
        assertTrue(check())
        assertEquals("the 304 counts", 2, server.requestCount)
    }

    @Test
    fun `drafts, prereleases and tags that are no version are ignored`() {
        answer(releaseJson("v2.1.0"))
        check()
        for (reply in listOf(
            releaseJson("v3.0.0", extra = "\"draft\":true,"),
            releaseJson("v3.0.0", extra = "\"prerelease\":true,"),
            releaseJson("nightly"),
        )) {
            answer(reply)
            assertTrue(check(force = true))
            assertEquals("v2.1.0", releases.state.value.newRelease?.tagName)
        }
    }

    @Test
    fun `a release only leads to the repository of Grawd`() {
        answer(releaseJson("v2.1.0", url = "https://evil.example/tunjayoff/grawd/releases"))
        check()
        assertEquals(LATEST_RELEASE_PAGE, releases.state.value.newRelease?.htmlUrl)

        val own = "https://github.com/tunjayoff/grawd/releases/tag/v2.1.0"
        assertEquals(own, ReleaseChecker.safeReleaseUrl(own))
        for (unsafe in listOf(
            null,
            "",
            "javascript:alert(1)",
            "intent://github.com/tunjayoff/grawd/",
            "http://github.com/tunjayoff/grawd/releases",
            "https://github.com.evil.example/tunjayoff/grawd/releases",
            "https://github.com@evil.example/tunjayoff/grawd/releases",
            "https://user@github.com/tunjayoff/grawd/releases",
            "https://github.com:8443/tunjayoff/grawd/releases",
            "https://github.com/tunjayoff/grawd-fake/releases",
            "https://github.com/someone/grawd/releases",
            "https://github.com/tunjayoff/grawd/../../someone/else",
            "https://github.com/tunjayoff/grawd/%2e%2e/%2e%2e/someone/else",
        )) assertEquals(unsafe, LATEST_RELEASE_PAGE, ReleaseChecker.safeReleaseUrl(unsafe))
    }

    @Test
    fun `GitHub is asked every six hours at most, unless the user wants to know`() {
        repeat(4) { answer(releaseJson("v1.2.1")) }
        check()
        now += 6 * HOUR_MS - 1
        assertTrue(check())
        releases = checker()
        assertTrue(check())
        assertEquals(1, server.requestCount)
        now += 1
        check()
        assertEquals(2, server.requestCount)
        check(force = true)
        assertEquals(3, server.requestCount)
        now -= 24 * HOUR_MS
        check()
        assertEquals("the clock was set back", 4, server.requestCount)
    }

    @Test
    fun `a failure keeps what is known and does not put off the next try`() {
        answer(releaseJson("v2.1.0"))
        check()
        val known = releases.state.value
        now += 7 * HOUR_MS
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        assertFalse(check())
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"message":"API rate limit exceeded"}"""))
        assertFalse(check())
        for (body in listOf("<html>Sign in to this Wi-Fi</html>", "", "{}")) {
            answer(body)
            assertFalse(body, check())
        }
        assertEquals(known, releases.state.value)
        assertEquals(known, checker().state.value)
        answer(releaseJson("v2.2.0"))
        assertTrue(check())
        assertEquals("v2.2.0", releases.state.value.newRelease?.tagName)
    }

    @Test
    fun `a skipped release stays known without a badge until a later one is out`() {
        answer(releaseJson("v2.1.0"))
        check()
        releases.skip("v2.1.0")
        releases = checker()
        with(releases.state.value) {
            assertTrue(hasUpdate)
            assertTrue(isSkipped)
            assertFalse(showBadge)
        }
        answer(releaseJson("v2.2.0"))
        check(force = true)
        assertFalse(releases.state.value.isSkipped)
        assertTrue(releases.state.value.showBadge)
    }

    @Test
    fun `each release is announced once, and a skipped one not at all`() {
        assertNull(releases.takeUnannounced())
        answer(releaseJson("v2.1.0"))
        check()
        assertEquals("v2.1.0", releases.takeUnannounced()?.tagName)
        assertNull(releases.takeUnannounced())
        assertNull("after a restart", checker().takeUnannounced())
        answer(releaseJson("v2.2.0"))
        check(force = true)
        releases.skip("v2.2.0")
        assertNull(releases.takeUnannounced())
    }

    @Test
    fun `the installed version comes from the package`() {
        val installed = context.packageManager.getPackageInfo(context.packageName, 0).versionName
        assertEquals(installed, ReleaseChecker(context).state.value.currentVersion)
    }
}
