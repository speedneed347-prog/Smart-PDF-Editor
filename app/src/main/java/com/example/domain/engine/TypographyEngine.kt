package com.example.domain.engine

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import com.example.core.util.FontRegistry
import com.example.domain.model.PdfRect
import com.example.domain.model.TextAlignment
import com.example.domain.model.TextElement
import com.tom_roush.pdfbox.pdmodel.font.PDCIDFontType2
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDFontDescriptor
import com.tom_roush.pdfbox.pdmodel.font.PDTrueTypeFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class WidthFitStatus {
    EXACT_FIT,
    TIGHTENED_SPACING,
    SCALED_HORIZONTALLY,
    OVERFLOW,
}

data class AdaptiveWidthFit(
    val status: WidthFitStatus,
    val letterSpacingPt: Float,
    val horizontalScalePct: Float,
    val naturalWidthPt: Float,
    val fittedWidthPt: Float,
    val availableWidthPt: Float,
    val overflowPt: Float,
)

data class FontMatchResult(
    val fontFamilyId: String,
    val weightValue: Int,
    val isBold: Boolean,
    val isItalic: Boolean,
    val isFixedPitch: Boolean,
    val isSerif: Boolean,
    val reason: String,
)

data class TypographyQualityReport(
    val fontSizeDeltaPt: Float,
    val baselineDeltaPt: Float,
    val bboxLeftDeltaPt: Float,
    val bboxTopDeltaPt: Float,
    val weightDelta: Int,
    val horizontalScalePct: Float,
    val letterSpacingDeltaPt: Float,
    val hasOverlapRisk: Boolean,
    val hasUnwantedSpacing: Boolean,
    val currencyAlignedOk: Boolean,
)

/**
 * Intelligent Original Typography & Layout Preservation Engine:
 * - Extracts legally embeddable TrueType/OpenType fonts directly from PDF resources.
 * - Matches fallback fonts using PDFontDescriptor metrics (serif, fixed-pitch, weight,
 *   italic angle, stemV) and script coverage rather than arbitrary defaults.
 * - Detects financial/currency amounts (₹, commas, decimals) and tabular right-aligned columns.
 * - Computes adaptive width fitting (preserve size -> tighten tracking -> controlled scale X
 *   >= 85% -> explicit overflow warning).
 * - Produces quantitative QA comparison metrics for tests and live preview.
 */
object TypographyEngine {

    private const val MIN_SAFE_HORIZONTAL_SCALE_PCT = 85f
    private const val MAX_TIGHTEN_TRACKING_EM = 0.045f

    private val CURRENCY_REGEX = Regex(
        """^(?:[₹$€£¥]|Rs\.?|INR|USD|EUR|GBP)?\s*[-+]?\d{1,3}(?:[,\u00A0]\d{2,3})*(?:\.\d{1,4})?\s*(?:%|Cr|Dr|CR|DR|₹)?$"""
    )
    private val HAS_DECIMAL_OR_CURRENCY = Regex(
        """([₹$€£¥]|\bRs\.?\b|\bINR\b|\d+[,.]\d{2}\b)"""
    )

    fun isCurrencyOrNumeric(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        val hasDigit = trimmed.any { it.isDigit() }
        if (!hasDigit) return trimmed == "₹" || trimmed == "$" || trimmed == "€" || trimmed == "£"
        return CURRENCY_REGEX.matches(trimmed) ||
            (HAS_DECIMAL_OR_CURRENCY.containsMatchIn(trimmed) && trimmed.length <= 24)
    }

    /**
     * Checks PDF font descriptor flags & TrueType OS/2 fsType bits to ensure we only
     * extract embedded fonts when technically valid (valid sfnt header) and legally
     * permitted (not restricted embedding, fsType != 0x0002).
     */
    fun extractEmbeddedTrueTypeFont(
        context: Context,
        font: PDFont?,
        cacheKeyPrefix: String,
    ): File? {
        if (font == null) return null
        val descriptor: PDFontDescriptor? = when (font) {
            is PDTrueTypeFont -> font.fontDescriptor
            is PDType0Font -> (font.descendantFont as? PDCIDFontType2)?.fontDescriptor ?: font.fontDescriptor
            else -> font.fontDescriptor
        } ?: return null

        val stream = descriptor?.fontFile2 ?: return null
        return runCatching {
            val bytes = stream.createInputStream().use { it.readBytes() }
            if (bytes.size < 256) return null
            if (!isValidTrueTypeOrOpenType(bytes)) return null
            if (isRestrictedEmbedding(bytes)) return null

            val safeName = (font.name ?: "embedded")
                .replace(Regex("[^a-zA-Z0-9_]"), "_")
                .take(48)
            val dir = File(context.cacheDir, "extracted_fonts").apply { mkdirs() }
            val outFile = File(dir, "${cacheKeyPrefix}_${safeName}.ttf")
            if (!outFile.exists() || outFile.length() != bytes.size.toLong()) {
                FileOutputStream(outFile).use { it.write(bytes) }
            }
            outFile
        }.getOrNull()
    }

    fun isValidTrueTypeOrOpenType(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val b2 = bytes[2].toInt() and 0xFF
        val b3 = bytes[3].toInt() and 0xFF
        // TrueType (00 01 00 00), OpenType ('OTTO'), or Apple TrueType ('true')
        val isTtf = b0 == 0x00 && b1 == 0x01 && b2 == 0x00 && b3 == 0x00
        val isOtf = b0 == 'O'.code && b1 == 'T'.code && b2 == 'T'.code && b3 == 'O'.code
        val isTrue = b0 == 't'.code && b1 == 'r'.code && b2 == 'u'.code && b3 == 'e'.code
        return isTtf || isOtf || isTrue
    }

    /**
     * Parses the TrueType/OpenType OS/2 table fsType field.
     * Bit 1 (0x0002) indicates Restricted License embedding — never extract those.
     */
    fun isRestrictedEmbedding(bytes: ByteArray): Boolean {
        return runCatching {
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
            val numTables = buf.getShort(4).toInt() and 0xFFFF
            var pos = 12
            for (i in 0 until numTables) {
                if (pos + 16 > bytes.size) break
                val tag = String(bytes, pos, 4, Charsets.US_ASCII)
                val offset = buf.getInt(pos + 8)
                val length = buf.getInt(pos + 12)
                if (tag == "OS/2" && offset >= 0 && offset + 10 <= bytes.size && length >= 10) {
                    val fsType = buf.getShort(offset + 8).toInt() and 0xFFFF
                    return (fsType and 0x0002) != 0 && (fsType and 0x000C) == 0
                }
                pos += 16
            }
            false
        }.getOrDefault(false)
    }

    /**
     * Checks whether a given Android Typeface physically contains glyphs for every
     * non-whitespace character (critical for subsetted PDF fonts & ₹ U+20B9).
     */
    fun typefaceCoversText(typeface: Typeface, text: String): Boolean {
        val paint = Paint().apply { this.typeface = typeface }
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val charCount = Character.charCount(cp)
            if (!Character.isWhitespace(cp)) {
                val slice = text.substring(i, i + charCount)
                if (!paint.hasGlyph(slice)) return false
            }
            i += charCount
        }
        return true
    }

    /**
     * Matches the closest visual font family & weight grade using actual PDFontDescriptor
     * metadata (fixed-pitch, serif, italicAngle, stemV, fontWeight) and font name aliases.
     */
    fun matchFontFromPdfFont(
        text: String,
        font: PDFont?,
        fallbackFontName: String,
    ): FontMatchResult {
        val descriptor = font?.fontDescriptor
        val rawName = (font?.name ?: fallbackFontName).substringAfter('+') // strip subset prefix ABCDEF+
        val lower = rawName.lowercase()

        val flagFixedPitch = descriptor?.isFixedPitch == true ||
            lower.contains("mono") || lower.contains("courier") ||
            lower.contains("consolas") || lower.contains("menlo") || lower.contains("lucida console")
        val flagSerif = !flagFixedPitch && (
            descriptor?.isSerif == true ||
                lower.contains("times") || lower.contains("serif") ||
                lower.contains("georgia") || lower.contains("garamond") ||
                lower.contains("palatino") || lower.contains("cambria") ||
                lower.contains("book") || lower.contains("minion")
            )
        val flagItalic = descriptor?.isItalic == true ||
            (descriptor?.italicAngle ?: 0f) < -1f ||
            lower.contains("italic") || lower.contains("oblique")

        val descriptorWeight = descriptor?.fontWeight?.toInt()?.takeIf { it in 100..900 }
        val stemWeight = descriptor?.stemV?.takeIf { it > 0f }?.let { stemV ->
            when {
                stemV >= 165f -> 900
                stemV >= 135f -> 800
                stemV >= 105f -> 700
                stemV >= 90f -> 600
                stemV >= 78f -> 500
                else -> 400
            }
        }
        val nameWeight = when {
            lower.contains("black") -> 900
            lower.contains("extrabold") || lower.contains("heavy") || lower.contains("ultra") -> 800
            lower.contains("semibold") || lower.contains("demi") -> 600
            lower.contains("bold") || descriptor?.isForceBold == true -> 700
            lower.contains("medium") -> 500
            lower.contains("light") || lower.contains("thin") -> 300
            else -> null
        }
        val resolvedWeight = (nameWeight ?: descriptorWeight ?: stemWeight ?: 400).coerceIn(300, 900)
        val isBold = resolvedWeight >= 600

        val baseFamily = when {
            flagFixedPitch -> "monospace"
            flagSerif -> "serif"
            lower.contains("inter") || lower.contains("segoe") || lower.contains("sfpro") ||
                lower.contains("calibri") || lower.contains("roboto") -> "inter"
            else -> "noto_sans"
        }
        val effectiveFamily = FontRegistry.detectScriptFontId(text, baseFamily)
        val reason = buildString {
            when {
                effectiveFamily == "noto_sans_bengali" -> append("Bengali script match")
                effectiveFamily == "noto_sans_devanagari" -> append("Devanagari script match")
                flagFixedPitch -> append("Fixed-pitch metric match")
                flagSerif -> append("Serif descriptor match")
                baseFamily == "inter" -> append("Geometric sans match")
                else -> append("Neutral sans metric match")
            }
            append(" · $resolvedWeight")
        }

        return FontMatchResult(
            fontFamilyId = effectiveFamily,
            weightValue = resolvedWeight,
            isBold = isBold,
            isItalic = flagItalic,
            isFixedPitch = flagFixedPitch,
            isSerif = flagSerif,
            reason = reason,
        )
    }

    /**
     * Infers realistic line height multipliers from adjacent native/OCR baselines on a page.
     */
    fun inferLineHeightMultiplier(
        line: TextElement,
        allLinesOnPage: List<TextElement>,
    ): Float {
        val candidates = allLinesOnPage
            .filter {
                it.id != line.id &&
                    abs(it.originalBounds.left - line.originalBounds.left) < 40f &&
                    abs(it.fontSizePt - line.fontSizePt) <= line.fontSizePt * 0.25f
            }
            .map { abs(it.originalBaselineYPt - line.originalBaselineYPt) }
            .filter { it in (line.fontSizePt * 0.9f)..(line.fontSizePt * 2.2f) }
            .sorted()
        val delta = candidates.firstOrNull() ?: return 1.18f
        return (delta / line.fontSizePt.coerceAtLeast(1f)).coerceIn(1.0f, 2.2f)
    }

    /**
     * Detects right-aligned financial/numerical columns by checking if >= 2 numeric elements
     * on the same page share a right edge within 4.5 pt (classic invoice/ticket tables).
     */
    fun applyTabularColumnAlignments(
        elements: List<TextElement>,
        pageWidthPt: Float,
    ): List<TextElement> {
        val numericItems = elements.filter { isCurrencyOrNumeric(it.originalText) }
        return elements.map { elem ->
            val numeric = isCurrencyOrNumeric(elem.originalText)
            if (!numeric) {
                elem.copy(isCurrencyOrNumeric = false)
            } else {
                val sharesRightEdge = numericItems.count { other ->
                    other.id != elem.id &&
                        abs(other.originalBounds.right - elem.originalBounds.right) <= 4.5f &&
                        abs(other.originalBaselineYPt - elem.originalBaselineYPt) > elem.fontSizePt * 0.7f
                } >= 1
                val inRightColumn = elem.originalBounds.right > pageWidthPt * 0.62f &&
                    elem.originalText.contains(Regex("[₹$€£]|\\d+\\.\\d{2}"))
                val detectedAlign = if (sharesRightEdge || inRightColumn) {
                    TextAlignment.RIGHT
                } else {
                    elem.alignment
                }
                elem.copy(
                    isCurrencyOrNumeric = true,
                    alignment = detectedAlign,
                    detectedOriginalAlignment = detectedAlign,
                )
            }
        }
    }

    /**
     * Computes exact safe horizontal space before hitting the adjacent word on the same line
     * so replacing a word inside a sentence does not overlap surrounding words.
     */
    fun computeAvailableWidthPt(
        element: TextElement,
        samePageWords: List<TextElement>,
        pageWidthPt: Float,
    ): Float {
        val siblings = samePageWords.filter { other ->
            other.id != element.id &&
                !other.isDeleted &&
                abs(other.originalBaselineYPt - element.originalBaselineYPt) <= element.fontSizePt * 0.55f
        }
        val minClearance = (element.fontSizePt * 0.22f).coerceAtLeast(1.8f)

        return if (element.alignment == TextAlignment.RIGHT) {
            val prevWord = siblings
                .filter { it.originalBounds.right <= element.originalBounds.left + 1f }
                .maxByOrNull { it.originalBounds.right }
            if (prevWord != null) {
                max(element.originalBounds.width, element.originalBounds.right - (prevWord.originalBounds.right + minClearance))
            } else {
                max(element.originalBounds.width, element.originalBounds.right - 12f)
            }
        } else {
            val nextWord = siblings
                .filter { it.originalBounds.left >= element.originalBounds.right - 1f }
                .minByOrNull { it.originalBounds.left }
            if (nextWord != null) {
                max(element.originalBounds.width, (nextWord.originalBounds.left - minClearance) - element.originalBounds.left)
            } else {
                max(element.originalBounds.width, (pageWidthPt - 12f) - element.originalBounds.left)
            }
        }
    }

    /**
     * Adaptive text width management following strict typographic priority:
     * 1. Keep exact font size, spacing, and 100% width when it fits.
     * 2. Slightly tighten character spacing (down to -0.045em) without distorting glyphs.
     * 3. Apply controlled horizontal scaling (down to 85%) only as a last resort.
     * 4. Otherwise flag explicit OVERFLOW with exact overflow points (never silently distort).
     */
    fun computeAdaptiveFit(
        text: String,
        targetWidthPt: Float,
        fontSizePt: Float,
        baseLetterSpacingPt: Float = 0f,
        measureWidthPt: (letterSpacingPt: Float, scaleXPct: Float) -> Float,
    ): AdaptiveWidthFit {
        val safeTarget = targetWidthPt.coerceAtLeast(4f)
        val naturalWidth = measureWidthPt(baseLetterSpacingPt, 100f)
        if (text.isEmpty() || naturalWidth <= safeTarget * 1.015f) {
            return AdaptiveWidthFit(
                status = WidthFitStatus.EXACT_FIT,
                letterSpacingPt = baseLetterSpacingPt,
                horizontalScalePct = 100f,
                naturalWidthPt = naturalWidth,
                fittedWidthPt = naturalWidth,
                availableWidthPt = safeTarget,
                overflowPt = 0f,
            )
        }

        val charGaps = (text.length - 1).coerceAtLeast(1)
        val excessPt = naturalWidth - safeTarget
        val minSpacingPt = baseLetterSpacingPt - (fontSizePt * MAX_TIGHTEN_TRACKING_EM)
        val neededSpacingPt = baseLetterSpacingPt - (excessPt / charGaps.toFloat())

        if (neededSpacingPt >= minSpacingPt) {
            val tightened = measureWidthPt(neededSpacingPt, 100f)
            return AdaptiveWidthFit(
                status = WidthFitStatus.TIGHTENED_SPACING,
                letterSpacingPt = neededSpacingPt,
                horizontalScalePct = 100f,
                naturalWidthPt = naturalWidth,
                fittedWidthPt = tightened,
                availableWidthPt = safeTarget,
                overflowPt = max(0f, tightened - safeTarget),
            )
        }

        // At max safe tightening, test controlled horizontal scaling (85%..100%)
        val widthAtMinSpacing = measureWidthPt(minSpacingPt, 100f)
        val rawScalePct = (safeTarget / widthAtMinSpacing.coerceAtLeast(1f)) * 100f
        if (rawScalePct >= MIN_SAFE_HORIZONTAL_SCALE_PCT) {
            val clampedScale = rawScalePct.coerceIn(MIN_SAFE_HORIZONTAL_SCALE_PCT, 100f)
            val scaledWidth = measureWidthPt(minSpacingPt, clampedScale)
            return AdaptiveWidthFit(
                status = WidthFitStatus.SCALED_HORIZONTALLY,
                letterSpacingPt = minSpacingPt,
                horizontalScalePct = clampedScale,
                naturalWidthPt = naturalWidth,
                fittedWidthPt = scaledWidth,
                availableWidthPt = safeTarget,
                overflowPt = max(0f, scaledWidth - safeTarget),
            )
        }

        val minAllowedWidth = measureWidthPt(minSpacingPt, MIN_SAFE_HORIZONTAL_SCALE_PCT)
        return AdaptiveWidthFit(
            status = WidthFitStatus.OVERFLOW,
            letterSpacingPt = minSpacingPt,
            horizontalScalePct = MIN_SAFE_HORIZONTAL_SCALE_PCT,
            naturalWidthPt = naturalWidth,
            fittedWidthPt = minAllowedWidth,
            availableWidthPt = safeTarget,
            overflowPt = max(0f, minAllowedWidth - safeTarget),
        )
    }

    /**
     * Computes live QA comparison metrics between an edited TextElement and its original
     * extracted/OCR baseline, font metrics, and neighboring sibling words.
     */
    fun computeQualityReport(
        edited: TextElement,
        measuredWidthPt: Float,
        sameLineNeighbors: List<TextElement> = emptyList(),
    ): TypographyQualityReport {
        val anchorLeft = when (edited.alignment) {
            TextAlignment.RIGHT -> edited.originalBounds.right - measuredWidthPt
            TextAlignment.CENTER -> edited.originalBounds.centerX - measuredWidthPt / 2f
            TextAlignment.LEFT -> edited.originalBounds.left
        }
        val anchorRight = anchorLeft + measuredWidthPt

        val overlapsNeighbor = sameLineNeighbors.any { n ->
            n.id != edited.id &&
                !n.isDeleted &&
                abs(n.originalBaselineYPt - edited.baselineYPt) <= edited.fontSizePt * 0.55f &&
                anchorLeft < n.originalBounds.right - 0.5f &&
                anchorRight > n.originalBounds.left + 0.5f
        }

        val unwantedSpacing = abs(edited.letterSpacingPt - edited.originalLetterSpacingPt) >
            edited.fontSizePt * 0.08f ||
            edited.horizontalScalePct < MIN_SAFE_HORIZONTAL_SCALE_PCT

        val currencyOk = !edited.isCurrencyOrNumeric || (
            edited.detectedOriginalAlignment != TextAlignment.RIGHT ||
                abs(anchorRight - edited.originalBounds.right) <= 1.0f
            )

        return TypographyQualityReport(
            fontSizeDeltaPt = edited.fontSizePt - edited.detectedFontSizePt,
            baselineDeltaPt = edited.baselineYPt - edited.originalBaselineYPt,
            bboxLeftDeltaPt = edited.bounds.left - edited.originalBounds.left,
            bboxTopDeltaPt = edited.bounds.top - edited.originalBounds.top,
            weightDelta = edited.fontWeightValue - edited.detectedFontWeight,
            horizontalScalePct = edited.horizontalScalePct,
            letterSpacingDeltaPt = edited.letterSpacingPt - edited.originalLetterSpacingPt,
            hasOverlapRisk = overlapsNeighbor,
            hasUnwantedSpacing = unwantedSpacing,
            currencyAlignedOk = currencyOk,
        )
    }

    /**
     * Exact anchored X coordinate in PDF point space ensuring right-aligned financial columns
     * stay locked to originalBounds.right and left-aligned words stay locked to originalBounds.left.
     */
    fun computeAnchoredLeftX(elem: TextElement, renderedWidthPt: Float): Float {
        return when (elem.alignment) {
            TextAlignment.LEFT -> elem.bounds.left
            TextAlignment.CENTER -> elem.bounds.left + (elem.bounds.width - renderedWidthPt) / 2f
            TextAlignment.RIGHT -> elem.bounds.right - renderedWidthPt
        }
    }

    fun measureApproxWidthPt(
        text: String,
        fontSizePt: Float,
        letterSpacingPt: Float,
        horizontalScalePct: Float,
        isFixedPitch: Boolean,
        isBold: Boolean,
    ): Float {
        if (text.isEmpty()) return 0f
        var units = 0f
        for (ch in text) {
            units += when {
                isFixedPitch -> 0.60f
                ch == ' ' -> 0.28f
                ch in "ilI.,:;!|'" -> 0.27f
                ch in "mwMW@" -> 0.84f
                ch == '₹' -> 0.56f
                ch.isDigit() -> 0.55f
                ch.isUpperCase() -> 0.66f
                else -> 0.51f
            }
        }
        val boldFactor = if (isBold) 1.05f else 1.0f
        val gaps = max(0, text.length - 1)
        val raw = (units * fontSizePt * boldFactor) + (gaps * letterSpacingPt)
        return (raw * (horizontalScalePct / 100f)).coerceAtLeast(0f)
    }

    fun formatRect(rect: PdfRect): String =
        String.format("(%.1f, %.1f) %.1f×%.1f pt", rect.left, rect.top, rect.width, rect.height)
}
