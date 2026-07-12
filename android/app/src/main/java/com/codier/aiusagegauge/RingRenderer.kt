package com.codier.aiusagegauge

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.LruCache
import kotlin.math.cos
import kotlin.math.sin

/**
 * Glance can't draw arcs at composition time, so gauges are pre-rendered to
 * Bitmaps here and shown via Image(ImageProvider(bitmap)).
 *
 * Ring: 270° sweep opening a 90° gap at the BOTTOM, rounded caps, with two soft
 * threshold DOTS on the track at 70% and 90% (design "track dots" — recolor per
 * theme, no baked notches). Percentage text is overlaid natively. Cached per
 * color+pct+size+theme.
 */
object RingRenderer {

    private const val START = 135f
    private const val SWEEP = 270f

    private val cache = object : LruCache<String, Bitmap>(96) {}

    /** [color] is the already-resolved severity/brand color (see Palette.forPctBrand) —
     *  the renderer just draws it; callers own the brand-vs-severity decision. Bakes in a
     *  soft colored glow behind the fill arc (ported from the web version's
     *  `filter: drop-shadow(...)`) — cheap here since it's a one-time bitmap render, not a
     *  live compositing effect. Plain Bitmap-backed Canvas is always software-rasterized,
     *  so Paint.setShadowLayer works with no extra setup (that restriction only applies to
     *  hardware-accelerated Views). */
    fun ring(sizePx: Int, pct: Int?, color: Int, light: Boolean, trackColor: Int? = null): Bitmap {
        val clamped = (pct ?: 0).coerceIn(0, 100)
        val key = "ring-$color-$clamped-$sizePx-$light-${pct == null}-$trackColor"
        cache.get(key)?.let { return it }

        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val stroke = sizePx * 0.10f
        val pad = stroke / 2f + sizePx * 0.06f
        val rect = RectF(pad, pad, sizePx - pad, sizePx - pad)

        val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = stroke; strokeCap = Paint.Cap.ROUND
            this.color = trackColor ?: Palette.track(light)
        }
        canvas.drawArc(rect, START, SWEEP, false, track)

        if (pct != null && clamped > 0) {
            val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE; strokeWidth = stroke; strokeCap = Paint.Cap.ROUND
                this.color = color
                // glow: same hue at ~1/3 alpha, blurred — kept modest so it doesn't clip
                // against the bitmap's own edge padding at small ring sizes.
                setShadowLayer(stroke * 0.55f, 0f, stroke * 0.12f, (color and 0x00FFFFFF) or 0x55000000)
            }
            canvas.drawArc(rect, START, SWEEP * clamped / 100f, false, fill)
        }

        // threshold dots on the track at 70% and 90%
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = Palette.dot(light) }
        val cx = rect.centerX(); val cy = rect.centerY(); val r = rect.width() / 2f
        for (mark in intArrayOf(70, 90)) {
            val ang = Math.toRadians((START + SWEEP * mark / 100f).toDouble())
            val x = cx + r * cos(ang).toFloat()
            val y = cy + r * sin(ang).toFloat()
            canvas.drawCircle(x, y, stroke * 0.20f, dotPaint)
        }

        cache.put(key, bmp)
        return bmp
    }

    /** Weekly capsule bar; shown via Image + fillMaxWidth + FillBounds so the fill fraction
     *  holds. [color] is caller-resolved, same contract as [ring]. The glow radius is kept
     *  small relative to the bar's own height/rounded-cap thickness -- this is a genuinely
     *  thin bar (6-8dp), so there's no room to bleed the shadow outside the bitmap the way
     *  the ring does; it's a subtle inner-edge glow rather than an external halo. */
    fun bar(widthPx: Int, heightPx: Int, pct: Int?, color: Int, light: Boolean): Bitmap {
        val clamped = (pct ?: 0).coerceIn(0, 100)
        val key = "bar-$color-$clamped-$widthPx-$heightPx-$light"
        cache.get(key)?.let { return it }

        val bmp = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val r = heightPx / 2f
        canvas.drawRoundRect(RectF(0f, 0f, widthPx.toFloat(), heightPx.toFloat()), r, r,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = Palette.track(light) })
        if (pct != null && clamped > 0) {
            val w = (widthPx * clamped / 100f).coerceAtLeast(heightPx.toFloat())
            canvas.drawRoundRect(RectF(0f, 0f, w, heightPx.toFloat()), r, r,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    this.color = color
                    setShadowLayer(heightPx * 0.35f, 0f, 0f, (color and 0x00FFFFFF) or 0x55000000)
                })
        }
        cache.put(key, bmp)
        return bmp
    }
}
