package com.codier.aiusagegauge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Re-arms refresh after a reboot or app update. Without this, the launcher restores
 * the last painted RemoteViews snapshot (a frozen "Updated HH:mm") and nothing kicks a
 * re-render until the next periodic tick — which Doze can defer well past the interval.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "android.intent.action.QUICKBOOT_POWERON" -> {
                RefreshWorker.enqueuePeriodic(context) // fallback cadence
                RefreshAlarm.schedule(context)         // primary through-Doze cadence
                RefreshWorker.refreshNow(context)      // immediate fetch + recompose → fresh timestamp now
            }
        }
    }
}
