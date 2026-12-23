package com.tunjayoff.grawd.service

import android.app.Notification
import android.app.NotificationManager
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tunjayoff.grawd.FakeKeystore
import com.tunjayoff.grawd.GrawdApp
import com.tunjayoff.grawd.MainActivity
import com.tunjayoff.grawd.data.ConnectionState
import com.tunjayoff.grawd.data.FakeWorkstation
import com.tunjayoff.grawd.data.eventually
import com.tunjayoff.grawd.data.eventuallyTrue
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration

private const val SESSION = "3f2504e0-4f89-11d3-9a0c-0305e82c3301"
private const val OTHER_SESSION = "3f2504e0-4f89-11d3-9a0c-0305e82c3302"

/** Runs with the real application class: what the user gets to see without changing any setting. */
@RunWith(AndroidJUnit4::class)
class NotificationsTest {
    private val app = ApplicationProvider.getApplicationContext<GrawdApp>()
    private val workstation = FakeWorkstation()
    private val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val main = shadowOf(Looper.getMainLooper())

    @Before
    fun setUp() {
        FakeKeystore.install()
        app.repository.settings.savePairing(workstation.pairing)
        app.repository.connect()
        eventuallyTrue("connection") { app.repository.connectionState.value is ConnectionState.Connected }
    }

    @After
    fun tearDown() {
        app.repository.unpair()
        workstation.close()
    }

    private fun shown(): List<Notification> {
        main.idle()
        return nm.activeNotifications.map { it.notification }
    }

    private fun titles() = shown().map { it.extras.getCharSequence(Notification.EXTRA_TITLE).toString() }

    @Test
    fun `the permanent notification appears only after opting in`() {
        // The home screen animates forever; a paused frame clock lets the looper run out of work
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        Robolectric.buildActivity(MainActivity::class.java).setup()
        main.idleFor(Duration.ofMillis(200))
        assertNull(shadowOf(app).nextStartedService)
        assertTrue(shown().isEmpty())

        app.repository.settings.setBackgroundLink(true)
        val started = eventually("service") {
            main.idleFor(Duration.ofMillis(50))
            shadowOf(app).nextStartedService
        }
        assertEquals(GrawdBackgroundService::class.java.name, started.component?.className)
    }

    @Test
    fun `the link comes back after a restart of the phone, if it was wanted`() {
        fun startedBy(action: String) = RestartReceiver().run {
            onReceive(app, Intent(action))
            shadowOf(app).nextStartedService?.component?.className
        }
        assertNull(startedBy(Intent.ACTION_BOOT_COMPLETED))
        app.repository.settings.setBackgroundLink(true)
        assertEquals(GrawdBackgroundService::class.java.name, startedBy(Intent.ACTION_BOOT_COMPLETED))
        assertEquals(GrawdBackgroundService::class.java.name, startedBy(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertNull(startedBy(Intent.ACTION_TIME_CHANGED))
        app.repository.unpair()
        assertNull(startedBy(Intent.ACTION_BOOT_COMPLETED))
    }

    @Test
    fun `events are reported while the permanent notification is off, lost connections only while it is on`() {
        workstation.send("""{"type":"permission_request","permission":{"requestId":"p1","sessionId":"$SESSION","title":"rm"}}""")
        workstation.send(
            """{"type":"question_request","sessionTitle":"Q","question":{"requestId":"q1","sessionId":"$SESSION","questions":[{"question":"Which?"}]}}""",
        )
        eventuallyTrue("permission and question") { titles().size == 2 }

        workstation.send("""{"type":"turn_completed","sessionId":"$SESSION","title":"Done","finalText":"**Bold** `code`"}""")
        val completed = eventually("completed turn") {
            shown().firstOrNull { it.extras.getCharSequence(Notification.EXTRA_TITLE).toString() == "Done" }
        }
        assertEquals("Bold code", completed.extras.getCharSequence(Notification.EXTRA_TEXT).toString())

        workstation.send("""{"type":"turn_error","sessionId":"$SESSION","error":"quota exhausted"}""")
        eventuallyTrue("failed turn") {
            shown().any { it.extras.getCharSequence(Notification.EXTRA_TEXT).toString() == "Turn failed: quota exhausted" }
        }

        nm.cancelAll()
        workstation.close()
        eventuallyTrue("disconnect") { app.repository.connectionState.value is ConnectionState.Disconnected }
        repeat(5) {
            main.idleFor(Duration.ofSeconds(5))
            assertTrue(shown().isEmpty())
        }
        app.repository.settings.setBackgroundLink(true)
        eventuallyTrue("connection alert") {
            main.idleFor(Duration.ofSeconds(5))
            shown().size == 1
        }
        assertTrue(shown().none { it.channelId == GrawdApp.CHANNEL_LINK })
    }

    @Test
    fun `several approvals of one session share a notification that leads to it`() {
        for (id in listOf("first", "second")) {
            workstation.send("""{"type":"permission_request","permission":{"requestId":"$id","sessionId":"$SESSION","title":"$id"}}""")
        }
        eventuallyTrue("both approvals") { titles() == listOf("2 approvals waiting") }
        val notification = shown().single()
        assertEquals("first", notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        val target = shadowOf(notification.contentIntent).savedIntent
        assertEquals(SESSION, target.getStringExtra(GrawdBackgroundService.EXTRA_SESSION_ID))
    }

    @Test
    fun `what the open chat already shows is not announced as well`() {
        app.repository.isForeground = true
        app.repository.openSession(SESSION)
        for (session in listOf(SESSION, OTHER_SESSION)) {
            workstation.send("""{"type":"permission_request","permission":{"requestId":"p-$session","sessionId":"$session","title":"$session"}}""")
        }
        eventuallyTrue("permission of the other session") { shown().isNotEmpty() }
        assertEquals(listOf(OTHER_SESSION), shown().map { it.extras.getCharSequence(Notification.EXTRA_TEXT).toString() })
        app.repository.isForeground = false
    }

    @Test
    fun `switching agent notifications off silences them`() {
        app.repository.settings.setKeepAlive(false)
        workstation.send("""{"type":"turn_completed","sessionId":"$SESSION","title":"Done","finalText":"x"}""")
        eventuallyTrue("event") { SESSION in app.repository.unreadSessionIds.value }
        assertTrue(shown().isEmpty())
    }

    private val options = """"options":[{"optionId":"1","name":"Yes","kind":"allow_once"},{"optionId":"2","name":"Always","kind":"allow_always"},{"optionId":"3","name":"No","kind":"reject_once"}]"""

    private fun askApproval(id: String, command: String, extra: String = "") = workstation.send(
        """{"type":"permission_request","permission":{"requestId":"$id","sessionId":"$SESSION","title":"Run this command?",$extra"rawInput":{"CommandLine":"$command"},$options}}""",
    )

    private fun actions() = shown().singleOrNull()?.actions.orEmpty().map { it.title.toString() }

    private fun press(label: String, text: String? = null) {
        val action = shown().flatMap { it.actions.orEmpty().toList() }.first { it.title.toString() == label }
        val intent = Intent()
        if (text != null) {
            val input = action.remoteInputs.single()
            RemoteInput.addResultsToIntent(arrayOf(input), intent, Bundle().apply { putCharSequence(input.resultKey, text) })
        }
        action.actionIntent.send(app, 0, intent)
        main.idle()
    }

    private fun sentTo(path: String) = eventually("request to $path") {
        main.idle()
        workstation.requests.firstOrNull { it.path == path }
    }.body.readUtf8()

    @Test
    fun `an approval can be answered in its notification`() {
        workstation.reply("POST /api/permissions/p1", """{"ok":true}""")
        askApproval("p1", "npm test")
        eventuallyTrue("buttons") { actions() == listOf("Deny", "Allow") }
        val notification = shown().single()
        assertEquals("npm test", notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals(listOf(false, true), notification.actions.map { it.isAuthenticationRequired })
        press("Allow")
        assertTrue("\"optionId\":\"1\"" in sentTo("/api/permissions/p1"))
        eventuallyTrue("notification to go") { shown().isEmpty() }
    }

    @Test
    fun `an approval is not taken for seen because its prompt was typed at the PC`() {
        fun list(isAsking: Boolean) = workstation.reply(
            "GET /api/sessions",
            """{"sessions":[{"id":"$SESSION","title":"t","updatedAt":"2026-01-01T10:00:01Z","terminalReadAt":1767261600500,"hasPendingPermission":$isAsking}]}""",
        )
        fun reload() {
            val before = workstation.count("GET /api/sessions")
            workstation.send("""{"type":"sessions_changed"}""")
            eventuallyTrue("list") { workstation.count("GET /api/sessions") > before && app.repository.sessions.value.isNotEmpty() }
            main.idleFor(Duration.ofMillis(300))
            Thread.sleep(300)
        }
        askApproval("p1", "npm test")
        eventuallyTrue("approval") { shown().size == 1 }
        list(isAsking = true)
        reload()
        assertEquals("npm test", shown().single().extras.getCharSequence(Notification.EXTRA_TEXT).toString())
    }

    @Test
    fun `the next approval takes the place of an answered one`() {
        workstation.reply("POST /api/permissions/p1", """{"ok":true}""")
        askApproval("p1", "first")
        askApproval("p2", "second")
        eventuallyTrue("both") { titles() == listOf("2 approvals waiting") }
        press("Deny")
        assertTrue("\"optionId\":\"3\"" in sentTo("/api/permissions/p1"))
        workstation.send("""{"type":"permission_resolved","sessionId":"$SESSION","requestId":"p1"}""")
        eventuallyTrue("the second") { shown().singleOrNull()?.extras?.getCharSequence(Notification.EXTRA_TEXT).toString() == "second" }
        assertEquals(listOf("Deny", "Allow"), actions())
    }

    @Test
    fun `what cannot be read in full or verified cannot be allowed in a notification`() {
        askApproval("p1", (1..30).joinToString("\\n") { "line $it" })
        eventuallyTrue("long command") { actions() == listOf("Deny") }
        workstation.send("""{"type":"permission_resolved","sessionId":"$SESSION","requestId":"p1"}""")
        eventuallyTrue("answered") { shown().isEmpty() }
        askApproval("p2", "short", extra = """"isVerified":false,""")
        eventuallyTrue("unverified") { actions() == listOf("Deny") }
    }

    @Test
    fun `an answer that did not arrive says so`() {
        workstation.reply("POST /api/permissions/p1", """{"error":"This approval is no longer waiting","code":"permission_not_pending"}""", status = 409)
        askApproval("p1", "npm test")
        eventuallyTrue("buttons") { actions().size == 2 }
        press("Allow")
        eventuallyTrue("failure") { titles() == listOf("Not sent") }
        assertTrue(actions().isEmpty())
    }

    @Test
    fun `a question and a finished turn can be answered in their notification`() {
        workstation.reply("POST /api/sessions/$SESSION/question-answer", """{"ok":true}""")
        workstation.reply("POST /api/sessions/$SESSION/prompt", """{"ok":true}""")
        workstation.send(
            """{"type":"question_request","question":{"requestId":"q1","sessionId":"$SESSION","questions":[{"key":"k","question":"Drink?","options":["Tea","Coffee"]}]}}""",
        )
        eventuallyTrue("options") { actions() == listOf("Tea", "Coffee", "Reply") }
        press("Coffee")
        val answer = sentTo("/api/sessions/$SESSION/question-answer")
        assertTrue(answer, "[1]" in answer && "Coffee" in answer)
        eventuallyTrue("question to go") { shown().isEmpty() }

        workstation.send("""{"type":"turn_completed","sessionId":"$SESSION","title":"Done","finalText":"x"}""")
        eventuallyTrue("reply") { actions() == listOf("Reply") }
        press("Reply", "now the tests")
        assertTrue("now the tests" in sentTo("/api/sessions/$SESSION/prompt"))
    }
}
