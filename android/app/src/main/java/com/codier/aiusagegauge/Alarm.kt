package com.codier.aiusagegauge

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * AlarmManager-driven auto-refresh. WorkManager periodic work is only "best effort" and
 * Android defers it hard under Doze / battery-saver (we saw the widget sit ~30 min+ stale).
 * `setAndAllowWhileIdle` fires *through* Doze on a real ~15-min cadence without needing the
 * SCHEDULE_EXACT_ALARM permission. It's one-shot, so the receiver re-arms it on every fire.
 * WorkManager stays enqueued as a belt-and-suspenders fallback.
 */
object RefreshAlarm {
    private const val ACTION = "com.codier.aiusagegauge.REFRESH_ALARM"
    private const val INTERVAL_MS = 15 * 60 * 1000L

    private fun pending(context: Context): PendingIntent {
        val intent = Intent(context, RefreshAlarmReceiver::class.java).setAction(ACTION)
        return PendingIntent.getBroadcast(
            context, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /** Arm the next through-Doze wakeup ~15 min out. Safe to call repeatedly (replaces). */
    fun schedule(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val at = System.currentTimeMillis() + INTERVAL_MS
        try {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending(context))
        } catch (e: Exception) {
            // never crash the receiver over a scheduling hiccup
        }
    }

    fun cancel(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        am.cancel(pending(context))
    }
}

class RefreshAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        RefreshWorker.refreshNow(context) // fetch + repaint
        RefreshAlarm.schedule(context)    // re-arm for the next interval (one-shot alarm)
    }
}
