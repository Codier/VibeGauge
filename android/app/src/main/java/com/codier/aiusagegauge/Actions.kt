package com.codier.aiusagegauge

import android.content.Context
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.appwidget.updateAll

/** ◀ / ▶ — cycle which provider the small widget shows. */
class CycleAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val dir = parameters[DIR_PARAM] ?: 1
        val size = Usage.ORDER.size
        updateAppWidgetState(context, glanceId) { prefs ->
            val cur = prefs[PROVIDER_IDX] ?: 0
            prefs[PROVIDER_IDX] = (((cur + dir) % size) + size) % size
        }
        UsageGaugeWidget().update(context, glanceId)
    }
}

/** Tap the header — flip the wide/medium layout to the next page (wraps). */
class PageAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val pages = Usage.PAGES.size
        updateAppWidgetState(context, glanceId) { prefs ->
            val cur = prefs[PAGE_IDX] ?: 0
            prefs[PAGE_IDX] = (cur + 1) % pages
        }
        UsageGaugeWidget().update(context, glanceId)
    }
}

/**
 * Tap the widget — force a fresh fetch. Canonical Glance pattern: the action only
 * MARKS loading in Glance's own state and returns. Glance re-renders the widget
 * itself after the callback (spinner shows). The actual fetch + clearing happens in
 * RefreshWorker, which does ONE final update. No manual nested updateAll() here —
 * that fought Glance's update lifecycle and caused the stuck/"updates once" bug.
 */
class RefreshAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        updateAppWidgetState(context, glanceId) { prefs ->
            prefs[LOADING] = true
            prefs[LOADING_SINCE] = System.currentTimeMillis()
            prefs[REV] = System.currentTimeMillis()
        }
        UsageGaugeWidget().updateAll(context) // one update -> spinner shows
        RefreshWorker.refreshNow(context)     // worker fetches + clears
    }
}
