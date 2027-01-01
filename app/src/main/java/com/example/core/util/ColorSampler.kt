package com.example.core.util

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Full optical style inspection result sampled directly from the rendered
 * pixels of a selected text region. Avoids anti-aliasing washout by sampling
 * only core high-contrast glyph pixels instead of averaging blurred edges.
 */
data class SampledTextStyle(
    val backgroundColorArgb: Int,
    val inkColorArgb: Int,
    val inkDensity: Float,
    val estimatedFontWeight: Int,
    val isBold: Boolean,
    val measuredFontSizePt: Float?,
)

/**
 * Samples local border pixels around a bounding box on a rendered page bitmap
 * to infer the true paper/background color, true core ink color (no light-gray
 * anti-aliasing fade), stroke weight/heaviness grade, and actual rendered glyph height.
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

        val stepX = max(1, (right - left) / 20)
        val stepY = max(1, (bottom - top) / 12)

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
        // Upper-quartile bias cleanly rejects stray ink pixels inside the border ring
        val idx = ((reds.size - 1) * 0.65f).toInt().coerceIn(0, reds.lastIndex)
        return Color.rgb(reds[idx], greens[idx], blues[idx])
    }

    /**
     * Extracts the true core ink color by inspecting only the top 15% highest-contrast
     * pixels inside the bounding box. This completely avoids the washed-out / faded gray
     * effect caused by averaging anti-aliased edge pixels.
     */
    fun sampleInkColor(
        bitmap: Bitmap,
        boxInBitmapPx: RectF,
        backgroundColor: Int,
    ): Int = analyzeTextStyle(
        bitmap = bitmap,
        boxInBitmapPx = boxInBitmapPx,
        pxPerPtY = 1f,
    ).let { style ->
        if (style.inkColorArgb != 0) style.inkColorArgb else Color.rgb(17, 24, 39)
    }

    fun analyzeTextStyle(
        bitmap: Bitmap,
        boxInBitmapPx: RectF,
        pxPerPtY: Float,
        hintBoldFromPdfFont: Boolean = false,
        hintFontSizePt: Float? = null,
    ): SampledTextStyle {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) {
            val weight = if (hintBoldFromPdfFont) 700 else 400
            return SampledTextStyle(
                backgroundColorArgb = Color.WHITE,
                inkColorArgb = Color.rgb(17, 24, 39),
                inkDensity = 0.25f,
                estimatedFontWeight = weight,
                isBold = hintBoldFromPdfFont,
                measuredFontSizePt = hintFontSizePt,
            )
        }

        val bg = sampleBackgroundColor(bitmap, boxInBitmapPx)
        val bgR = Color.red(bg)
        val bgG = Color.green(bg)
        val bgB = Color.blue(bg)
        val bgLum = 0.299f * bgR + 0.587f * bgG + 0.114f * bgB

        val left = boxInBitmapPx.left.toInt().coerceIn(0, w - 1)
        val top = boxInBitmapPx.top.toInt().coerceIn(0, h - 1)
        val right = boxInBitmapPx.right.toInt().coerceIn(left + 1, w - 1)
        val bottom = boxInBitmapPx.bottom.toInt().coerceIn(top + 1, h - 1)

        val boxW = max(1, right - left + 1)
        val boxH = max(1, bottom - top + 1)

        // Adaptive step keeps analysis snappy even on huge zoomed bitmaps
        val stepX = max(1, boxW / 96)
        val stepY = max(1, boxH / 48)

        data class InkSample(val distSq: Int, val r: Int, val g: Int, val b: Int)

        val candidates = ArrayList<InkSample>(256)
        var totalSamples = 0
        var strongInkCount = 0
        var minInkRow = Int.MAX_VALUE
        var maxInkRow = -1
        var maxDistSq = 0
        var strongestPx = Color.rgb(17, 24, 39)

        // Lower pre-filter captures subtle colored text; core selection later discards fringes
        val minCandidateDistSq = 2800

        var y = top
        while (y <= bottom) {
            var rowHasStrongInk = false
            var x = left
            while (x <= right) {
                val px = bitmap.getPixel(x, y)
                val r = Color.red(px)
                val g = Color.green(px)
                val b = Color.blue(px)
                val dr = r - bgR
                val dg = g - bgG
                val db = b - bgB
                val distSq = dr * dr + dg * dg + db * db
                totalSamples++
                if (distSq > maxDistSq) {
                    maxDistSq = distSq
                    strongestPx = Color.rgb(r, g, b)
                }
                if (distSq >= minCandidateDistSq) {
                    candidates.add(InkSample(distSq, r, g, b))
                    // Pixels exceeding 38% of max observed contrast are part of actual glyph strokes
                    if (distSq >= 9500) {
                        rowHasStrongInk = true
                        strongInkCount++
                    }
                }
                x += stepX
            }
            if (rowHasStrongInk) {
                if (y < minInkRow) minInkRow = y
                if (y > maxInkRow) maxInkRow = y
            }
            y += stepY
        }

        // Core ink color: keep ONLY top 15% highest-contrast pixels (center of glyph strokes)
        val coreInkColor = if (candidates.isNotEmpty()) {
            candidates.sortByDescending { it.distSq }
            val coreCount = max(1, (candidates.size * 0.15f).roundToInt().coerceAtMost(48))
            val rs = IntArray(coreCount)
            val gs = IntArray(coreCount)
            val bs = IntArray(coreCount)
            for (i in 0 until coreCount) {
                val s = candidates[i]
                rs[i] = s.r
                gs[i] = s.g
                bs[i] = s.b
            }
            rs.sort()
            gs.sort()
            bs.sort()
            val mid = coreCount / 2
            var outR = rs[mid]
            var outG = gs[mid]
            var outB = bs[mid]

            // Snap near-black dark gray strokes (e.g. JPEG/PDF anti-alias compression on dark text)
            // cleanly to richer crisp ink so text never looks slightly faded
            val outLum = 0.299f * outR + 0.587f * outG + 0.114f * outB
            val maxChannelSpread = max(abs(outR - outG), max(abs(outG - outB), abs(outR - outB)))
            if (bgLum > 195f && maxChannelSpread < 18 && outLum < 88f) {
                val deepened = (outLum * 0.55f).toInt().coerceIn(0, 38)
                outR = deepened
                outG = deepened
                outB = deepened
            }
            Color.rgb(outR, outG, outB)
        } else {
            strongestPx
        }

        // Measure actual strong stroke density relative to occupied glyph band
        val activeBandHeightPx = if (maxInkRow >= minInkRow) {
            (maxInkRow - minInkRow + stepY).coerceAtLeast(stepY)
        } else {
            boxH
        }
        val activeAreaFraction = activeBandHeightPx.toFloat() / boxH.toFloat().coerceAtLeast(1f)
        val rawDensity = if (totalSamples > 0) {
            (strongInkCount.toFloat() / (totalSamples.toFloat() * activeAreaFraction.coerceAtLeast(0.35f)))
        } else {
            0.25f
        }
        val inkDensity = rawDensity.coerceIn(0f, 1f)

        // Contrast-aware stroke thickness boost check
        val coreDist = sqrt(maxDistSq.toFloat())
        val contrastRatio = (coreDist / 441.67f).coerceIn(0f, 1f)
        val normalizedDensity = inkDensity * (0.65f + 0.35f * contrastRatio)

        // Map optical density + PDF font hint cleanly to typographic weight grade (300..900)
        val estimatedWeight = when {
            hintBoldFromPdfFont && normalizedDensity >= 0.44f -> 800
            hintBoldFromPdfFont -> 700
            normalizedDensity >= 0.48f -> 800
            normalizedDensity >= 0.39f -> 700
            normalizedDensity >= 0.31f -> 600
            normalizedDensity >= 0.22f -> 500
            normalizedDensity >= 0.13f -> 400
            else -> 400
        }

        // Measure actual vertical glyph height in PDF points to avoid undersized replacements
        val measuredHeightPt = if (pxPerPtY > 0.1f && maxInkRow >= minInkRow) {
            val activePx = (maxInkRow - minInkRow + stepY).toFloat()
            val rawPt = (activePx / pxPerPtY) * 1.18f
            rawPt.takeIf { it in 6f..96f }
        } else {
            null
        }

        val resolvedFontSizePt = when {
            hintFontSizePt != null && measuredHeightPt != null -> {
                // If PDF metadata size looks broken/scaled poorly compared to actual rendered pixels,
                // trust the measured pixel height so replacement matches visually.
                val ratio = hintFontSizePt / measuredHeightPt
                if (ratio < 0.72f || ratio > 1.45f) measuredHeightPt else hintFontSizePt
            }
            measuredHeightPt != null -> measuredHeightPt
            else -> hintFontSizePt
        }

        return SampledTextStyle(
            backgroundColorArgb = bg,
            inkColorArgb = coreInkColor,
            inkDensity = inkDensity,
            estimatedFontWeight = estimatedWeight,
            isBold = estimatedWeight >= 600,
            measuredFontSizePt = resolvedFontSizePt,
        )
    }

    /**
     * Computes stroke expansion in pixels for crisp faux-weight / ink-depth matching
     * when rendering bundled single-weight TTF fonts at Medium..Black grades.
     */
    fun strokeWidthForWeight(fontWeight: Int, textSizePx: Float): Float {
        if (fontWeight <= 450) return 0f
        val factor = when {
            fontWeight >= 850 -> 0.056f
            fontWeight >= 750 -> 0.044f
            fontWeight >= 650 -> 0.032f
            fontWeight >= 550 -> 0.020f
            else -> 0.011f
        }
        return (textSizePx * factor).coerceAtLeast(0.35f)
    }

    fun weightGradeLabel(weight: Int): String = when {
        weight >= 850 -> "Black"
        weight >= 750 -> "ExtraBold"
        weight >= 650 -> "Bold"
        weight >= 550 -> "SemiBold"
        weight >= 450 -> "Medium"
        weight >= 350 -> "Regular"
        else -> "Light"
    }

    /**
     * Honest 0..100% optical ink depth metric combining contrast against the paper
     * background and typographic stroke weight grade.
     */
    fun computeDepthPercent(
        inkColorArgb: Int,
        backgroundColorArgb: Int,
        fontWeight: Int,
    ): Int {
        val inkLum = 0.299f * Color.red(inkColorArgb) +
            0.587f * Color.green(inkColorArgb) +
            0.114f * Color.blue(inkColorArgb)
        val bgLum = 0.299f * Color.red(backgroundColorArgb) +
            0.587f * Color.green(backgroundColorArgb) +
            0.114f * Color.blue(backgroundColorArgb)
        val contrastNorm = (abs(bgLum - inkLum) / 255f).coerceIn(0f, 1f)
        val weightNorm = ((fontWeight.coerceIn(300, 900) - 300) / 600f).coerceIn(0f, 1f)
        return ((contrastNorm * 0.65f + weightNorm * 0.35f) * 100f).roundToInt().coerceIn(0, 100)
    }

    /**
     * Computes a 0..100% style match score comparing edited size, ink color,
     * background color, and stroke weight grade against the original text.
     */
    fun computeStyleMatchPercent(
        origSizePt: Float,
        editSizePt: Float,
        origWeight: Int,
        editWeight: Int,
        origInkArgb: Int,
        editInkArgb: Int,
        origBgArgb: Int,
        editBgArgb: Int,
    ): Int {
        val sizeDiff = abs(origSizePt - editSizePt) / origSizePt.coerceAtLeast(1f)
        val sizeScore = (1f - sizeDiff * 1.5f).coerceIn(0f, 1f)

        val weightDiff = abs(origWeight - editWeight) / 600f
        val weightScore = (1f - weightDiff).coerceIn(0f, 1f)

        fun colorDistNorm(a: Int, b: Int): Float {
            val dr = (Color.red(a) - Color.red(b)).toFloat()
            val dg = (Color.green(a) - Color.green(b)).toFloat()
            val db = (Color.blue(a) - Color.blue(b)).toFloat()
            return (sqrt(dr * dr + dg * dg + db * db) / 441.67f).coerceIn(0f, 1f)
        }

        val inkScore = (1f - colorDistNorm(origInkArgb, editInkArgb) * 1.4f).coerceIn(0f, 1f)
        val bgScore = (1f - colorDistNorm(origBgArgb, editBgArgb) * 1.2f).coerceIn(0f, 1f)

        val total = sizeScore * 0.30f + weightScore * 0.30f + inkScore * 0.30f + bgScore * 0.10f
        return (total * 100f).roundToInt().coerceIn(0, 100)
    }

    fun argbToHex(colorInt: Int): String =
        String.format("#%06X", 0xFFFFFF and colorInt)
}
