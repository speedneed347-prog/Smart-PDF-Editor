package com.example.core.util

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import kotlin.math.max
import kotlin.math.min

/**
 * Samples local border pixels around a bounding box on a rendered page bitmap
 * to infer the true paper/background color for seamless OCR/raster patch layers,
 * as well as estimating dominant foreground ink color.
 */
object ColorSampler {

    fun sampleBackgroundColor(
        bitmap: Bitmap,
        boxInBitmapPx: RectF,
        ringThicknessPx: Int = 6,
    ): Int {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return Color.WHITE

        val left = max(0, (boxInBitmapPx.left - ringThicknessPx).toInt())
        val top = max(0, (boxInBitmapPx.top - ringThicknessPx).toInt())
        val right = min(w - 1, (boxInBitmapPx.right + ringThicknessPx).toInt())
        val bottom = min(h - 1, (boxInBitmapPx.bottom + ringThicknessPx).toInt())

        val reds = ArrayList<Int>(64)
        val greens = ArrayList<Int>(64)
        val blues = ArrayList<Int>(64)

        val stepX = max(1, (right - left) / 16)
        val stepY = max(1, (bottom - top) / 10)

        fun collect(x: Int, y: Int) {
            val px = bitmap.getPixel(x.coerceIn(0, w - 1), y.coerceIn(0, h - 1))
            reds.add(Color.red(px))
            greens.add(Color.green(px))
            blues.add(Color.blue(px))
        }

        // Top and bottom border strips (least likely to hit glyph strokes)
        var x = left
        while (x <= right) {
            collect(x, top)
            collect(x, bottom)
            x += stepX
        }
        // Left and right border strips
        var y = top
        while (y <= bottom) {
            collect(left, y)
            collect(right, y)
            y += stepY
        }

        if (reds.isEmpty()) return Color.WHITE
        reds.sort()
        greens.sort()
        blues.sort()
        // Use upper-quartile median bias to reject stray ink pixels in the border ring
        val idx = ((reds.size - 1) * 0.65f).toInt().coerceIn(0, reds.lastIndex)
        return Color.rgb(reds[idx], greens[idx], blues[idx])
    }

    fun sampleInkColor(
        bitmap: Bitmap,
        boxInBitmapPx: RectF,
        backgroundColor: Int,
    ): Int {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return Color.parseColor("#111827")

        val left = boxInBitmapPx.left.toInt().coerceIn(0, w - 1)
        val top = boxInBitmapPx.top.toInt().coerceIn(0, h - 1)
        val right = boxInBitmapPx.right.toInt().coerceIn(left + 1, w - 1)
        val bottom = boxInBitmapPx.bottom.toInt().coerceIn(top + 1, h - 1)

        val bgR = Color.red(backgroundColor)
        val bgG = Color.green(backgroundColor)
        val bgB = Color.blue(backgroundColor)

        var bestDist = -1
        var rSum = 0L
        var gSum = 0L
        var bSum = 0L
        var count = 0
        var fallbackPixel = Color.parseColor("#111827")

        val stepX = max(1, (right - left) / 14)
        val stepY = max(1, (bottom - top) / 8)
        var y = top
        while (y <= bottom) {
            var x = left
            while (x <= right) {
                val px = bitmap.getPixel(x, y)
                val dr = Color.red(px) - bgR
                val dg = Color.green(px) - bgG
                val db = Color.blue(px) - bgB
                val distSq = dr * dr + dg * dg + db * db
                if (distSq > bestDist) {
                    bestDist = distSq
                    fallbackPixel = px
                }
                if (distSq > 4500) {
                    rSum += Color.red(px)
                    gSum += Color.green(px)
                    bSum += Color.blue(px)
                    count++
                }
                x += stepX
            }
            y += stepY
        }

        return if (count > 0) {
            Color.rgb((rSum / count).toInt(), (gSum / count).toInt(), (bSum / count).toInt())
        } else {
            fallbackPixel
        }
    }

    fun argbToHex(colorInt: Int): String =
        String.format("#%06X", 0xFFFFFF and colorInt)
}
