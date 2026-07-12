package com.codier.aiusagegauge

import android.content.Context
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.appwidget.updateAll
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** Clears the LOADING flag in Glance state on every widget instance, then re-renders once. */
private suspend fun clearLoadingAndRender(ctx: Context) {
    val ids = GlanceAppWidgetManager(ctx).getGlanceIds(UsageGaugeWidget::class.java)
    for (id in ids) {
        updateAppWidgetState(ctx, id) {
            it[LOADING] = false
            it[REV] = System.currentTimeMillis() // force Glance to see changed state → real redraw
        }
        UsageGaugeWidget().update(ctx, id) // per-id update (more reliable than a bare updateAll)
    }
}

class RefreshWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val ctx = applicationContext
        val source = inputData.getString("source") ?: "bg"
        try {
            // up to 3 attempts with backoff — rides out a transient blip / proxy DNS hiccup
            var ok = UsageRepository.refresh(ctx, source)
            var attempt = 1
            while (!ok && attempt < 3) {
                delay(1500L * attempt)
                ok = UsageRepository.refresh(ctx, "$source-retry$attempt")
                attempt++
            }
        } finally {
            delay(500) // keep the spinner visible briefly even if the fetch was instant
            Prefs.incWorkerRuns(ctx) // debug: prove the worker actually ran
            clearLoadingAndRender(ctx)
        }
        Result.success()
    }

    companion object {
        private const val PERIODIC = "usage_refresh_periodic"
        private const val ONESHOT = "usage_refresh_now"
        private const val LOADING_TIMEOUT = "usage_refresh_loading_timeout"

        fun enqueuePeriodic(context: Context) {
            val req = PeriodicWorkRequestBuilder<RefreshWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInputData(workDataOf("source" to "periodic"))
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC,
                ExistingPeriodicWorkPolicy.KEEP,
                req,
            )
        }

        fun refreshNow(context: Context) {
            val req = OneTimeWorkRequestBuilder<RefreshWorker>()
                .setInputData(workDataOf("source" to "tap"))
                .build()
            // KEEP (not REPLACE): a rapid second tap must not cancel an in-flight
            // fetch before it can save — that caused "spinner cycles but never updates".
            WorkManager.getInstance(context).enqueueUniqueWork(
                ONESHOT,
                ExistingWorkPolicy.KEEP,
                req,
            )
            enqueueLoadingTimeout(context)
        }

        // Backstop: if the fetch worker never runs / dies, force-clear the spinner after 30s.
        fun enqueueLoadingTimeout(context: Context) {
            val req = OneTimeWorkRequestBuilder<ClearLoadingWorker>()
                .setInitialDelay(30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                LOADING_TIMEOUT,
                ExistingWorkPolicy.REPLACE,
                req,
            )
        }
    }
}

class ClearLoadingWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        clearLoadingAndRender(applicationContext)
        Result.success()
    }
}
