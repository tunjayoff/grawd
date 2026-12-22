package com.tunjayoff.grawd.ui.components

import android.app.Application
import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tunjayoff.grawd.data.AppLanguage
import com.tunjayoff.grawd.data.ThemeMode
import com.tunjayoff.grawd.ui.theme.DarkPalette
import com.tunjayoff.grawd.ui.theme.GrawdTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/** Draws the cloud with the real text renderer and measures where the ink of every thought ends up. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, qualifiers = "w400dp-h800dp-xxxhdpi")
class ThoughtCloudTest {
    private val compose = createAndroidComposeRule<ComponentActivity>()

    private val hostActivity = object : ExternalResource() {
        override fun before() {
            val app = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
        }
    }

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(hostActivity).around(compose)

    @Test
    fun `every thought sits in the middle of the cloud body`() {
        var thought by mutableStateOf("")
        compose.setContent {
            GrawdTheme(themeMode = ThemeMode.DARK, language = AppLanguage.ENGLISH) { ThoughtCloud(thought, isAhaMoment = false) }
        }
        val density = compose.density.density
        val centers = (THOUGHT_SYMBOLS + "!").map { symbol ->
            thought = symbol
            compose.waitForIdle()
            val (x, y) = inkCenter(density)
            Triple(symbol, x, y)
        }
        centers.forEach { (symbol, x, y) ->
            assertTrue("'$symbol' is at $x, $y dp", abs(x - 21f) <= 0.3f && abs(y - 10.5f) <= 0.3f)
        }
    }

    /** The middle of the pixels in the text colour, in dp. */
    private fun inkCenter(density: Float): Pair<Float, Float> {
        val view = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bitmap)) }
        val ink = DarkPalette.textPrimary.toArgb()
        val w = (42 * density).toInt()
        val h = (30 * density).toInt()
        val points = (0 until h).flatMap { y -> (0 until w).map { x -> x to y } }
            .filter { (x, y) -> isClose(bitmap.getPixel(x, y), ink) }
        assertTrue("nothing was drawn", points.isNotEmpty())
        fun middle(values: List<Int>) = (values.min() + values.max() + 1) / 2f / density
        return middle(points.map { it.first }) to middle(points.map { it.second })
    }

    private fun isClose(a: Int, b: Int) = listOf(16, 8, 0).all { abs((a shr it and 0xFF) - (b shr it and 0xFF)) < 60 }
}
