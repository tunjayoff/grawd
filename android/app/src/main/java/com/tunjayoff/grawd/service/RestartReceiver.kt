package com.tunjayoff.grawd.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.tunjayoff.grawd.GrawdApp

/** Restores the background link after the phone was restarted or the app updated, both of which end it. */
class RestartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val settings = (context.applicationContext as GrawdApp).repository.settings
        if (settings.backgroundLink.value && settings.pairing.value.isPaired) GrawdBackgroundService.restore(context)
    }
}
