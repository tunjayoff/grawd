package com.tunjayoff.grawd.service

import android.annotation.SuppressLint
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.tunjayoff.grawd.GrawdApp
import com.tunjayoff.grawd.MainActivity
import com.tunjayoff.grawd.R
import com.tunjayoff.grawd.ui.theme.AppStrings

/**
 * Keeps the process, and with it the connection held by the repository, alive while the app is in the
 * background. Off by default: it comes with a permanent notification. Without it alerts arrive only for as
 * long as Android lets the app run.
 */
class GrawdBackgroundService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val settings = (application as GrawdApp).repository.settings
        // The system can restart the service after the setting was changed; end it before a notification appears
        if (!settings.backgroundLink.value || !settings.pairing.value.isPaired) {
            stopSelf()
            return START_NOT_STICKY
        }
        val notification = buildNotification(AppStrings.resolve(settings.language.value))
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, foregroundType())
        } catch (e: IllegalStateException) {
            // Android 12+ may refuse a restart from the background; opening the app starts the service again
            if (!isStartNotAllowed(e)) throw e
            Log.w(TAG, "Background link could not be restarted", e)
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    private fun foregroundType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0

    private fun isStartNotAllowed(e: IllegalStateException): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && e is ForegroundServiceStartNotAllowedException

    private fun buildNotification(strings: AppStrings): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            NOTIFICATION_ID,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, GrawdApp.CHANNEL_LINK)
            .setSmallIcon(R.drawable.ic_stat_grawd)
            .setContentTitle(strings.linkNotifTitle)
            .setContentText(strings.linkNotifBody)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    companion object {
        const val EXTRA_SESSION_ID = "open_session_id"
        private const val NOTIFICATION_ID = 1003
        private const val TAG = "GrawdBackgroundService"

        /** Whether Android leaves the connection alone while the phone sleeps. Otherwise alerts wait until it wakes up. */
        fun isExemptFromSleep(context: Context): Boolean =
            context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)

        /** Android's own question, which the user can decline. */
        @SuppressLint("BatteryLife") // Being reachable while the phone sleeps is what this option is for
        fun askForSleepExemption(context: Context) {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
            try {
                context.startActivity(intent)
            } catch (e: ActivityNotFoundException) {
                Log.w(TAG, "This device has no battery exemption", e)
            }
        }

        /** Xiaomi starts an app after a reboot or an update only with a permission of its own, and does not tell whether it is given. */
        val needsAutostart: Boolean get() = Build.MANUFACTURER.equals("Xiaomi", ignoreCase = true)

        fun openAutostartSettings(context: Context) {
            try {
                context.startActivity(Intent("miui.intent.action.OP_AUTO_START").addCategory(Intent.CATEGORY_DEFAULT))
            } catch (e: ActivityNotFoundException) {
                Log.w(TAG, "This device has no autostart settings", e)
            }
        }

        /** For the two moments in which Android lets an invisible app start a foreground service. */
        fun restore(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, GrawdBackgroundService::class.java))
            } catch (e: IllegalStateException) {
                Log.w(TAG, "Background link waits until the app is opened", e)
            }
        }

        /**
         * Must be called while the app is visible. That allows a plain start, which unlike startForegroundService
         * does not crash the app when the service is stopped again before it got to run.
         */
        fun setEnabled(context: Context, enabled: Boolean) {
            val intent = Intent(context, GrawdBackgroundService::class.java)
            if (!enabled) {
                context.stopService(intent)
                return
            }
            try {
                context.startService(intent)
            } catch (e: IllegalStateException) {
                Log.w(TAG, "Background link can only be started while the app is visible", e)
            }
        }
    }
}
