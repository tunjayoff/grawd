package com.tunjayoff.grawd.service

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tunjayoff.grawd.FakeKeystore
import com.tunjayoff.grawd.GrawdApp
import com.tunjayoff.grawd.MainActivity
import com.tunjayoff.grawd.data.PairingConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

/** Runs with the real application class and manifest. */
@RunWith(AndroidJUnit4::class)
class BackgroundLinkTest {
    private val app = ApplicationProvider.getApplicationContext<GrawdApp>()
    private val pairing = PairingConfig("pc", "token", "A".repeat(43), listOf("https://127.0.0.1:1"))
    private val link = "grawd://pair?name=x&token=t&pin=${"B".repeat(43)}&endpoints=https://127.0.0.1:1"

    @Before
    fun setUp() = FakeKeystore.install()

    @Test
    fun `once enabled, stays in the foreground while paired and asks to be restarted`() {
        app.repository.settings.savePairing(pairing)
        app.repository.settings.setBackgroundLink(true)
        val service = Robolectric.buildService(GrawdBackgroundService::class.java).create().get()
        assertEquals(Service.START_STICKY, service.onStartCommand(null, 0, 1))
        val shadow = shadowOf(service)
        assertNotNull(shadow.lastForegroundNotification)
        assertEquals(GrawdApp.CHANNEL_LINK, shadow.lastForegroundNotification.channelId)
        assertFalse(shadow.isStoppedBySelf)
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        assertEquals(NotificationManager.IMPORTANCE_LOW, nm.getNotificationChannel(GrawdApp.CHANNEL_LINK).importance)
    }

    @Test
    fun `a restart by the system shows nothing while the link is off or the phone is unpaired`() {
        fun startAndCheckStopped() {
            val service = Robolectric.buildService(GrawdBackgroundService::class.java).create().get()
            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(null, 0, 1))
            assertTrue(shadowOf(service).isStoppedBySelf)
            assertNull(shadowOf(service).lastForegroundNotification)
        }
        app.repository.settings.savePairing(pairing)
        startAndCheckStopped()
        app.repository.settings.setBackgroundLink(true)
        app.repository.settings.clearPairing()
        startAndCheckStopped()
    }

    @Test
    fun `the manifest allows the service type and keeps secrets off backups and plain http`() {
        val pm = app.packageManager
        val info = pm.getPackageInfo(app.packageName, PackageManager.GET_SERVICES or PackageManager.GET_PERMISSIONS)
        val service = info.services!!.single { it.name == GrawdBackgroundService::class.java.name }
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE, service.foregroundServiceType)
        assertTrue("android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE" in info.requestedPermissions!!)
        assertTrue("android.permission.CHANGE_NETWORK_STATE" in info.requestedPermissions!!)
        val flags = info.applicationInfo!!.flags
        assertEquals(0, flags and android.content.pm.ApplicationInfo.FLAG_ALLOW_BACKUP)
        assertEquals(0, flags and android.content.pm.ApplicationInfo.FLAG_USES_CLEARTEXT_TRAFFIC)
    }

    @Test
    fun `a pairing link only opens a proposal, and only once`() {
        app.repository.settings.savePairing(pairing)
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link))
        Robolectric.buildActivity(MainActivity::class.java, intent).create()
        assertEquals("B".repeat(43), app.repository.proposedPairing.value?.pin)
        assertEquals(pairing, app.repository.settings.pairing.value)

        app.repository.rejectProposedPairing()
        Robolectric.buildActivity(MainActivity::class.java, intent).create(Bundle())
        assertNull("recreated activity", app.repository.proposedPairing.value)
        val fromRecents = Intent(intent).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        Robolectric.buildActivity(MainActivity::class.java, fromRecents).create()
        assertNull("reopened from recents", app.repository.proposedPairing.value)
    }
}
