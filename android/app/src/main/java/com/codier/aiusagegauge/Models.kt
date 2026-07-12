package com.codier.aiusagegauge

import org.json.JSONObject

/** One rolling limit window (5-hour or weekly). */
data class Window(
    val pct: Int?,
    val resetsAt: String?, // ISO-8601
)

/** Five-hour + weekly pair for one rate-limit pool (Droid's "standard" or "core"). */
data class TierWindows(
    val fiveHour: Window?,
    val weekly: Window?,
)

/** Per-provider usage. DeepSeek has no windows — just a balance. */
data class ProviderUsage(
    val key: String,          // "claude" | "codex" | "deepseek"
    val label: String,        // display name
    val fiveHour: Window?,
    val weekly: Window?,
    val balance: Double?,     // deepseek only
    val currency: String?,    // deepseek only
    val error: String?,
    // Claude only: a per-model weekly cap (e.g. "Fable") layered on top of the
    // account-wide `weekly` window above. Presence toggles the dual-lane weekly zone.
    val weeklyModel: Window? = null,
    val weeklyModelLabel: String? = null,
    // Droid only: both rate-limit pools, so the widget can auto-flip to Core once
    // Standard is exhausted (see isDroidCoreActive in UsageGaugeWidget.kt) and back.
    val standard: TierWindows? = null,
    val core: TierWindows? = null,
)

data class Usage(
    val providers: List<ProviderUsage>,
    val fetchedAt: String?,
    val stale: Boolean,       // served from cache after a failed refresh
    val globalError: String?, // e.g. not configured / network down
) {
    fun provider(key: String): ProviderUsage? = providers.firstOrNull { it.key == key }

    companion object {
        val ORDER = listOf("claude", "codex", "droid", "deepseek")
        // Wide/medium layout pages: page 0 = primary three, page 1 = the rest.
        val PAGES = listOf(listOf("claude", "codex", "droid"), listOf("deepseek"))
        val LABELS = mapOf(
            "claude" to "Claude",
            "codex" to "Codex",
            "droid" to "Droid",
            "deepseek" to "DeepSeek",
        )

        fun error(message: String): Usage =
            Usage(emptyList(), null, stale = false, globalError = message)

        /** Parse the bridge's /usage JSON into our model. */
        fun parse(json: String, stale: Boolean): Usage {
            val root = JSONObject(json)
            val errors = root.optJSONObject("errors")
            val providers = ORDER.map { key ->
                val obj = root.optJSONObject(key)
                val err = errors?.optString(key, null)
                if (obj == null) {
                    ProviderUsage(key, LABELS[key] ?: key, null, null, null, null, err ?: "no data")
                } else if (key == "deepseek") {
                    ProviderUsage(
                        key = key,
                        label = LABELS[key] ?: key,
                        fiveHour = null,
                        weekly = null,
                        balance = if (obj.has("balance")) obj.optDouble("balance") else null,
                        currency = obj.optString("currency", null),
                        error = err,
                    )
                } else {
                    val weeklyModelObj = obj.optJSONObject("weekly_model")
                    ProviderUsage(
                        key = key,
                        label = LABELS[key] ?: key,
                        fiveHour = window(obj.optJSONObject("five_hour")),
                        weekly = window(obj.optJSONObject("weekly")),
                        balance = null,
                        currency = null,
                        error = err,
                        weeklyModel = weeklyModelObj?.let { window(it) },
                        weeklyModelLabel = weeklyModelObj?.optString("label", null),
                        standard = tierWindows(obj.optJSONObject("standard")),
                        core = tierWindows(obj.optJSONObject("core")),
                    )
                }
            }
            return Usage(providers, root.optString("fetched_at", null), stale, null)
        }

        private fun window(obj: JSONObject?): Window? {
            if (obj == null) return null
            val pct = if (obj.has("pct") && !obj.isNull("pct")) obj.optInt("pct") else null
            val resets = obj.optString("resets_at", null)
            return Window(pct, resets)
        }

        private fun tierWindows(obj: JSONObject?): TierWindows? {
            if (obj == null) return null
            return TierWindows(window(obj.optJSONObject("five_hour")), window(obj.optJSONObject("weekly")))
        }
    }
}
