package com.tunjayoff.grawd.ui.components

import android.app.Application
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tunjayoff.grawd.util.displayName
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowContentResolver
import java.io.ByteArrayOutputStream

private const val AUTHORITY = "test.photos"

/** Each photo is called like the last segment of its address, except for "unnamed" and "broken". */
private class Photos : ContentProvider() {
    override fun onCreate() = true

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor? =
        when (val name = uri.lastPathSegment) {
            "unnamed" -> null
            "broken" -> throw SecurityException("no permission")
            else -> MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf(name)) }
        }

    override fun getType(uri: Uri) = "image/png"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
}

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhotoAttacherTest {
    private val compose = createComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    private val setup = object : ExternalResource() {
        override fun before() {
            shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
            ShadowContentResolver.registerProviderInternal(
                AUTHORITY, Photos().apply { attachInfo(app, ProviderInfo().apply { authority = AUTHORITY }) },
            )
        }
    }

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(setup).around(compose)

    /** The provider offers no file, so the picture is read as a stream: file descriptors cannot be decoded here. */
    private fun photo(name: String): Uri = Uri.Builder().scheme("content").authority(AUTHORITY).appendPath(name).build().also { uri ->
        val png = ByteArrayOutputStream()
        Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, png)
        shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { png.toByteArray().inputStream() }
    }

    @Test
    fun `a picked photo brings its name along, and the input box stays empty`() {
        val picks = ArrayDeque(listOf("Kedi 1.jpg", "unnamed", "broken"))
        val registry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                dispatchResult(requestCode, photo(picks.removeFirst()))
            }
        }
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = registry
        }
        val draft = ChatDraft()
        lateinit var attach: () -> Unit
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) { attach = rememberPhotoAttacher(draft) }
        }
        for (count in 1..3) {
            compose.runOnIdle { attach() }
            compose.waitUntil(15_000) { draft.images.size == count }
        }
        assertEquals(listOf("Kedi 1.jpg", "", ""), draft.images.map { it.name })
        assertEquals("", draft.text.text.toString())
    }

    @Test
    fun `an address that nothing answers for has no name`() {
        assertEquals("", app.contentResolver.displayName(Uri.parse("content://nobody/1")))
    }
}
