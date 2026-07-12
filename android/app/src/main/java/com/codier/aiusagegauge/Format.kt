package com.codier.aiusagegauge

import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/** Palette (ARGB ints). Dark widget surface, threshold-colored gauges. Tokens from the v2 design spec. */
object Palette {
    const val GREEN = 0xFF34D399.toInt()
    const val AMBER = 0xFFF6B33F.toInt()
    const val RED = 0xFFF5615C.toInt()

    const val SURFACE_TOP = 0xFF16181C.toInt()
    const val SURFACE_BASE = 0xFF0D0E11.toInt()
    const val HAIRLINE = 0x1AFFFFFF          // white 10%
    const val TRACK = 0x14FFFFFF             // white 8%
    const val TEXT = 0xFFF5F6F7.toInt()
    // 70% (was 50%): the secondary labels ("5-HOUR", "WEEKLY · 4d") read as blended
    // into the card at 50% -- user feedback 2026-07-06: "make them pop more".
    // Fully opaque (user feedback 2026-07-06: "text opacity 100 -- everything looking very dim").
    // Hierarchy vs the primary text now comes from size/weight only, not alpha; a light
    // gray hue (vs pure white TEXT) keeps a hint of secondary-ness without dimming.
    const val MUTED = 0xFFD3D6DB.toInt()
    const val BG = SURFACE_BASE

    // Brand tints — icon chip, and (ported from the web Liquid-Glass redesign) the
    // ring/bar color below the warning threshold, standing in for the old flat green.
    const val BRAND_CLAUDE = 0xFFD97757.toInt()
    const val BRAND_CODEX = 0xFF1BC79C.toInt()
    const val BRAND_DROID = 0xFF9A7CF7.toInt()
    const val BRAND_DEEPSEEK = 0xFF7C93FF.toInt()

    fun brand(key: String): Int = when (key) {
        "claude" -> BRAND_CLAUDE
        "codex" -> BRAND_CODEX
        "droid" -> BRAND_DROID
        "deepseek" -> BRAND_DEEPSEEK
        else -> BRAND_CLAUDE
    }

    const val DOT = 0x57FFFFFF                // threshold dots (dark) ~34% white

    // Droid Core fallback accent -- a lightened/deepened tint of the Droid brand hue used
    // ONLY for the dashed "faded/borrowed" cues (CORE tag border+text+glyph), distinct from
    // the base brand purple used everywhere else on the tile (tile chrome, ring, bars).
    // Exact hexes from the design handoff redlines, not derived from a formula.
    const val DROID_CORE_ACCENT = 0xFFC9BEFF.toInt()
    const val DROID_CORE_ACCENT_LIGHT = 0xFF634AC0.toInt()
    fun droidCoreAccent(light: Boolean) = if (light) DROID_CORE_ACCENT_LIGHT else DROID_CORE_ACCENT

    /** Ring TRACK in the provider's own hue (web version's pastel full-circle look)
     *  instead of neutral gray -- low alpha so the brand-colored fill arc still reads
     *  as the datum on top of it. */
    fun brandTrack(brand: Int, light: Boolean): Int =
        (brand and 0x00FFFFFF) or (if (light) 0x47000000 else 0x3D000000)

    /** The big in-ring % number: the raw brand hues read washed-out as TEXT on the
     *  light card (they're tuned as accents, not type), so deepen them ~20% there.
     *  Dark theme keeps the raw hue -- it already pops on the dark surface. */
    fun numColor(c: Int, light: Boolean): Int {
        if (!light) return c
        val f = 0.8f
        val r = (((c shr 16) and 0xFF) * f).toInt()
        val g = (((c shr 8) and 0xFF) * f).toInt()
        val b = ((c and 0xFF) * f).toInt()
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    // ---- Light theme tokens (design "Light + Day–Night" spec) ----
    const val L_TEXT = 0xFF181B20.toInt()
    const val L_MUTED = 0xFF3C424B.toInt()    // opaque dark gray (see MUTED)
    const val L_TRACK = 0x17000000            // black ~9%
    const val L_HAIRLINE = 0x14000000         // black ~8%
    const val L_DOT = 0x57181B20              // ink ~34%
    const val L_GREEN = 0xFF22B37E.toInt()
    const val L_AMBER = 0xFFE39A21.toInt()
    const val L_RED = 0xFFE4483F.toInt()

    // ---- theme-aware getters (light = daytime) ----
    fun text(light: Boolean) = if (light) L_TEXT else TEXT
    fun muted(light: Boolean) = if (light) L_MUTED else MUTED
    fun track(light: Boolean) = if (light) L_TRACK else 0x1AFFFFFF
    fun hairline(light: Boolean) = if (light) L_HAIRLINE else HAIRLINE
    fun dot(light: Boolean) = if (light) L_DOT else DOT

    /** green < 70, amber 70–89, red >= 90 (of % used), per theme. */
    fun forPct(pct: Int, light: Boolean = false): Int = when {
        pct >= 90 -> if (light) L_RED else RED
        pct >= 70 -> if (light) L_AMBER else AMBER
        else -> if (light) L_GREEN else GREEN
    }

    /** Same 70/90 severity thresholds, but the "comfortably under limit" tier uses the
     *  provider's own brand color instead of a flat green (ported from the web redesign). */
    fun forPctBrand(pct: Int, light: Boolean, brand: Int): Int = when {
        pct >= 90 -> if (light) L_RED else RED
        pct >= 70 -> if (light) L_AMBER else AMBER
        else -> brand
    }
}

object Format {
    /** "resets in 3h 12m" / "in 2d 4h" / "now". Null-safe. */
    fun countdown(resetsAt: String?): String {
        val target = parseInstant(resetsAt) ?: return ""
        val now = Instant.now()
        var secs = ChronoUnit.SECONDS.between(now, target)
        if (secs <= 0) return "resetting…"
        val days = secs / 86_400; secs %= 86_400
        val hours = secs / 3_600; secs %= 3_600
        val mins = secs / 60
        val body = when {
            days > 0 -> "${days}d ${hours}h"
            hours > 0 -> "${hours}h ${mins}m"
            else -> "${mins}m"
        }
        return "resets in $body"
    }

    /** Compact "3h 12m" / "2d 6h" / "5m" with no prefix. Empty if unknown/passed. */
    fun short(resetsAt: String?): String {
        val target = parseInstant(resetsAt) ?: return ""
        var secs = ChronoUnit.SECONDS.between(Instant.now(), target)
        if (secs <= 0) return "now"
        val days = secs / 86_400; secs %= 86_400
        val hours = secs / 3_600; secs %= 3_600
        val mins = secs / 60
        return when {
            days > 0 -> "${days}d ${hours}h"
            hours > 0 -> "${hours}h ${mins}m"
            else -> "${mins}m"
        }
    }

    private fun parseInstant(s: String?): Instant? {
        if (s.isNullOrBlank()) return null
        return try {
            OffsetDateTime.parse(s).toInstant()
        } catch (e: Exception) {
            try {
                Instant.parse(s)
            } catch (e2: Exception) {
                null
            }
        }
    }

    /** "just now" / "5m ago" / "2h ago" from an epoch-millis timestamp. */
    fun ago(epochMillis: Long): String {
        if (epochMillis <= 0) return "never"
        var secs = (System.currentTimeMillis() - epochMillis) / 1000
        if (secs < 45) return "just now"
        val mins = secs / 60
        if (mins < 60) return "${mins}m ago"
        val hours = mins / 60
        if (hours < 24) return "${hours}h ago"
        return "${hours / 24}d ago"
    }

    /** Weekly-reset format for the tight inline slot: a single "5d" when a day or
     *  more remains (days-precision is plenty that far out), but "2h 30m" / "50m"
     *  once it's under a day so the last hours read precisely. */
    fun coarse(resetsAt: String?): String {
        val target = parseInstant(resetsAt) ?: return ""
        var secs = ChronoUnit.SECONDS.between(Instant.now(), target)
        if (secs <= 0) return "now"
        val days = secs / 86_400
        if (days > 0) return "${days}d"
        val hours = secs / 3_600; secs %= 3_600
        val mins = secs / 60
        return if (hours > 0) "${hours}h${mins}m" else "${mins}m"
    }

    private val clock = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())

    fun clockOf(epochMillis: Long): String =
        if (epochMillis <= 0) "—" else clock.format(Instant.ofEpochMilli(epochMillis))
}
