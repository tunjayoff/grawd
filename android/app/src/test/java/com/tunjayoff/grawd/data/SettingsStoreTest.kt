package com.tunjayoff.grawd.data

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tunjayoff.grawd.FakeKeystore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class SettingsStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs = context.getSharedPreferences("grawd_prefs", Context.MODE_PRIVATE)
    private val pairing = PairingConfig("pc", "s3cret-token", "P".repeat(43), listOf("https://10.0.0.2:7337"))

    @Before
    fun setUp() = FakeKeystore.install()

    @Test
    fun `a pairing survives a restart without being readable on disk`() {
        SettingsStore(context).savePairing(pairing)
        assertEquals(pairing, SettingsStore(context).pairing.value)
        assertFalse(prefs.all.values.any { "s3cret-token" in it.toString() })
    }

    @Test
    fun `losing the key means pairing again, not crashing`() {
        SettingsStore(context).savePairing(pairing)
        FakeKeystore.keys.clear()
        assertFalse(SettingsStore(context).pairing.value.isPaired)
    }

    @Test
    fun `the readable token of older versions is erased`() {
        prefs.edit().putString("auth_token", "old").putString("endpoints", "http://10.0.0.2:7337").commit()
        assertFalse(SettingsStore(context).pairing.value.isPaired)
        assertNull(prefs.getString("auth_token", null))
        assertNull(prefs.getString("endpoints", null))
    }

    @Test
    fun `a late status report cannot undo a token renewal or another pairing`() {
        val store = SettingsStore(context)
        store.savePairing(pairing.copy(token = "renewed"))
        store.updateWorkstation(pairing.pin, "new name", listOf("https://10.0.0.3:7337"))
        assertEquals("renewed", store.pairing.value.token)
        assertEquals("new name", store.pairing.value.machineName)
        store.updateWorkstation("Q".repeat(43), "other pc", emptyList())
        assertEquals("new name", store.pairing.value.machineName)
    }

    @Test
    fun `any number of read marks is written at once`() {
        val store = SettingsStore(context)
        val ids = (1..50).map { "s$it" }
        store.updateReadState(unread = ids.toSet())
        var writes = 0
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> writes++ }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        val wereUnread = store.updateReadState(seenSteps = ids.associateWith { 7 }, read = (ids + "never unread").toSet())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(ids.toSet(), wereUnread)
        assertEquals("one for the marks and one for the counts", 2, writes)
        store.updateReadState(seenSteps = ids.associateWith { 7 }, read = ids.toSet())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("nothing has changed", 2, writes)
        assertEquals(7, SettingsStore(context).getSeenStepCount("s50"))
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    @Test
    fun `sealing the same text twice gives different results and damage is detected`() {
        val box = KeystoreSecretBox()
        val sealed = box.seal("text")
        assertNotEquals(sealed, box.seal("text"))
        assertEquals("text", box.open(sealed))
        listOf("", "x", "a:b", sealed.dropLast(4) + "AAA=").forEach { assertNull(it, box.open(it)) }
    }
}
