package com.codier.aiusagegauge

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Fetches /usage from the bridge and caches the last-good result. The widget
 * always renders from cache; the worker (or a manual refresh) updates it.
 */
object UsageRepository {
    // Generous timeouts — the fetch runs in a WorkManager job (no action-window
    // limit), and the user is often behind a slow VPN/proxy. Tight timeouts here
    // were a likely cause of spurious "SYNC FAILED".
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .build()

    /** Read current state for rendering (never hits the network). */
    fun cached(context: Context): Usage {
        if (!Prefs.isConfigured(context)) {
            return Usage.error("Tap to set up")
        }
        val json = Prefs.lastJson(context)
            ?: return Usage.error(Prefs.lastError(context) ?: "No data yet")
        // Only surface SYNC FAILED after repeated failures — a single transient
        // (e.g. proxy DNS blip) keeps showing last-good data silently.
        val stale = Prefs.failCount(context) >= 2
        return try {
            Usage.parse(json, stale)
        } catch (e: Exception) {
            Usage.error("Bad data")
        }
    }

    private val clock = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)

    private fun log(context: Context, msg: String) =
        Prefs.appendFetchLog(context, "${clock.format(java.util.Date())} $msg")

    /** Network fetch; updates cache. Returns true on success. `source` tags the log
     *  so we can tell the widget-tap path (worker) apart from the in-app Test button. */
    fun refresh(context: Context, source: String = "?"): Boolean {
        val base = Prefs.baseUrl(context)
        val token = Prefs.token(context)
        if (base.isNullOrBlank() || token.isNullOrBlank()) {
            Prefs.saveError(context, "Not configured")
            log(context, "[$source] SKIP not configured")
            return false
        }
        val t0 = System.currentTimeMillis()
        return try {
            val req = Request.Builder()
                .url("$base/usage")
                .header("Authorization", "Bearer $token")
                .header("Accept", "application/json")
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                val ms = System.currentTimeMillis() - t0
                if (!resp.isSuccessful) {
                    Prefs.saveError(context, "HTTP ${resp.code}")
                    log(context, "[$source] FAIL HTTP ${resp.code} (${ms}ms)")
                    false
                } else {
                    Usage.parse(body, stale = false) // validate before caching
                    Prefs.saveSuccess(context, body, System.currentTimeMillis())
                    log(context, "[$source] OK (${ms}ms)")
                    true
                }
            }
        } catch (e: Exception) {
            val ms = System.currentTimeMillis() - t0
            val reason = "${e.javaClass.simpleName}: ${e.message ?: ""}".take(70)
            Prefs.saveError(context, e.message ?: "Network error")
            log(context, "[$source] FAIL $reason (${ms}ms)")
            false
        }
    }
}
