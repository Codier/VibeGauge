package com.codier.aiusagegauge

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.FrameLayout
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.ExperimentalGlanceApi
import androidx.glance.appwidget.compose
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * Headless render of the widget to PNGs, for self-QA without a device/emulator.
 * Robolectric NATIVE graphics rasterizes the RemoteViews to a real bitmap.
 *
 *   ./gradlew :app:testDebugUnitTest --tests '*WidgetRenderTest'
 *   -> writes /tmp/widget-*.png
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class WidgetRenderTest {

    private fun iso(secondsAhead: Long) =
        OffsetDateTime.now(ZoneOffset.UTC).plusSeconds(secondsAhead).toString()

    private fun sample() = Usage(
        providers = listOf(
            ProviderUsage("claude", "Claude", Window(78, iso(2 * 3600 + 11 * 60)), Window(96, iso(24 * 3600 + 10 * 3600)), null, null, null),
            ProviderUsage("codex", "Codex", Window(91, iso(4 * 3600 + 58 * 60)), Window(74, iso(6L * 24 * 3600)), null, null, null),
            ProviderUsage("droid", "Droid", Window(34, iso(3 * 3600 + 20 * 60)), Window(52, iso(2L * 24 * 3600 + 5 * 3600)), null, null, null),
            ProviderUsage("deepseek", "DeepSeek", null, null, 61.34, "CNY", null),
        ),
        fetchedAt = null, stale = false, globalError = null,
    )

    // Fable (Claude per-model weekly cap) + Droid Core fallback, both active at once --
    // matches the design handoff's sample data (ALL 42% / FABLE 88%, Core ring 18% /
    // weekly 24%, Standard tripped at 100% 5-hour with a 2h reset).
    private fun sampleFableAndCore() = Usage(
        providers = listOf(
            ProviderUsage("claude", "Claude", Window(4, iso(3 * 3600 + 6 * 60)), Window(42, iso(6L * 24 * 3600)), null, null, null,
                weeklyModel = Window(88, iso(6L * 24 * 3600)), weeklyModelLabel = "Fable"),
            ProviderUsage("codex", "Codex", Window(29, iso(3 * 3600 + 11 * 60)), Window(28, iso(6L * 24 * 3600)), null, null, null),
            ProviderUsage("droid", "Droid", Window(100, iso(2 * 3600)), Window(3, iso(6L * 24 * 3600)), null, null, null,
                standard = TierWindows(Window(100, iso(2 * 3600)), Window(3, iso(6L * 24 * 3600))),
                core = TierWindows(Window(18, iso(4 * 3600 + 30 * 60)), Window(24, iso(6L * 24 * 3600)))),
            ProviderUsage("deepseek", "DeepSeek", null, null, 61.34, "CNY", null),
        ),
        fetchedAt = null, stale = false, globalError = null,
    )

    // Weekly resets in HOURS and MINUTES (not days) — to QA the "1h" / "50m" reset text.
    private fun sampleHoursMins() = Usage(
        providers = listOf(
            ProviderUsage("claude", "Claude", Window(78, iso(2 * 3600 + 11 * 60)), Window(96, iso(2 * 3600 + 30 * 60)), null, null, null),
            ProviderUsage("codex", "Codex", Window(91, iso(4 * 3600 + 58 * 60)), Window(74, iso(50 * 60)), null, null, null),
            ProviderUsage("droid", "Droid", Window(34, iso(3 * 3600 + 20 * 60)), Window(52, iso(6 * 3600)), null, null, null),
            ProviderUsage("deepseek", "DeepSeek", null, null, 61.34, "CNY", null),
        ),
        fetchedAt = null, stale = false, globalError = null,
    )

    /** A Context wrapping the given fontScale. Tests whether a real device's system "Large
     *  text" accessibility setting (which scales every `sp` unit, invisible to a
     *  default-fontScale Robolectric render) could be why a layout that measures fine here
     *  still clips on-device. */
    private fun withFontScale(context: Context, scale: Float): Context {
        val config = android.content.res.Configuration(context.resources.configuration)
        config.fontScale = scale
        return context.createConfigurationContext(config)
    }

    @OptIn(ExperimentalGlanceApi::class)
    private suspend fun render(context: Context, size: DpSize, name: String, layoutSize: DpSize? = null) {
        // layoutSize simulates what a real launcher does: Glance composes the RemoteViews
        // for the snapped BUCKET size (`size`), but the launcher inflates+lays it out into
        // the physically larger grid cell (`layoutSize`). Weighted spacers absorb the
        // difference; fixed-dp elements don't grow.
        val rv = UsageGaugeWidget().compose(context = context, size = size)
        val parent = FrameLayout(context)
        val view = rv.apply(context, parent)
        val d = context.resources.displayMetrics.density
        val w = ((layoutSize ?: size).width.value * d).toInt()
        val h = ((layoutSize ?: size).height.value * d).toInt()
        view.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        val out = File("/tmp/widget-$name.png")
        FileOutputStream(out).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("WROTE ${out.absolutePath} (${w}x${h})")
    }

    @Test
    fun renderAll() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        UsageGaugeWidget.previewUsage = sample()
        UsageGaugeWidget.previewLoading = false
        UsageGaugeWidget.previewUpdated = System.currentTimeMillis() - 60_000

        // DARK theme
        UsageGaugeWidget.previewLight = false
        // Paging: page 0 = Claude/Codex/Droid, page 1 = DeepSeek (tap header to flip)
        UsageGaugeWidget.previewPage = 0
        render(context, DpSize(320.dp, 150.dp), "dark-page0")
        // loading state (spinner replaces timestamp) — does the centered pill shift?
        UsageGaugeWidget.previewLoading = true
        render(context, DpSize(320.dp, 150.dp), "dark-page0-loading")
        UsageGaugeWidget.previewLoading = false
        render(context, DpSize(300.dp, 130.dp), "dark-page0-medium")
        UsageGaugeWidget.previewPage = 1
        render(context, DpSize(320.dp, 150.dp), "dark-page1")
        render(context, DpSize(300.dp, 130.dp), "dark-page1-medium")
        UsageGaugeWidget.previewPage = 0
        render(context, DpSize(320.dp, 150.dp), "dark-wide")
        // Stress sizes well beyond the WIDE minimum -- real launchers/OEM home screens can
        // give a widget a much larger cell than 320x150; the WIDE branch's content has no
        // upper height/width cap (fillMaxSize/defaultWeight), so extra room should just
        // center the content with more whitespace, never clip it.
        render(context, DpSize(400.dp, 220.dp), "dark-stress-large")
        render(context, DpSize(360.dp, 300.dp), "dark-stress-tall")
        render(context, DpSize(500.dp, 160.dp), "dark-stress-wide")
        // a device screenshot shows a very large stretched widget (well beyond any prior stress
        // test) with the weekly row/bar seemingly entirely missing below the 5-hour ring --
        // reproduce a big cell to see if it's a real absence vs. just my earlier stress tests
        // not being large enough to reveal it.
        render(context, DpSize(700.dp, 340.dp), "dark-huge")
        render(withFontScale(context, 1.3f), DpSize(700.dp, 340.dp), "dark-huge-font130")
        // Exact WIDE-bucket MINIMUM (300x140) -- every prior WIDE render used 320x150,
        // 10-20dp of slack above this boundary that a real device's grid cell may not give.
        render(context, DpSize(300.dp, 140.dp), "dark-wide-exact-min")
        // DEVICE SIMULATION: composed at the snapped 300x140 bucket (like the test device
        // reports) but laid out into a bigger physical cell, exactly what his launcher
        // does -- this is the truthful preview of on-device spacing.
        render(context, DpSize(300.dp, 140.dp), "dark-device-sim", layoutSize = DpSize(330.dp, 165.dp))
        // Same boundary size, but with a larger system font scale -- tests whether the
        // real device could have an accessibility "Large text" setting on, which scales
        // every sp unit and is invisible to a default-fontScale (1.0x) render.
        render(withFontScale(context, 1.15f), DpSize(300.dp, 140.dp), "dark-wide-min-font115")
        render(withFontScale(context, 1.3f), DpSize(300.dp, 140.dp), "dark-wide-min-font130")
        render(withFontScale(context, 1.3f), DpSize(320.dp, 150.dp), "dark-wide-font130")
        // MEDIUM bucket (foldable cover-screen 4x2): must still show 3 cards, no clipping
        render(context, DpSize(200.dp, 100.dp), "dark-medium-min")
        render(context, DpSize(230.dp, 110.dp), "dark-medium")
        render(context, DpSize(260.dp, 120.dp), "dark-medium-wide")
        // the test foldable's cover-screen cell: wide but short (~300x130) -> taller ring, less dead space
        render(context, DpSize(200.dp, 128.dp), "dark-bucket-mediumtall")
        render(context, DpSize(200.dp, 96.dp), "dark-bucket-medium")
        render(context, DpSize(300.dp, 128.dp), "dark-medium-tall-min")
        render(context, DpSize(300.dp, 130.dp), "dark-medium-tall")
        render(context, DpSize(330.dp, 135.dp), "dark-medium-tall2")
        // FOLD LADDER (unfolded inner screen reports a 255-299dp-wide cell): every bucket
        // at its exact minimum -- weekly reset day must show, ring scales with the bucket.
        render(context, DpSize(255.dp, 128.dp), "dark-fold-255x128-min")
        render(context, DpSize(280.dp, 128.dp), "dark-fold-280x128-min")
        render(context, DpSize(255.dp, 138.dp), "dark-fold-255x138-min")
        render(context, DpSize(280.dp, 138.dp), "dark-fold-280x138-min")
        render(context, DpSize(255.dp, 148.dp), "dark-fold-255x148-min")
        render(context, DpSize(280.dp, 148.dp), "dark-fold-280x148-min")
        render(withFontScale(context, 1.3f), DpSize(280.dp, 138.dp), "dark-fold-280x138-font130")
        // Fold device-sim: composed at a ladder bucket, drawn into the (larger) real cell.
        render(context, DpSize(280.dp, 138.dp), "dark-fold-device-sim", layoutSize = DpSize(295.dp, 150.dp))
        // weekly reset in hours/minutes ("1h" / "50m") — QA the shorter reset text fits
        UsageGaugeWidget.previewUsage = sampleHoursMins()
        render(context, DpSize(300.dp, 130.dp), "dark-hoursmins-medium")
        render(context, DpSize(330.dp, 150.dp), "dark-hoursmins-wide")
        UsageGaugeWidget.previewUsage = sample()
        UsageGaugeWidget.previewIdx = 0
        render(context, DpSize(155.dp, 155.dp), "dark-small-claude")
        render(withFontScale(context, 1.3f), DpSize(155.dp, 155.dp), "dark-small-claude-font130")
        UsageGaugeWidget.previewIdx = 2
        render(context, DpSize(155.dp, 155.dp), "dark-small-deepseek")
        UsageGaugeWidget.previewPage = 1
        render(withFontScale(context, 1.3f), DpSize(320.dp, 150.dp), "dark-page1-font130")
        UsageGaugeWidget.previewPage = 0

        // Fable + Droid Core, dark: exact WIDE minimum, then the ~64dp fold-ladder tight tier.
        UsageGaugeWidget.previewUsage = sampleFableAndCore()
        UsageGaugeWidget.previewLight = false
        render(context, DpSize(300.dp, 140.dp), "dark-fable-core-wide")
        render(context, DpSize(255.dp, 128.dp), "dark-fable-core-tight")

        // LIGHT theme
        UsageGaugeWidget.previewLight = true
        render(context, DpSize(320.dp, 150.dp), "light-wide")
        render(context, DpSize(300.dp, 140.dp), "light-fable-core-wide")
        render(context, DpSize(255.dp, 128.dp), "light-fable-core-tight")
        UsageGaugeWidget.previewUsage = sample()
        UsageGaugeWidget.previewIdx = 0
        render(context, DpSize(155.dp, 155.dp), "light-small-claude")
        UsageGaugeWidget.previewIdx = 1
        render(context, DpSize(155.dp, 155.dp), "light-small-codex")
        UsageGaugeWidget.previewIdx = 2
        render(context, DpSize(155.dp, 155.dp), "light-small-deepseek")
    }
}
