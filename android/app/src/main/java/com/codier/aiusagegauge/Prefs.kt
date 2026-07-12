package com.codier.aiusagegauge

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * Two stores:
 *  - "secure" (encrypted): bridge base URL + bearer token.
 *  - "cache" (plain): last-good /usage JSON + timestamps. Usage data isn't secret.
 */
object Prefs {
    private const val SECURE = "secure_config"
    private const val CACHE = "usage_cache"

    private fun secure(context: Context): SharedPreferences {
        val key = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            context,
            SECURE,
            key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    private fun cache(context: Context): SharedPreferences =
        context.getSharedPreferences(CACHE, Context.MODE_PRIVATE)

    // ---- config ----
    fun baseUrl(context: Context): String? =
        secure(context).getString("base_url", null)?.trimEnd('/')

    fun token(context: Context): String? = secure(context).getString("token", null)

    fun isConfigured(context: Context): Boolean =
        !baseUrl(context).isNullOrBlank() && !token(context).isNullOrBlank()

    fun saveConfig(context: Context, url: String, token: String) {
        secure(context).edit()
            .putString("base_url", url.trim())
            .putString("token", token.trim())
            .apply()
    }

    // ---- cache ----
    fun lastJson(context: Context): String? = cache(context).getString("json", null)

    fun lastFetchEpoch(context: Context): Long = cache(context).getLong("fetched_epoch", 0L)

    fun lastError(context: Context): String? = cache(context).getString("error", null)

    fun saveSuccess(context: Context, json: String, epoch: Long) {
        cache(context).edit()
            .putString("json", json)
            .putLong("fetched_epoch", epoch)
            .remove("error")
            .putInt("fail_count", 0)
            .apply()
    }

    fun saveError(context: Context, message: String) {
        val c = cache(context)
        c.edit()
            .putString("error", message)
            .putInt("fail_count", c.getInt("fail_count", 0) + 1)
            .apply()
    }

    /** Consecutive failed fetches — used to ride out transient (proxy DNS) blips. */
    fun failCount(context: Context): Int = cache(context).getInt("fail_count", 0)

    // ---- fetch log (definitive client-side diagnostics, viewable in ConfigActivity) ----
    fun appendFetchLog(context: Context, line: String) {
        val c = cache(context)
        val prev = c.getString("fetch_log", "").orEmpty()
        val lines = (listOf(line) + prev.split("\n")).filter { it.isNotBlank() }.take(25)
        c.edit().putString("fetch_log", lines.joinToString("\n")).apply()
    }

    fun fetchLog(context: Context): String =
        cache(context).getString("fetch_log", "")!!.ifBlank { "(no fetches logged yet)" }

    // ---- loading flag (drives the refresh spinner) ----
    fun isLoading(context: Context): Boolean {
        val prefs = cache(context)
        val since = loadingSinceEpoch(context)
        val fresh = since > 0L && System.currentTimeMillis() - since < 30_000L
        return prefs.getBoolean("loading", false) && fresh
    }

    fun loadingSinceEpoch(context: Context): Long =
        cache(context).getLong("loading_since", 0L)

    fun setLoading(context: Context, loading: Boolean) {
        cache(context).edit().putBoolean("loading", loading).apply {
            if (loading) {
                putLong("loading_since", System.currentTimeMillis())
            } else {
                remove("loading_since")
            }
        }.commit()
    }

    // ---- debug counters (ground-truth instrumentation) ----
    fun incRenderCount(context: Context): Int {
        val c = cache(context)
        val n = c.getInt("render_count", 0) + 1
        c.edit().putInt("render_count", n).commit()
        return n
    }

    fun workerRuns(context: Context): Int = cache(context).getInt("worker_runs", 0)

    fun incWorkerRuns(context: Context): Int {
        val c = cache(context)
        val n = c.getInt("worker_runs", 0) + 1
        c.edit().putInt("worker_runs", n).commit()
        return n
    }
}
