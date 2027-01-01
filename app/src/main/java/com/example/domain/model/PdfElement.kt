package com.example.domain.model

import android.graphics.RectF
import java.util.UUID

enum class PageClassification(val label: String, val badgeShort: String, val engineSubtitle: String) {
    NATIVE_TEXT(
        label = "Native Text",
        badgeShort = "NATIVE",
        engineSubtitle = "Native content stream · Vector safe",
    ),
    SCANNED_RASTER(
        label = "Scanned Raster",
        badgeShort = "SCANNED",
        engineSubtitle = "Visual patch layer · Background matched",
    ),
}

enum class TextAlignment {
    LEFT,
    CENTER,
    RIGHT,
}

enum class SelectionGranularity(val label: String) {
    WORD("Word"),
    LINE("Line"),
}

enum class EditorTool(val label: String) {
    SELECT("Select"),
    EDIT("Edit"),
    DELETE("Delete"),
    REPLACE("Replace"),
    ADD_TEXT("Add Text"),
    ADD_IMAGE("Image"),
    HIGHLIGHT("Highlight"),
    UNDERLINE("Underline"),
    STRIKETHROUGH("Strike"),
    DRAW("Draw"),
    ERASER("Eraser"),
}

enum class AnnotationKind {
    HIGHLIGHT,
    UNDERLINE,
    STRIKETHROUGH,
}

enum class OcrLanguage(val label: String, val scriptLabel: String) {
    ENGLISH("English", "ML Kit Latin"),
    HINDI("हिन्दी", "ML Kit Devanagari"),
    BENGALI("বাংলা", "Tesseract ben"),
}

enum class ElementSource {
    PDF_NATIVE,
    OCR_DETECTED,
    USER_ADDED,
}

/**
 * Coordinates stored in top-left PDF point space (0..pageWidthPt, 0..pageHeightPt),
 * independent of zoom or screen density.
 */
data class PdfRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = (right - left).coerceAtLeast(1f)
    val height: Float get() = (bottom - top).coerceAtLeast(1f)
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f

    fun contains(x: Float, y: Float, slop: Float = 4f): Boolean =
        x >= left - slop && x <= right + slop && y >= top - slop && y <= bottom + slop

    fun toRectF(): RectF = RectF(left, top, right, bottom)
}

data class TextElement(
    val id: String = UUID.randomUUID().toString(),
    val pageIndex: Int,
    val originalText: String,
    val text: String,
    val originalBounds: PdfRect,
    val bounds: PdfRect,
    val fontFamilyId: String = "noto_sans",
    val originalFontName: String = "Helvetica",
    val fontSizePt: Float = 12f,
    val isBold: Boolean = false,
    val isItalic: Boolean = false,
    val isUnderline: Boolean = false,
    val fontWeightValue: Int = if (isBold) 700 else 400,
    val textColorArgb: Int = 0xFF0F172A.toInt(),
    val backgroundColorArgb: Int = 0xFFFFFFFF.toInt(),
    val alignment: TextAlignment = TextAlignment.LEFT,
    val rotationDeg: Float = 0f,
    val source: ElementSource = ElementSource.PDF_NATIVE,
    val isModified: Boolean = false,
    val isDeleted: Boolean = false,
    val lineGroupId: String = id,
    val ocrConfidence: Float? = null,
    val styleAutoMatched: Boolean = false,
    val detectedFontSizePt: Float = fontSizePt,
    val detectedFontWeight: Int = fontWeightValue,
    val detectedTextColorArgb: Int = textColorArgb,
    val detectedBgColorArgb: Int = backgroundColorArgb,
    val detectedInkDensity: Float = 0f,
    val detectedIsBold: Boolean = isBold,
    val detectedIsItalic: Boolean = isItalic,
) {
    val requiresPatchLayer: Boolean get() = source == ElementSource.OCR_DETECTED
    val engineSubtitle: String
        get() = when {
            source == ElementSource.OCR_DETECTED -> "Visual patch layer · Background matched"
            source == ElementSource.USER_ADDED -> "New text layer · Vector/Unicode safe"
            else -> "Native content stream · Vector safe"
        }
}

data class OverlayImageElement(
    val id: String = UUID.randomUUID().toString(),
    val pageIndex: Int,
    val imagePath: String,
    val bounds: PdfRect,
    val rotationDeg: Float = 0f,
)

data class AnnotationMark(
    val id: String = UUID.randomUUID().toString(),
    val pageIndex: Int,
    val kind: AnnotationKind,
    val bounds: PdfRect,
    val colorArgb: Int,
)

data class StrokePoint(val x: Float, val y: Float)

data class FreehandStroke(
    val id: String = UUID.randomUUID().toString(),
    val pageIndex: Int,
    val points: List<StrokePoint>,
    val colorArgb: Int = 0xFF1B365D.toInt(),
    val strokeWidthPt: Float = 2.5f,
)

data class PageModel(
    val pageIndex: Int,
    val widthPt: Float,
    val heightPt: Float,
    val classification: PageClassification,
    val nativeCharCount: Int,
    val wordElements: List<TextElement> = emptyList(),
    val lineElements: List<TextElement> = emptyList(),
    val addedTextElements: List<TextElement> = emptyList(),
    val imageElements: List<OverlayImageElement> = emptyList(),
    val annotations: List<AnnotationMark> = emptyList(),
    val strokes: List<FreehandStroke> = emptyList(),
    val ocrLanguageApplied: OcrLanguage? = null,
) {
    fun selectableElements(granularity: SelectionGranularity): List<TextElement> {
        val base = when (granularity) {
            SelectionGranularity.WORD -> wordElements
            SelectionGranularity.LINE -> lineElements
        }
        return base + addedTextElements
    }
}

data class ExportWarning(
    val title: String,
    val detail: String,
    val isCritical: Boolean = false,
)
