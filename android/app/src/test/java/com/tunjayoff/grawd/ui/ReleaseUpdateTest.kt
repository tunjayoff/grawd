package com.tunjayoff.grawd.ui

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onParent
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tunjayoff.grawd.FakeKeystore
import com.tunjayoff.grawd.GrawdApp
import com.tunjayoff.grawd.MainActivity
import com.tunjayoff.grawd.TestGrawdApp
import com.tunjayoff.grawd.data.AppLanguage
import com.tunjayoff.grawd.data.ConnectionState
import com.tunjayoff.grawd.data.FakeWorkstation
import com.tunjayoff.grawd.data.eventuallyTrue
import com.tunjayoff.grawd.releaseJson
import com.tunjayoff.grawd.service.GrawdBackgroundService
import com.tunjayoff.grawd.ui.theme.EnglishStrings
import com.tunjayoff.grawd.ui.theme.TurkishStrings
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

private const val SESSION = "3f2504e0-4f89-11d3-9a0c-0305e82c3301"
private const val TAG = "v2.1.0"

/** From the answer of GitHub to what the user sees and taps, in the real activity. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w400dp-h800dp")
class ReleaseUpdateTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val app = ApplicationProvider.getApplicationContext<TestGrawdApp>()
    private val workstation = FakeWorkstation()
    private val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val s = EnglishStrings
    private var activity: ActivityController<MainActivity>? = null

    @Before
    fun setUp() {
        FakeKeystore.install()
        compose.mainClock.autoAdvance = false // The home screen never comes to rest
        app.repository.settings.setLanguage(AppLanguage.ENGLISH)
        app.repository.settings.savePairing(workstation.pairing)
        app.repository.connect()
        eventuallyTrue("connection") { app.repository.connectionState.value is ConnectionState.Connected }
    }

    @After
    fun tearDown() {
        activity?.close()
        app.repository.unpair()
        workstation.close()
    }

    private fun release(body: String = "## Fixes\\n\\n- A **bold** fix") {
        app.gitHub.latest = releaseJson(TAG, name = "Grawd 2.1.0", body = body)
    }

    private fun launch(intent: Intent = Intent(app, MainActivity::class.java)) {
        activity = Robolectric.buildActivity(MainActivity::class.java, intent).setup()
    }

    private fun isShown(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    private fun await(matcher: SemanticsMatcher) = eventuallyTrue(matcher.description) {
        compose.mainClock.advanceTimeBy(100)
        isShown(matcher)
    }

    private fun awaitGone(matcher: SemanticsMatcher) = eventuallyTrue("no ${matcher.description}") {
        compose.mainClock.advanceTimeBy(100)
        !isShown(matcher)
    }

    private val badge = hasContentDescription(s.settingsWithUpdate)
    private val plainMenu = hasContentDescription(s.settings)
    private val sheet = hasText(s.openOnGitHub)

    private fun openSettings(menu: SemanticsMatcher) {
        await(menu)
        compose.onNode(menu).performClick()
        await(hasText(s.unpairWorkstation))
        compose.mainClock.advanceTimeBy(1_000)
    }

    private fun tap(text: String) = compose.onNode(hasText(text)).performClick()

    private fun updateNotifications(): List<Notification> {
        shadowOf(app.mainLooper).idle()
        return nm.activeNotifications.map { it.notification }.filter { it.channelId == GrawdApp.CHANNEL_UPDATES }
    }

    private fun tapOnNotification(): Intent = shadowOf(updateNotifications().single().contentIntent).savedIntent

    @Test
    fun `without an update there is no badge, and the version can be checked by hand`() {
        app.gitHub.latest = releaseJson("v1.2.1")
        launch()
        openSettings(plainMenu)
        assertFalse(isShown(badge))
        assertFalse(isShown(hasText(s.updateAvailable)))
        assertTrue(isShown(hasText("v1.2.1")))
        val before = app.gitHub.requests.get()
        tap(s.appVersion)
        await(hasText("v1.2.1 · ${s.upToDate}"))
        assertEquals(before + 1, app.gitHub.requests.get())

        app.gitHub.latest = null
        tap(s.appVersion)
        await(hasText(s.updateCheckFailed))
        assertTrue(updateNotifications().isEmpty())
    }

    @Test
    fun `being offline is not reported at home`() {
        launch()
        eventuallyTrue("the check") { app.gitHub.requests.get() == 1 }
        await(plainMenu)
        compose.mainClock.advanceTimeBy(500)
        assertNull(app.repository.homeError.value)
        assertFalse(isShown(badge))
    }

    @Test
    fun `returning to the app looks for an update again only after a while`() {
        app.gitHub.latest = releaseJson("v1.2.1")
        launch()
        eventuallyTrue("the check") { app.releases.state.value.release != null }
        activity!!.pause().resume()
        await(plainMenu)
        runBlocking { app.releases.check() } // Waits for the one of the return, if there is any
        assertEquals(1, app.gitHub.requests.get())
    }

    @Test
    fun `refreshing the settings looks for an update`() {
        app.gitHub.latest = releaseJson("v1.2.1")
        launch()
        openSettings(plainMenu)
        eventuallyTrue("the first check") { app.releases.state.value.release != null }
        release()
        compose.onNode(hasContentDescription(s.refresh)).performClick()
        await(hasText(s.updateAvailable))
    }

    @Test
    fun `an update shows its notes, and skipping it takes the badge away but not the notes`() {
        release()
        launch()
        openSettings(badge)
        compose.onNode(hasText(s.updateAvailable)).assertIsDisplayed()
        compose.onNode(hasText(TAG)).assertIsDisplayed()
        tap(s.updateAvailable)
        await(sheet)
        assertTrue(isShown(hasText("Grawd 2.1.0")))
        assertTrue(isShown(hasText("v1.2.1 → $TAG · 3 Jan 2027")))
        assertTrue("Markdown is rendered", isShown(hasText("A bold fix")))

        compose.onNode(hasText(s.skipThisVersion)).performClick()
        awaitGone(sheet)
        awaitGone(badge)
        assertTrue(isShown(plainMenu))
        assertFalse(isShown(hasText(s.updateAvailable)))
        assertTrue("its notification goes as well", updateNotifications().isEmpty())

        assertFalse("not mistaken for the installed version", isShown(hasText(s.appVersion)))
        tap(s.skippedRelease(TAG))
        await(sheet)
        assertTrue(isShown(hasText(s.versionIsSkipped)))
        assertFalse(isShown(hasText(s.skipThisVersion)))
    }

    @Test
    fun `the page of the release opens in the browser, if there is one`() {
        release(body = "")
        launch()
        openSettings(badge)
        tap(s.updateAvailable)
        await(sheet)
        assertTrue(isShown(hasText(s.noReleaseNotes)))
        while (shadowOf(app).nextStartedActivity != null) Unit
        compose.onNode(sheet).performClick()
        val opened = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, opened.action)
        assertEquals("https://github.com/tunjayoff/grawd/releases/tag/$TAG", opened.dataString)

        shadowOf(app).checkActivities(true)
        compose.onNode(sheet).performClick()
        await(hasText(s.noBrowserApp))
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp")
    fun `long notes leave room for the buttons, also in landscape`() {
        release(body = (1..80).joinToString("\\n\\n") { "Change $it" })
        launch()
        openSettings(badge)
        tap(s.updateAvailable)
        await(sheet)
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNode(hasText("Change 1")).assertIsDisplayed()
        compose.onNode(sheet).assertIsDisplayed()
        compose.onNode(hasText(s.skipThisVersion)).assertIsDisplayed()
        eventuallyTrue("the last change") {
            compose.onNode(hasText("Change 1")).onParent().performTouchInput { swipeUp() }
            compose.mainClock.advanceTimeBy(500)
            runCatching { compose.onNode(hasText("Change 80")).assertIsDisplayed() }.isSuccess
        }
        compose.onNode(sheet).assertIsDisplayed()
    }

    @Test
    fun `an update is announced once, and a tap on that opens its notes`() {
        release()
        app.releases.checkInBackground()
        eventuallyTrue("notification") { updateNotifications().size == 1 }
        val shown = updateNotifications().single()
        assertEquals("Grawd $TAG is available", shown.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals("Tap to view release notes", shown.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        val intent = tapOnNotification()
        nm.cancelAll()

        launch(intent)
        await(sheet)
        await(hasText(s.unpairWorkstation))
        runBlocking { app.releases.check(force = true) }
        assertTrue("not a second time", updateNotifications().isEmpty())
    }

    @Test
    fun `the notification leads out of an open chat to the notes`() {
        workstation.reply(
            "GET /api/sessions/$SESSION",
            """{"rev":1,"meta":{"id":"$SESSION","title":"t","isActive":true},"live":{},"messages":[{"id":"1","text":"reply"}]}""",
        )
        release()
        launch(Intent(app, MainActivity::class.java).putExtra(GrawdBackgroundService.EXTRA_SESSION_ID, SESSION))
        await(hasText("reply"))
        eventuallyTrue("notification") { updateNotifications().size == 1 }
        activity!!.newIntent(tapOnNotification())
        await(sheet)
        await(hasText(s.unpairWorkstation))
        awaitGone(hasText("reply"))
        assertNull(app.repository.activeChat.value)
    }

    @Test
    fun `without a paired PC the notification still opens the notes`() {
        release()
        app.releases.checkInBackground()
        eventuallyTrue("notification") { updateNotifications().size == 1 }
        val intent = tapOnNotification()
        app.repository.unpair()
        launch(intent)
        await(sheet)
    }

    @Test
    fun `the notification follows the language and the switch for notifications`() {
        app.repository.settings.setLanguage(AppLanguage.TURKISH)
        release()
        app.releases.checkInBackground()
        eventuallyTrue("notification") { updateNotifications().size == 1 }
        val shown = updateNotifications().single()
        assertEquals("Grawd $TAG çıktı", shown.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals("Sürüm notlarını görmek için dokun", shown.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals("Ayarlar, güncelleme var", TurkishStrings.settingsWithUpdate)

        nm.cancelAll()
        app.repository.settings.setKeepAlive(false)
        app.gitHub.latest = releaseJson("v2.2.0")
        runBlocking { app.releases.check(force = true) }
        assertTrue(updateNotifications().isEmpty())
        assertNull("counts as announced", app.releases.takeUnannounced())
    }
}
