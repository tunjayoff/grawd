package com.tunjayoff.grawd.ui

import android.content.Intent
import android.os.Bundle
import android.os.Parcel
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tunjayoff.grawd.FakeKeystore
import com.tunjayoff.grawd.GrawdApp
import com.tunjayoff.grawd.MainActivity
import com.tunjayoff.grawd.data.ConnectionState
import com.tunjayoff.grawd.data.FakeWorkstation
import com.tunjayoff.grawd.data.ImageAttachmentPayload
import com.tunjayoff.grawd.data.UnsentDraft
import com.tunjayoff.grawd.data.eventuallyTrue
import com.tunjayoff.grawd.service.GrawdBackgroundService
import com.tunjayoff.grawd.ui.components.ChatDrafts
import com.tunjayoff.grawd.ui.components.MAX_SAVED_DRAFT_CHARS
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
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

private const val SESSION = "3f2504e0-4f89-11d3-9a0c-0305e82c3301"

/** Android rebuilds the activity whenever the screen is rotated, and may end the process in the background. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w400dp-h800dp")
class RotationTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val app = ApplicationProvider.getApplicationContext<GrawdApp>()
    private val repo = app.repository
    private val workstation = FakeWorkstation()

    @Before
    fun setUp() {
        FakeKeystore.install()
        // The home screen never comes to rest
        compose.mainClock.autoAdvance = false
        workstation.reply("GET /api/workspaces", """{"workspaces":[{"path":"/w/first"}]}""")
        workstation.reply(
            "GET /api/sessions/$SESSION",
            """{"rev":1,"meta":{"id":"$SESSION","title":"t","isActive":true},"live":{},"messages":[{"id":"1","text":"reply"}]}""",
        )
        repo.settings.savePairing(workstation.pairing)
        repo.connect()
        eventuallyTrue("connection") { repo.connectionState.value is ConnectionState.Connected }
    }

    @After
    fun tearDown() {
        repo.unpair()
        workstation.close()
    }

    private fun isShown(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun awaitText(text: String) = eventuallyTrue(text) {
        compose.mainClock.advanceTimeBy(100)
        isShown(text)
    }

    private fun launch(sessionId: String? = null): ActivityController<MainActivity> {
        val intent = Intent(app, MainActivity::class.java).putExtra(GrawdBackgroundService.EXTRA_SESSION_ID, sessionId)
        return Robolectric.buildActivity(MainActivity::class.java, intent).setup()
    }

    /** The screens get back what they saved, while the repository starts from nothing. */
    private fun ActivityController<MainActivity>.afterProcessDeath(): ActivityController<MainActivity> {
        val saved = Bundle()
        pause().stop().saveInstanceState(saved).destroy()
        repo.closeActiveSession()
        return Robolectric.buildActivity(MainActivity::class.java).setup(saved)
    }

    @Test
    fun `an open chat stays open with what has been typed`() {
        val activity = launch(SESSION)
        awaitText("reply")
        // The composer of the home screen is behind it
        compose.onAllNodes(hasSetTextAction()).onLast().performTextInput("half a thought")
        activity.recreate()
        awaitText("half a thought")
        awaitText("reply")
        assertEquals(SESSION, repo.activeChat.value?.sessionId)

        val restarted = activity.afterProcessDeath()
        awaitText("half a thought")
        awaitText("reply")
        assertEquals(SESSION, repo.activeChat.value?.sessionId)
        restarted.close()
    }

    @Test
    fun `a prompt for a new session is kept`() {
        val activity = launch()
        eventuallyTrue("composer") {
            compose.mainClock.advanceTimeBy(100)
            compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasSetTextAction()).performTextInput("build it")
        activity.recreate()
        awaitText("build it")
        val restarted = activity.afterProcessDeath()
        awaitText("build it")
        restarted.close()
    }

    @Test
    fun `at home no chat counts as open`() {
        repo.openSession(SESSION)
        val activity = launch()
        eventuallyTrue("closed chat") {
            compose.mainClock.advanceTimeBy(100)
            repo.activeChat.value == null
        }
        activity.close()
    }

    @Test
    fun `a new pairing starts at home, not in the settings where the old one was removed`() {
        val activity = launch()
        eventuallyTrue("home") {
            compose.mainClock.advanceTimeBy(100)
            compose.onAllNodes(hasContentDescription("Settings")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasContentDescription("Settings")).performClick()
        awaitText("Unpair workstation")
        repo.unpair()
        awaitText("Save & connect")
        repo.settings.savePairing(workstation.pairing)
        awaitText("Active sessions")
        compose.mainClock.advanceTimeBy(1_000)
        assertFalse(isShown("Unpair workstation"))
        activity.close()
    }

    @Test
    fun `images stay out of the saved state, and what is too long as well`() {
        val state = SavedStateHandle()
        val image = ImageAttachmentPayload("A".repeat(100_000), "image/jpeg")
        val drafts = ChatDrafts(state)
        drafts.of("returned").putBack(listOf(UnsentDraft("returned", "again", emptyList(), "c1")))
        drafts.of("image").putBack(listOf(UnsentDraft("image", "look", listOf(image), "c2")))
        drafts.of("long").putBack(listOf(UnsentDraft("long", "x".repeat(MAX_SAVED_DRAFT_CHARS + 1), emptyList())))
        assertEquals("c2", drafts.of("image").clientIdFor("look", listOf(image)))
        assertNull("changed", drafts.of("image").clientIdFor("look here", listOf(image)))
        assertNull("without the image", drafts.of("image").clientIdFor("look", emptyList()))

        val saved = state.savedStateProvider().saveState()
        val parcel = Parcel.obtain().apply { writeBundle(saved) }
        assertTrue("${parcel.dataSize()} bytes", parcel.dataSize() < 2_000)
        parcel.recycle()

        val restored = ChatDrafts(SavedStateHandle.createHandle(saved, null))
        assertEquals("again", restored.of("returned").text.text.toString())
        assertEquals("c1", restored.of("returned").clientIdFor("again", emptyList()))
        assertEquals("look", restored.of("image").text.text.toString())
        assertNull("another prompt without its image", restored.of("image").clientIdFor("look", emptyList()))
        assertEquals("", restored.of("long").text.text.toString())
    }
}
