package com.codier.aiusagegauge

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.CircularProgressIndicator
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import android.content.res.Configuration

val PROVIDER_IDX = intPreferencesKey("provider_idx")
// Which page the wide/medium layout shows (0 = Claude/Codex/Droid, 1 = DeepSeek).
val PAGE_IDX = intPreferencesKey("page_idx")
// Loading lives in Glance's OWN state (not a side SharedPreferences) so it's
// atomic with the widget's render pipeline.
val LOADING = booleanPreferencesKey("loading")
val LOADING_SINCE = longPreferencesKey("loading_since")
// Version nonce in Glance's OWN state. Usage data lives in a separate store, so
// Glance would coalesce updateAll() as "no state change" and skip the redraw.
// Bumping REV on every refresh forces a real recomposition + RemoteViews push.
val REV = longPreferencesKey("rev")
val DIR_PARAM = ActionParameters.Key<Int>("dir")

private fun cp(argb: Int) = ColorProvider(Color(argb))

/** Every font size in this widget goes through here instead of a raw `.sp` literal.
 *  Root cause of a real clipping bug (confirmed by rendering at fontScale 1.15/1.3 in the
 *  test harness, reproducing exactly what a device screenshot showed): RemoteViews text
 *  sizes set via COMPLEX_UNIT_SP are NOT resolved at compose time -- they're re-resolved by
 *  the HOST LAUNCHER's process when the RemoteViews is actually inflated, using the live
 *  system font-scale at that moment. A phone with an accessibility "Large text" setting on
 *  silently grows every sp value in this fixed-grid widget with zero margin to absorb it.
 *  Dividing the desired size by the current fontScale bakes in a compensating factor so the
 *  launcher's later re-multiplication cancels out, keeping the rendered size constant
 *  regardless of the device's text-size setting -- standard technique for fixed-size
 *  RemoteViews/AppWidget content where layout genuinely cannot reflow. */
@androidx.compose.runtime.Composable
private fun nsp(desired: Number): androidx.compose.ui.unit.TextUnit {
    val fontScale = LocalContext.current.resources.configuration.fontScale
    return (desired.toFloat() / fontScale).sp
}

/** Light theme when the system is NOT in night mode (follows the system Light/Dark
 *  setting, incl. scheduled dark mode). */
private fun isSystemLight(context: Context): Boolean {
    val night = (context.resources.configuration.uiMode and
        Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    return !night
}

class UsageGaugeWidget : GlanceAppWidget() {

    override val stateDefinition = PreferencesGlanceStateDefinition

    companion object {
        val SMALL = DpSize(110.dp, 110.dp)
        // MEDIUM catches "wide but short/narrow" cells — e.g. a foldable cover-screen
        // 4×2 placement that isn't tall/wide enough to hit the WIDE bucket. Still shows
        // all three provider cards. Two heights so the ring can grow to fill a taller
        // cell instead of floating with dead space around it.
        val MEDIUM = DpSize(200.dp, 96.dp)
        val MEDIUM_TALL = DpSize(200.dp, 128.dp)
        val WIDE = DpSize(300.dp, 140.dp)
        // Fold-ladder buckets. the test foldable's unfolded inner screen reports a cell that is
        // ~255-299dp wide (debug readout snapped to 200x128, i.e. width < 300), while
        // the cover screen reports >= 300x140. Without these, the unfolded cell falls
        // all the way back to the 200dp-wide tier: small ring + reset day dropped.
        // Widths capped at 280 and heights at 148 so no ladder bucket can ever beat
        // WIDE (300x140) on area for a cell where WIDE fits -- the cover screen's
        // approved look must keep snapping to exactly 300x140.
        val FOLD_LADDER = setOf(
            DpSize(255.dp, 128.dp), DpSize(280.dp, 128.dp),
            DpSize(255.dp, 138.dp), DpSize(280.dp, 138.dp),
            DpSize(255.dp, 148.dp), DpSize(280.dp, 148.dp),
        )

        // Test-only render seams (headless screenshot test).
        @Volatile var previewUsage: Usage? = null
        @Volatile var previewLoading: Boolean = false
        @Volatile var previewIdx: Int = 0
        @Volatile var previewPage: Int = 0
        @Volatile var previewUpdated: Long = 0L
        @Volatile var previewLight: Boolean? = null
    }

    override val sizeMode = SizeMode.Responsive(setOf(SMALL, MEDIUM, MEDIUM_TALL, WIDE) + FOLD_LADDER)

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent {
            // Read EVERYTHING inside the composition. `rev` (Glance state) is the
            // reactive trigger: a refresh bumps REV -> recompose -> we re-read the
            // freshly-cached usage. Reading it in provideGlance (outside) captured a
            // stale snapshot that never updated — that was the real bug.
            val ctx = LocalContext.current
            val state = currentState<Preferences>()
            val rev = state[REV] ?: 0L
            val preview = previewUsage
            val usage = preview ?: usageFor(ctx, rev)
            val updated = if (preview != null) previewUpdated else Prefs.lastFetchEpoch(ctx)
            val light = previewLight ?: isSystemLight(ctx)
            val errText = if (preview != null) null else Prefs.lastError(ctx)
            val idx = if (preview != null) previewIdx else (state[PROVIDER_IDX] ?: 0)
            val page = ((if (preview != null) previewPage else (state[PAGE_IDX] ?: 0)) % Usage.PAGES.size + Usage.PAGES.size) % Usage.PAGES.size
            val loading = if (preview != null) previewLoading else {
                val raw = state[LOADING] ?: false
                val since = state[LOADING_SINCE] ?: 0L
                raw && (System.currentTimeMillis() - since < 30_000L)
            }
            val size = LocalSize.current
            when {
                // 3 tiles need real room for the glass redesign's tinted tile padding + glow
                // rings + weekly bar. Confirmed by rendering: MEDIUM_TALL height (128dp) fits
                // cleanly; anything shorter clips the weekly row or overlaps the ring number
                // no matter how far ring/padding get squeezed. Only the MEDIUM_TALL-or-taller
                // tier uses the 3-tile view; anything shorter falls back to the single-card
                // cycling view instead of a broken 3-up squeeze.
                //
                // There used to be a separate "generous" branch for size.width/height >=
                // the WIDE bucket's own declared minimum (300x140), using a bigger ringDp=62
                // and roomier padding. That branch was NEVER actually safe: Glance's
                // SizeMode.Responsive snaps LocalSize.current to exactly one of the declared
                // bucket DpSizes, so on a real device whose 4x2 widget cell resolves to
                // exactly WIDE's own minimum (confirmed live via a debug readout: the test device
                // reported precisely "300x140dp"), that branch's own untested boundary was
                // the ONLY size it could ever actually render at -- and at that exact size,
                // ringDp=62 + the roomier padding left no vertical room for the weekly row,
                // which silently clipped off-screen with zero visual trace (confirmed by
                // reproducing pixel-for-pixel in the render harness at DpSize(300, 140)).
                // The tuned params below were already confirmed safe at MEDIUM_TALL's smaller
                // 200x128 minimum, so they have more than enough room at WIDE's 300x140 --
                // just reuse them for the WIDE bucket too instead of a second, riskier tier.
                size.width >= MEDIUM.width && size.height >= MEDIUM_TALL.height ->
                    WideLayout(
                        usage, updated, loading, light, errText, page = page,
                        // Ring is the centerpiece. The cell overlays three full-size layers
                        // (chip top, ring DEAD-CENTER on both axes, weekly bottom), so the
                        // ring's position is exact and its size is bounded only by overlap
                        // with the chip/weekly layers at the bucket minimum.
                        // WIDE (>=300x140) is the approved cover-screen look: EXACTLY 76,
                        // do not change. The fold-ladder tier scales the ring off the
                        // snapped bucket: height (h-64 reproduces 76 at h=140) capped by
                        // the per-tile inner width so the ring can't outgrow its tile.
                        ringDp = run {
                            val w = size.width.value.toInt()
                            val h = size.height.value.toInt()
                            when {
                                w >= 300 -> if (h >= 140) 76 else 56
                                w >= 255 -> minOf(h - 68, (w - 38) / 3 - 8).coerceIn(56, 78)
                                else -> 56
                            }
                        },
                        outerPad = 6, colPad = 5, sidePad = 14,
                        tilePadH = 4, tilePadTop = 2, tilePadBottom = 2,
                        showLabel = false,
                        // Only genuinely narrow (sub-255dp) widths get tight mode ("WEEKLY ·
                        // 1d 96%" doesn't fit a ~46dp tile). The fold-ladder tier's >=64dp
                        // tiles fit the full weekly row incl. reset day -- render-verified
                        // at the exact 255x128 bucket minimum.
                        tight = size.width.value < 255,
                    )
                else ->
                    SmallLayout(usage, idx, updated, loading, light, errText)
            }
        }
    }
}

/** Re-reads cached usage; `rev` param just makes the read depend on the recompose key. */
private fun usageFor(context: Context, @Suppress("UNUSED_PARAMETER") rev: Long): Usage =
    UsageRepository.cached(context)

// ---------------------------------------------------------------- helpers
private fun pxOf(context: Context, dp: Int): Int =
    (dp * context.resources.displayMetrics.density).toInt().coerceAtLeast(1)

private fun iconRes(key: String, light: Boolean): Int = when (key) {
    "claude" -> if (light) R.drawable.ic_provider_claude_light else R.drawable.ic_provider_claude
    "codex" -> if (light) R.drawable.ic_provider_openai_light else R.drawable.ic_provider_openai
    "droid" -> if (light) R.drawable.ic_provider_droid_light else R.drawable.ic_provider_droid
    "deepseek" -> if (light) R.drawable.ic_provider_deepseek_light else R.drawable.ic_provider_deepseek
    else -> if (light) R.drawable.ic_provider_claude_light else R.drawable.ic_provider_claude
}

private fun chipRes(key: String, light: Boolean): Int = when (key) {
    "claude" -> if (light) R.drawable.chip_claude_light else R.drawable.chip_claude
    "codex" -> if (light) R.drawable.chip_codex_light else R.drawable.chip_codex
    "droid" -> if (light) R.drawable.chip_droid_light else R.drawable.chip_droid
    "deepseek" -> if (light) R.drawable.chip_deepseek_light else R.drawable.chip_deepseek
    else -> if (light) R.drawable.chip_claude_light else R.drawable.chip_claude
}

private fun cardRes(light: Boolean) = if (light) R.drawable.card_surface_light else R.drawable.card_surface

// Per-provider tinted "bento" tile -- theme-independent, same as the web version's tileVars().
private fun tileRes(key: String): Int = when (key) {
    "claude" -> R.drawable.tile_claude
    "codex" -> R.drawable.tile_codex
    "droid" -> R.drawable.tile_droid
    "deepseek" -> R.drawable.tile_deepseek
    else -> R.drawable.tile_claude
}

// Droid tile chrome while the Core fallback is active -- unlike tileRes() this IS
// theme-aware, since the dashed border/fill color is the light-deepened brand hue.
private fun tileCoreRes(light: Boolean) = if (light) R.drawable.tile_droid_core_light else R.drawable.tile_droid_core

private fun coreTagRes(light: Boolean) = if (light) R.drawable.core_tag_bg_light else R.drawable.core_tag_bg

private fun droidOutlineRes(light: Boolean) = if (light) R.drawable.ic_provider_droid_outline_light else R.drawable.ic_provider_droid_outline

/** Mirrors the web's isDroidCoreActive(): once Standard hits 100% on either window, the
 *  tile should read from Core instead. Reverts automatically once Standard has headroom.
 *  Fallback for older bridges that don't return standard/core blocks: infer from the
 *  top-level five_hour/weekly fields (which are Standard's numbers on those bridges). */
private fun isDroidCoreActive(p: ProviderUsage): Boolean {
    val std = p.standard
    if (std != null) {
        val five = std.fiveHour?.pct
        val wk = std.weekly?.pct
        return (five != null && five >= 100) || (wk != null && wk >= 100)
    }
    val five = p.fiveHour?.pct
    val wk = p.weekly?.pct
    return (five != null && five >= 100) || (wk != null && wk >= 100)
}

private fun currencySymbol(code: String?): String = when (code?.uppercase()) {
    "CNY", "RMB" -> "¥"
    "USD" -> "$"
    "EUR" -> "€"
    else -> (code?.plus(" ")) ?: ""
}

private fun money(v: Double): String = String.format("%.2f", v)

@androidx.compose.runtime.Composable
private fun tag(light: Boolean) = TextStyle(color = cp(Palette.muted(light)), fontSize = nsp(9), fontWeight = FontWeight.Bold)
@androidx.compose.runtime.Composable
private fun meta(light: Boolean) = TextStyle(color = cp(Palette.muted(light)), fontSize = nsp(10), fontWeight = FontWeight.Medium)
private fun amber(light: Boolean) = if (light) Palette.L_AMBER else Palette.AMBER
private fun green(light: Boolean) = if (light) Palette.L_GREEN else Palette.GREEN

private fun cardModifier(light: Boolean) = GlanceModifier.fillMaxSize()
    .background(ImageProvider(cardRes(light)))

// ---------------------------------------------------------------- Wide
@androidx.compose.runtime.Composable
private fun WideLayout(
    usage: Usage,
    updated: Long,
    loading: Boolean,
    light: Boolean,
    errText: String? = null,
    ringDp: Int = 62,
    outerPad: Int = 14,
    colPad: Int = 8,
    page: Int = 0,
    sidePad: Int = 20,
    // Per-provider "bento" tile padding, ported from the web's .cell{padding:18px 14px 14px}
    // scaled down to widget dp -- separate from colPad, which is now a pure GAP between
    // tiles (the hairline divider is gone; tiles carry their own tinted border instead).
    tilePadH: Int = 9,
    tilePadTop: Int = 11,
    tilePadBottom: Int = 9,
    // PLABEL (provider name text) was ported from the web version but pulled back out:
    // it repeatedly overflowed real/edge cell sizes my render harness didn't happen to
    // cover (MEDIUM bucket, narrow MEDIUM_TALL width, and the actual WIDE-bucket test device)
    // by costing a full text line + spacer on every tile. The chip + tinted tile color
    // already identify the provider without that risk -- default OFF everywhere now.
    showLabel: Boolean = false,
    tight: Boolean = false,
) {
    val pages = Usage.PAGES.size
    val keys = Usage.PAGES.getOrElse(page) { Usage.PAGES[0] }
    Box(
        modifier = cardModifier(light)
            .clickable(actionRunCallback<RefreshAction>())
            .padding(start = sidePad.dp, end = sidePad.dp,
                top = outerPad.dp, bottom = outerPad.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (usage.globalError != null) {
            SetupHint(usage.globalError, light)
            return@Box
        }
        Column(modifier = GlanceModifier.fillMaxSize()) {
            // Overlay header so the page pill centers to the FULL width, independent of
            // the (unequal-width) label and timestamp flanks. Tapping the header pages;
            // body tap = refresh.
            val headerMod = GlanceModifier.fillMaxWidth().let {
                if (pages > 1) it.clickable(actionRunCallback<PageAction>()) else it
            }
            // Three independent full-width layers, each self-centering its own content, so
            // the pill is pinned to the true center and CANNOT be pushed by the timestamp/
            // spinner width changing (loading ↔ updated).
            Box(modifier = headerMod, contentAlignment = Alignment.Center) {
                Box(modifier = GlanceModifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                    Text("AI USAGE", style = tag(light))
                }
                // fixed-height slot: swap timestamp↔spinner in place so the header never reflows
                Box(modifier = GlanceModifier.fillMaxWidth().height(16.dp), contentAlignment = Alignment.CenterEnd) {
                    if (loading) RefreshSpinner(light) else RefreshStatus(usage, updated, light)
                }
                if (pages > 1) {
                    Box(modifier = GlanceModifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        PageDots(page, pages, light)
                    }
                }
            }
            Spacer(GlanceModifier.height(4.dp))
            if (usage.stale) ErrorStrip(light, errText)
            // Per-tile inner width (for aspect-correct bar bitmaps): the snapped widget
            // width minus card side padding and inter-tile gaps, split 3 ways, minus the
            // tile's own horizontal padding.
            val tileInnerDp = ((LocalSize.current.width.value - 2 * sidePad - 2 * colPad) / 3 - 2 * tilePadH).toInt()
            Row(modifier = GlanceModifier.fillMaxWidth().defaultWeight()) {
                keys.forEachIndexed { i, key ->
                    val p = usage.provider(key)
                    val tileBg = if (key == "droid" && p != null && isDroidCoreActive(p)) tileCoreRes(light) else tileRes(key)
                    Box(
                        modifier = GlanceModifier.defaultWeight().fillMaxHeight()
                            .background(ImageProvider(tileBg))
                            .padding(start = tilePadH.dp, end = tilePadH.dp,
                                top = tilePadTop.dp, bottom = tilePadBottom.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (p != null) ProviderCell(p, ringDp = ringDp, compact = true, light = light, tight = tight, weeklyCountdown = true, showLabel = showLabel, fillHeight = true, barWidthDp = tileInnerDp)
                    }
                    if (i < keys.size - 1) Spacer(GlanceModifier.width(colPad.dp))
                }
            }
        }
    }
}

@androidx.compose.runtime.Composable
private fun PageDots(page: Int, pages: Int, light: Boolean) {
    // A padded pill so it's an obvious, easy-to-hit tap target (widgets can't swipe).
    Box(
        modifier = GlanceModifier
            .background(ImageProvider(if (light) R.drawable.pager_pill_light else R.drawable.pager_pill))
            .clickable(actionRunCallback<PageAction>())
            .padding(horizontal = 16.dp, vertical = 2.dp), // wide + short: big hit area, no header growth
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            for (i in 0 until pages) {
                Text(
                    if (i == page) "●" else "○",
                    style = TextStyle(
                        color = cp(if (i == page) Palette.text(light) else Palette.muted(light)),
                        fontSize = nsp(10),
                    ),
                )
                if (i < pages - 1) Spacer(GlanceModifier.width(6.dp))
            }
        }
    }
}

@androidx.compose.runtime.Composable
private fun RefreshStatus(usage: Usage, updated: Long, light: Boolean) {
    if (usage.stale) {
        Text("SYNC FAILED", style = meta(light).copy(color = cp(amber(light))))
    } else {
        Text("Updated ${Format.clockOf(updated)}", style = meta(light))
    }
}

@androidx.compose.runtime.Composable
private fun ErrorStrip(light: Boolean, errText: String? = null) {
    Row(
        modifier = GlanceModifier
            .fillMaxWidth()
            .background(Color(0x22F0B84B))
            .padding(horizontal = 6.dp, vertical = 2.dp)
            .clickable(actionRunCallback<RefreshAction>()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(errText?.take(40)?.let { "Failed: $it" } ?: "Refresh failed",
            style = TextStyle(color = cp(amber(light)), fontSize = nsp(9), fontWeight = FontWeight.Bold), maxLines = 1)
        Spacer(GlanceModifier.defaultWeight())
        Text("Tap to retry", style = TextStyle(color = cp(Palette.muted(light)), fontSize = nsp(8)), maxLines = 1)
    }
}

@androidx.compose.runtime.Composable
private fun RefreshSpinner(light: Boolean) {
    CircularProgressIndicator(
        modifier = GlanceModifier.size(16.dp),
        color = cp(green(light)),
    )
}

// ---------------------------------------------------------------- Small
@androidx.compose.runtime.Composable
private fun SmallLayout(usage: Usage, idx: Int, updated: Long, loading: Boolean, light: Boolean, errText: String? = null) {
    val size = LocalSize.current
    val tight = size.height <= 120.dp
    // Whole-card refresh target (per-card clickable removed); chevrons override in their zones.
    Box(modifier = cardModifier(light).clickable(actionRunCallback<RefreshAction>()), contentAlignment = Alignment.Center) {
        if (usage.globalError != null) {
            SetupHint(usage.globalError, light)
            return@Box
        }
        val order = Usage.ORDER
        val cur = ((idx % order.size) + order.size) % order.size
        val p = usage.provider(order[cur])

        Column(
            modifier = GlanceModifier.fillMaxSize()
                .padding(horizontal = 12.dp, vertical = if (tight) 6.dp else 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (p != null) ProviderChip(p.key, p.label, sizeDp = if (tight) 24 else 28, glyphDp = if (tight) 15 else 17, light = light)
                Spacer(GlanceModifier.defaultWeight())
                // swap dots↔spinner in place; the chip fixes the row height so nothing reflows
                if (loading) {
                    RefreshSpinner(light)
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        order.indices.forEach { i ->
                            Text(if (i == cur) "●" else "○",
                                style = TextStyle(color = cp(if (i == cur) Palette.text(light) else Palette.muted(light)), fontSize = nsp(if (tight) 7 else 8)))
                            if (i < order.size - 1) Spacer(GlanceModifier.width(3.dp))
                        }
                    }
                }
            }
            Spacer(GlanceModifier.height(if (tight) 4.dp else 8.dp))
            if (p != null) {
                ProviderCell(p, ringDp = if (tight) 60 else 78, compact = false, tight = tight, showChip = false, weeklyCountdown = true, light = light,
                    barWidthDp = (size.width.value - 24).toInt())
            }
            if (usage.stale) {
                Spacer(GlanceModifier.height(if (tight) 1.dp else 3.dp))
                Text(errText?.take(28)?.let { "Failed: $it" } ?: "Refresh failed · tap to retry",
                    style = TextStyle(color = cp(amber(light)), fontSize = nsp(if (tight) 8 else 10), fontWeight = FontWeight.Medium), maxLines = 1)
            }
        }
        Box(modifier = GlanceModifier.fillMaxSize(), contentAlignment = Alignment.CenterStart) { Chevron(-1, light) }
        Box(modifier = GlanceModifier.fillMaxSize(), contentAlignment = Alignment.CenterEnd) { Chevron(1, light) }
    }
}

@androidx.compose.runtime.Composable
private fun Chevron(dir: Int, light: Boolean) {
    val bg = if (light) R.drawable.chevron_bg_light else R.drawable.chevron_bg
    val icon = if (dir < 0) {
        if (light) R.drawable.ic_chevron_left_light else R.drawable.ic_chevron_left
    } else {
        if (light) R.drawable.ic_chevron_right_light else R.drawable.ic_chevron_right
    }
    Box(
        modifier = GlanceModifier.size(32.dp)
            .background(ImageProvider(bg))
            .clickable(actionRunCallback<CycleAction>(actionParametersOf(DIR_PARAM to dir))),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            provider = ImageProvider(icon),
            contentDescription = if (dir < 0) "Previous provider" else "Next provider",
            modifier = GlanceModifier.size(16.dp),
        )
    }
}

// ---------------------------------------------------------------- Provider cell
@androidx.compose.runtime.Composable
private fun ProviderChip(key: String, label: String, sizeDp: Int, glyphDp: Int, light: Boolean) {
    Box(
        modifier = GlanceModifier.size(sizeDp.dp).background(ImageProvider(chipRes(key, light))),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            provider = ImageProvider(iconRes(key, light)),
            contentDescription = label,
            modifier = GlanceModifier.size(glyphDp.dp),
        )
    }
}

@androidx.compose.runtime.Composable
private fun ProviderCell(
    p: ProviderUsage, ringDp: Int, compact: Boolean, light: Boolean, tight: Boolean = false,
    showChip: Boolean = true, weeklyCountdown: Boolean = false, showLabel: Boolean = false,
    // Approximate on-screen width of the weekly bar, so its bitmap is rendered at the
    // right aspect. The old fixed 600px bitmap got compressed ~8x by FillBounds, which
    // crushed the rounded caps into square-looking ends (user feedback, 2026-07-05).
    barWidthDp: Int = 130,
    // The 3-tile view sets this so the cell OWNS the full tile height: chip pins to the
    // top edge, weekly row+bar to the bottom, and the ring centers in the flexible middle
    // (defaultWeight). Without it the tile centers a wrap-content column and any slack
    // shows as dead space above the chip and below the bar (user feedback, 2026-07-05).
    fillHeight: Boolean = false,
) {
    val context = LocalContext.current
    val brand = Palette.brand(p.key)
    if (fillHeight) {
        // Droid Core fallback: once Standard is exhausted, three coordinated cues replace
        // the normal chip/ring-data/weekly-label, all still within this same footprint --
        // the ring itself is untouched, just fed the Core pool's numbers instead.
        val droidCoreActive = p.key == "droid" && isDroidCoreActive(p)
        // On Core: swap ring/weekly to Core's numbers. Fallback for older bridges without
        // standard/core blocks: p.core is null so the ring shows "—" (we don't have Core's
        // actual numbers), but the Core visual cues + STD label still fire. The synthesized
        // standard (from top-level fields) lets CoreWeeklyBlock show the correct STD pct/reset.
        val effP = if (droidCoreActive) {
            val stdFallback = p.standard ?: TierWindows(p.fiveHour, p.weekly)
            p.copy(fiveHour = p.core?.fiveHour, weekly = p.core?.weekly, standard = stdFallback)
        } else p
        val isFable = p.key == "claude" && p.weeklyModel != null
        // 3-tile view: three independent full-size layers instead of a linear column, so
        // the ring is TRULY centered in the tile on both axes -- its position no longer
        // depends on the chip/weekly heights above and below it (user feedback, 2026-07-05: "ring
        // can be even bigger and then centered vertical and horizontal"). Chip pins to
        // the top edge, weekly row+bar to the bottom; the ring floats dead-center.
        Box(modifier = GlanceModifier.fillMaxWidth().fillMaxHeight()) {
            if (showChip) {
                // Extra breathing room off the tile edges for the pinned chip/weekly layers
                // (user feedback, 2026-07-05: "vertical padding for provider icon and weekly bar+text
                // should be more"). At the theoretical bucket minimum these pads eat into
                // the centered ring's clearance, but that boundary never renders on-device;
                // verified no clipping there regardless.
                Box(modifier = GlanceModifier.fillMaxSize().padding(top = 6.dp), contentAlignment = Alignment.TopCenter) {
                    if (droidCoreActive) {
                        CoreTag(light)
                    } else {
                        val chipDp = if (tight || compact) 16 else 26
                        val glyphDp = if (tight || compact) 10 else 16
                        ProviderChip(p.key, p.label, sizeDp = chipDp, glyphDp = glyphDp, light = light)
                    }
                }
            }
            Box(modifier = GlanceModifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (p.key == "deepseek") BalanceBlock(p, brand, light, compact)
                // Ring keeps its own "5-HOUR" tag + reset in every case (per the handoff:
                // "the ring itself is untouched") -- dropping it read as missing data on a
                // real device (user feedback, 2026-07-11). Only the Fable-WIDE case, which needs one
                // extra line for the "WEEKLY · <reset>" caption below, collapses it onto a
                // single line to free that room instead of losing the reset outright.
                else RingBlock(effP, ringDp, brand, light, compactMeta = isFable && !(tight || barWidthDp < 70))
            }
            if (p.key != "deepseek") {
                Box(modifier = GlanceModifier.fillMaxSize().padding(bottom = 6.dp), contentAlignment = Alignment.BottomCenter) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = GlanceModifier.fillMaxWidth()) {
                        when {
                            isFable ->
                                FableWeeklyBlock(
                                    effWeekly = effP.weekly, modelWindow = p.weeklyModel!!,
                                    modelLabel = p.weeklyModelLabel ?: "MODEL", brand = brand, light = light,
                                    tight = tight, barWidthDp = barWidthDp,
                                    wkReset = Format.coarse(effP.weekly?.resetsAt),
                                )
                            droidCoreActive ->
                                CoreWeeklyBlock(effP.standard, effP.weekly, brand, light, tight, barWidthDp)
                            else ->
                                WeeklyBlock(effP, brand, light, tight, compact, weeklyCountdown, barWidthDp)
                        }
                    }
                }
            }
        }
        return
    }
    Column(
        // NOT clickable per-card: the whole widget is the single refresh target, so a tap
        // highlights the entire widget rather than lighting up just the touched card.
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = GlanceModifier.fillMaxWidth(),
    ) {
        if (showChip) {
            // Wide (compact) uses a smaller chip so the ring can be larger.
            // The ring is the centerpiece: in the 3-tile view the chip is deliberately
            // small so it reads as a badge, not a sibling of the ring (user feedback, 2026-07-05).
            val chipDp = if (tight) 16 else if (compact) 16 else 26
            val glyphDp = if (tight) 10 else if (compact) 10 else 16
            ProviderChip(p.key, p.label, sizeDp = chipDp, glyphDp = glyphDp, light = light)
            Spacer(GlanceModifier.height(if (tight) 2.dp else if (compact) 2.dp else 4.dp))
        }
        // PLABEL — ported from the web version's per-tile provider name. Paired with the
        // chip (both show or both hide) so SmallLayout's single-card cycling view, which
        // already names the provider via its own chip row, doesn't get a redundant label.
        if (showLabel) {
            Text(p.label.uppercase(), style = TextStyle(
                color = cp(Palette.muted(light)), fontSize = nsp(if (tight) 7 else 8),
                fontWeight = FontWeight.Bold,
            ), maxLines = 1)
            Spacer(GlanceModifier.height(if (tight) 4.dp else 6.dp))
        }

        if (p.key == "deepseek") {
            // This spacer originally vertically centered the balance in place of a ring
            // illustration; with PLABEL now providing that rhythm, the extra gap on top of
            // it pushed "CREDIT · CNY" off the bottom at the WIDE bucket (confirmed by
            // rendering) -- skip it when the label's already doing that job.
            if (!showLabel) Spacer(GlanceModifier.height(if (compact) 6.dp else 12.dp))
            BalanceBlock(p, brand, light, compact)
            return@Column
        }

        RingBlock(p, ringDp, brand, light)

        Spacer(GlanceModifier.height(if (tight) 4.dp else if (compact) 3.dp else 8.dp))

        WeeklyBlock(p, brand, light, tight, compact, weeklyCountdown, barWidthDp)
    }
}

// DeepSeek's credit-balance stand-in for the ring.
@androidx.compose.runtime.Composable
private fun BalanceBlock(p: ProviderUsage, brand: Int, light: Boolean, compact: Boolean) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            currencySymbol(p.currency) + (p.balance?.let { money(it) } ?: "—"),
            style = TextStyle(color = cp(brand), fontSize = nsp(if (compact) 18 else 22), fontWeight = FontWeight.Bold),
            maxLines = 1,
        )
        Spacer(GlanceModifier.height(4.dp))
        Text((if (compact) "CREDIT · " else "CREDIT LEFT · ") + (p.currency ?: ""), style = tag(light), maxLines = 1)
    }
}

// hero ring (5-hour). Font sizes are RATIOS of the ring (per design redlines).
@androidx.compose.runtime.Composable
private fun RingBlock(p: ProviderUsage, ringDp: Int, brand: Int, light: Boolean, compactMeta: Boolean = false) {
    val context = LocalContext.current
    val five = p.fiveHour?.pct
    // brand color stands in for the old flat green below the warning threshold —
    // ported from the web redesign (Palette.forPctBrand); severity amber/red unchanged.
    val ringColor = if (five == null) Palette.track(light) else Palette.forPctBrand(five, light, brand)
    val numSp = (ringDp * 29 / 100).coerceAtLeast(12)
    val pctSp = (numSp * 40 / 100).coerceAtLeast(7)
    val tagSp = (ringDp * 65 / 1000).coerceAtLeast(6)
    val gapSp = (ringDp * 72 / 1000).coerceAtLeast(6)
    val r5 = Format.short(p.fiveHour?.resetsAt)
    Box(contentAlignment = Alignment.Center) {
        Image(
            provider = ImageProvider(RingRenderer.ring(pxOf(context, ringDp), five, ringColor, light,
                trackColor = Palette.brandTrack(brand, light))),
            contentDescription = "${p.label} 5-hour usage ${five ?: 0} percent",
            modifier = GlanceModifier.size(ringDp.dp),
        )
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    (five?.toString() ?: "—"),
                    style = TextStyle(color = cp(if (five == null) Palette.muted(light) else Palette.numColor(ringColor, light)),
                        fontSize = nsp(numSp), fontWeight = FontWeight.Bold),
                )
                if (five != null) Text("%", style = TextStyle(color = cp(Palette.muted(light)), fontSize = nsp(pctSp), fontWeight = FontWeight.Bold))
            }
            if (compactMeta) {
                // Claude's Fable block needs one extra line (the "WEEKLY · <reset>"
                // caption) versus every other tile, and the WIDE bucket has no slack
                // left for it. Combining "5-HOUR · <reset>" onto one line (tried first)
                // fixed the vertical crowding but made the line wide enough to graze the
                // ring's own arc end-cap (confirmed by rendering on a real device, user feedback,
                // 2026-07-11) -- dropping just the "5-HOUR" label and keeping the reset
                // value alone is exactly as narrow as before and frees the same line.
                if (r5.isNotEmpty()) {
                    Text(r5, style = TextStyle(color = cp(Palette.text(light)), fontSize = nsp(gapSp), fontWeight = FontWeight.Bold), maxLines = 1)
                }
            } else {
                Text("5-HOUR", style = TextStyle(color = cp(Palette.muted(light)), fontSize = nsp(tagSp), fontWeight = FontWeight.Bold), maxLines = 1)
                if (r5.isNotEmpty()) {
                    // darker + heavier than the muted label so the reset reads at a glance
                    Text(r5, style = TextStyle(color = cp(Palette.text(light)), fontSize = nsp(gapSp), fontWeight = FontWeight.Bold), maxLines = 1)
                }
            }
        }
    }
}

// Weekly text row + capsule bar. Emits into the enclosing Column.
@androidx.compose.runtime.Composable
private fun WeeklyBlock(
    p: ProviderUsage, brand: Int, light: Boolean, tight: Boolean, compact: Boolean,
    weeklyCountdown: Boolean, barWidthDp: Int,
) {
    val context = LocalContext.current
    val wk = p.weekly?.pct
    val barColor = if (wk == null) Palette.track(light) else Palette.forPctBrand(wk, light, brand)
    // coarse (single-unit) reset for the inline weekly slot; "5d 23h" would overflow
    val wkReset = if (weeklyCountdown) Format.coarse(p.weekly?.resetsAt) else Format.short(p.weekly?.resetsAt)
    // One clean line: label + reset + % all at the SAME size. Label & reset are
    // muted (secondary); the % is the datum so it keeps text color + bold weight —
    // but no longer oversized relative to its own labels.
    // Sized off the ACTUAL per-tile width (barWidthDp), not just the coarse `tight`
    // flag: the fold-ladder tier's ~64dp tiles need the smaller font to fit
    // "WEEKLY · 1d 96%", while WIDE's ~79dp tiles keep the approved 8sp look.
    // SmallLayout passes the default barWidthDp=130, so only `tight` shrinks it there.
    val wkSp = nsp(if (tight || barWidthDp < 70) 7 else 8)
    // tight+compact only co-occurs in WideLayout's narrow (sub-255dp-width) 3-tile tier --
    // confirmed by rendering that "WEEKLY · 1d 96%" doesn't fit a ~46dp-wide tile even at
    // the smaller wkSp, so the reset is dropped there specifically. SmallLayout (which
    // sets tight but never compact) is unaffected and keeps showing it.
    val showReset = weeklyCountdown && wkReset.isNotEmpty() && !(tight && compact)
    // 3-tile view: bar is inset from the tile edges (flush-to-edge read as
    // uncomfortable), slightly less than the first attempt (6dp -> 4dp, "a tad
    // wider"), and the text row shares the SAME inset so label/% line up with the
    // bar ends instead of sticking out past them (user feedback, 2026-07-05).
    val barInset = if (compact) 4 else 0
    Row(
        modifier = GlanceModifier.fillMaxWidth().padding(horizontal = barInset.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("WEEKLY", style = TextStyle(color = cp(Palette.muted(light)), fontSize = wkSp, fontWeight = FontWeight.Bold), maxLines = 1)
        // reset packed tight against the label ("WEEKLY · 5d"); % anchors to the right
        if (showReset) {
            Spacer(GlanceModifier.width(2.dp))
            Text("· $wkReset", style = TextStyle(color = cp(Palette.muted(light)), fontSize = wkSp, fontWeight = FontWeight.Medium), maxLines = 1)
        }
        Spacer(GlanceModifier.defaultWeight())
        Spacer(GlanceModifier.width(4.dp)) // guaranteed min gap so % never butts the reset
        Text(
            (wk?.let { "$it%" } ?: "—"),
            style = TextStyle(color = cp(Palette.text(light)), fontSize = wkSp, fontWeight = FontWeight.Bold), maxLines = 1,
        )
    }
    Spacer(GlanceModifier.height(if (tight) 2.dp else 3.dp))
    val barH = if (tight || compact) 4 else 8
    Image(
        provider = ImageProvider(RingRenderer.bar(
            pxOf(context, (barWidthDp - 2 * barInset).coerceAtLeast(24)),
            pxOf(context, barH), wk, barColor, light)),
        contentDescription = "${p.label} weekly usage ${wk ?: 0} percent",
        modifier = GlanceModifier.fillMaxWidth()
            .padding(horizontal = barInset.dp)
            .height(barH.dp),
        contentScale = ContentScale.FillBounds,
    )
}

// The pill that replaces the round chip while Droid Core is active: dashed border, no
// fill, hollow glyph + "CORE" text -- see core_tag_bg.xml / ic_provider_droid_outline.xml.
@androidx.compose.runtime.Composable
private fun CoreTag(light: Boolean) {
    Box(
        modifier = GlanceModifier.height(16.dp)
            .background(ImageProvider(coreTagRes(light)))
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Image(
                provider = ImageProvider(droidOutlineRes(light)),
                contentDescription = "Droid Core",
                modifier = GlanceModifier.size(10.dp),
            )
            Spacer(GlanceModifier.width(4.dp))
            Text("CORE", style = TextStyle(color = cp(Palette.droidCoreAccent(light)), fontSize = nsp(7), fontWeight = FontWeight.Bold), maxLines = 1)
        }
    }
}

// Weekly row while Droid Core is active: the label swaps from "WEEKLY · <reset>" to
// "STD <pct>% · <Nh>" (the Standard window that tripped the fallback, red + muted), while
// the bar/value below keep showing the Core pool's own weekly fill -- unchanged position.
@androidx.compose.runtime.Composable
private fun CoreWeeklyBlock(
    std: TierWindows?, effWeekly: Window?, brand: Int, light: Boolean, tight: Boolean, barWidthDp: Int,
) {
    val context = LocalContext.current
    // 5-hour takes priority since it resets soonest -- mirrors the web's stdWin pick.
    val stdWin = std?.let { w ->
        val five = w.fiveHour
        if (five?.pct != null && five.pct >= 100) five else w.weekly
    }
    val stdPct = stdWin?.pct ?: 100
    val stdReset = Format.short(stdWin?.resetsAt)
    val wk = effWeekly?.pct
    val barColor = if (wk == null) Palette.track(light) else Palette.forPctBrand(wk, light, brand)
    val redColor = if (light) Palette.L_RED else Palette.RED
    val barInset = 4
    val squeeze = tight || barWidthDp < 70
    // Matches Claude's ALL/FABLE lane scale (7sp), not the plain WeeklyBlock's 8sp --
    // "STD 100% · 1h 59m" is much longer than a single "WEEKLY" caption and clipped the
    // trailing "%" at 8sp on a real device (confirmed by rendering on-device).
    val wkSp = nsp(7)
    Row(
        modifier = GlanceModifier.fillMaxWidth().padding(horizontal = barInset.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (squeeze) {
            // @64dp: drop the percent, just "STD·2h" -- confirmed by the handoff mock,
            // matches how the plain WEEKLY row also sheds its reset day at this width.
            Text("STD·$stdReset", style = TextStyle(color = cp(redColor), fontSize = wkSp, fontWeight = FontWeight.Bold), maxLines = 1)
        } else {
            Text("STD $stdPct%", style = TextStyle(color = cp(redColor), fontSize = nsp(7), fontWeight = FontWeight.Bold), maxLines = 1)
            if (stdReset.isNotEmpty()) {
                Spacer(GlanceModifier.width(2.dp))
                Text("· $stdReset", style = TextStyle(color = cp(Palette.muted(light)), fontSize = nsp(7), fontWeight = FontWeight.Medium), maxLines = 1)
            }
        }
        Spacer(GlanceModifier.defaultWeight())
        Spacer(GlanceModifier.width(4.dp))
        Text(
            (wk?.let { "$it%" } ?: "—"),
            style = TextStyle(color = cp(Palette.text(light)), fontSize = wkSp, fontWeight = FontWeight.Bold), maxLines = 1,
        )
    }
    Spacer(GlanceModifier.height(if (squeeze) 2.dp else 3.dp))
    val barH = 4
    Image(
        provider = ImageProvider(RingRenderer.bar(
            pxOf(context, (barWidthDp - 2 * barInset).coerceAtLeast(24)),
            pxOf(context, barH), wk, barColor, light)),
        contentDescription = "Droid Core weekly usage ${wk ?: 0} percent",
        modifier = GlanceModifier.fillMaxWidth()
            .padding(horizontal = barInset.dp)
            .height(barH.dp),
        contentScale = ContentScale.FillBounds,
    )
}

// One labeled lane row (ALL or the per-model cap) for FableWeeklyBlock: [label][bar][value].
@androidx.compose.runtime.Composable
private fun FableLane(
    label: String, laneColor: Int, pct: Int?, valueColor: Int, barWidthDp: Int, light: Boolean, tight: Boolean,
) {
    val context = LocalContext.current
    // Smaller than the initial pass -- the design reference reads noticeably less
    // cramped at this size (user feedback on the debug build).
    val labelSp: Number = if (tight) 5.5 else 6
    val valueSp: Number = if (tight) 6 else 6.5
    // Fixed leading column for the label (per the handoff's "~fixed leading width"): ALL
    // and FABLE are different lengths, so without this the bars started at different x
    // positions depending on which label was longer (confirmed by rendering the debug
    // build against the design reference).
    val labelColDp = if (tight) 9 else 22
    // Bumped from the spec's 2dp -- plenty of unused vertical slack in the weekly zone
    // at this height, and the lanes read as too-thin hairlines at 2dp on a real device
    // (user feedback, 2026-07-11).
    val barH = if (tight) 3 else 4
    // Rough estimate for cap-roundness at this bar height -- FillBounds stretches
    // whatever mismatch remains, imperceptible at this thinness (see WeeklyBlock's
    // barWidthDp comment for the same technique where it matters much more, at full-bar
    // scale).
    val estBarDp = (barWidthDp * 0.42).toInt().coerceAtLeast(14)
    Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            label,
            modifier = GlanceModifier.width(labelColDp.dp),
            style = TextStyle(color = cp(laneColor), fontSize = nsp(labelSp), fontWeight = FontWeight.Bold), maxLines = 1,
        )
        Spacer(GlanceModifier.width(4.dp))
        Image(
            provider = ImageProvider(RingRenderer.bar(pxOf(context, estBarDp), pxOf(context, barH), pct, laneColor, light)),
            contentDescription = null,
            modifier = GlanceModifier.defaultWeight().height(barH.dp),
            contentScale = ContentScale.FillBounds,
        )
        Spacer(GlanceModifier.width(4.dp))
        Text((pct?.let { "$it%" } ?: "—"), style = TextStyle(color = cp(valueColor), fontSize = nsp(valueSp), fontWeight = FontWeight.Bold), maxLines = 1)
    }
}

// Claude's dual-lane weekly zone when a per-model (Fable) weekly cap is present: an ALL
// lane and a <model> lane, plus a "WEEKLY · <reset>" caption at WIDE (dropped at the
// ~64dp fold-ladder tier -- no room for it there). ALL always uses the account-wide
// window's severity/brand color with a neutral value; the model lane's label AND value
// share its own severity/brand color, so the two are unambiguous at a glance. The ring
// above is untouched (keeps its own "5-HOUR" tag/reset) per the handoff spec.
@androidx.compose.runtime.Composable
private fun FableWeeklyBlock(
    effWeekly: Window?, modelWindow: Window, modelLabel: String, brand: Int, light: Boolean,
    tight: Boolean, barWidthDp: Int, wkReset: String,
) {
    val allPct = effWeekly?.pct
    val allColor = if (allPct == null) Palette.track(light) else Palette.forPctBrand(allPct, light, brand)
    val modelPct = modelWindow.pct
    val modelColor = if (modelPct == null) Palette.track(light) else Palette.forPctBrand(modelPct, light, brand)
    val neutralText = Palette.text(light)
    // Same ~64dp-tile compression threshold WeeklyBlock already uses (barWidthDp < 70),
    // not just the widget-wide `tight` flag: the 3-tile view's per-tile width can hit
    // that threshold well before the whole widget is narrow enough to set `tight`.
    val squeeze = tight || barWidthDp < 70
    Column(modifier = GlanceModifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        if (!squeeze) {
            Text(
                "WEEKLY" + if (wkReset.isNotEmpty()) " · $wkReset" else "",
                style = TextStyle(color = cp(Palette.muted(light)), fontSize = nsp(6), fontWeight = FontWeight.Bold), maxLines = 1,
            )
        }
        // @64dp: shrink labels to single initials (A / F); WIDE uses ALL / FABLE.
        FableLane(if (squeeze) "A" else "ALL", allColor, allPct, neutralText, barWidthDp, light, squeeze)
        FableLane(if (squeeze) "F" else modelLabel.uppercase(), modelColor, modelPct, modelColor, barWidthDp, light, squeeze)
    }
}

@androidx.compose.runtime.Composable
private fun SetupHint(message: String, light: Boolean) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalAlignment = Alignment.CenterVertically,
        modifier = GlanceModifier.fillMaxSize().clickable(actionStartActivity<ConfigActivity>()),
    ) {
        Text("VibeGauge", style = TextStyle(color = cp(Palette.text(light)), fontWeight = FontWeight.Bold, fontSize = nsp(14)))
        Spacer(GlanceModifier.height(4.dp))
        Text(message, style = TextStyle(color = cp(Palette.muted(light)), textAlign = TextAlign.Center, fontSize = nsp(11)))
    }
}
