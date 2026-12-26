package com.tunjayoff.grawd.ui.components

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tunjayoff.grawd.data.AppLanguage
import com.tunjayoff.grawd.data.ThemeMode
import com.tunjayoff.grawd.ui.theme.GrawdTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** An animation waits for every single frame. On a phone, each of them wakes the CPU and has the screen drawn again. */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class GrawdPlaygroundTest {
    private val compose = createComposeRule()

    private val hostActivity = object : ExternalResource() {
        override fun before() {
            val app = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
        }
    }

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(hostActivity).around(compose)

    private lateinit var frames: BroadcastFrameClock
    private var isVisible by mutableStateOf(true)

    /** The part of the frames in the next [seconds] that something was animated in. */
    private fun animatedPart(seconds: Int): Float {
        val total = seconds * 1000 / FRAME_MS
        val animated = (1..total).count {
            compose.mainClock.advanceTimeByFrame()
            compose.runOnUiThread { frames.hasAwaiters }
        }
        return animated.toFloat() / total
    }

    @Test
    fun `the mascot plays when somebody comes or taps it, and otherwise lies still`() {
        compose.mainClock.autoAdvance = false // Otherwise endless animations do not run in a test
        compose.setContent {
            frames = rememberCoroutineScope().coroutineContext[MonotonicFrameClock] as BroadcastFrameClock
            GrawdTheme(themeMode = ThemeMode.DARK, language = AppLanguage.ENGLISH) {
                GrawdPlayground(hasRunningSession = false, isVisible = isVisible, modifier = Modifier.width(300.dp))
            }
        }
        assertTrue("it is awake at first", animatedPart(seconds = 3) > 0.9f)
        fun assertFallsAsleep(after: String) {
            compose.mainClock.advanceTimeBy(45_000)
            compose.onNodeWithText("zZ").assertExists()
            val part = animatedPart(seconds = 60)
            assertTrue("$after, it still animates $part of all frames", part < 0.01f)
        }
        assertFallsAsleep("once it has been left alone")

        compose.onNodeWithContentDescription("Grawd").performClick()
        assertTrue("a tap wakes it", animatedPart(seconds = 3) > 0.9f)
        compose.onNodeWithText("zZ").assertDoesNotExist()

        fun show(visible: Boolean) {
            compose.runOnIdle { isVisible = visible }
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(1_000)
        }
        show(false)
        assertTrue("behind a chat nothing moves", animatedPart(seconds = 10) == 0f)
        show(true)
        assertTrue("it is awake when somebody returns", animatedPart(seconds = 3) > 0.9f)
        assertFallsAsleep("after that")
    }

    private companion object {
        const val FRAME_MS = 16
    }
}
