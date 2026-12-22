package com.tunjayoff.grawd

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import com.tunjayoff.grawd.data.GrawdRepository
import com.tunjayoff.grawd.service.NotificationCoordinator
import com.tunjayoff.grawd.ui.theme.AppStrings

class GrawdApp : Application() {
    lateinit var repository: GrawdRepository
        private set

    lateinit var notificationCoordinator: NotificationCoordinator
        private set

    override fun onCreate() {
        super.onCreate()
        repository = GrawdRepository(this)
        createNotificationChannels(AppStrings.resolve(repository.settings.language.value))
        notificationCoordinator = NotificationCoordinator(this, repository).also { it.start() }
    }

    private fun createNotificationChannels(strings: AppStrings) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_LINK,
                strings.linkChannelName,
                // Android adds a second, louder notification of its own when a service uses less than this
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = strings.linkChannelDescription
                setShowBadge(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ALERTS,
                strings.alertsChannelName,
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = strings.alertsChannelDescription
            }
        )
    }

    companion object {
        const val CHANNEL_LINK = "grawd_link"
        const val CHANNEL_ALERTS = "grawd_alerts"
    }
}
