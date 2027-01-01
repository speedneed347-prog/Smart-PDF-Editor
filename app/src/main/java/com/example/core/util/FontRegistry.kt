package com.example.core.util

import android.content.Context
import android.graphics.Typeface
import androidx.core.content.res.ResourcesCompat
import com.example.R
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream

/**
 * Central font registry serving both Android Canvas/Compose previews and
 * PDFBox Unicode embedding (PDType0Font) for English, Bengali, and Hindi.
 */
object FontRegistry {

    data class FontOption(
        val id: String,
        val displayName: String,
        val scriptHint: String,
        val resId: Int,
        val isBundledTtf: Boolean,
    )

    val availableFonts = listOf(
        FontOption("noto_sans", "Noto Sans", "Latin / General", R.font.noto_sans, true),
        FontOption("inter", "Inter", "UI Sans", R.font.inter, true),
        FontOption("noto_sans_bengali", "Noto Sans Bengali", "বাংলা (Bengali)", R.font.noto_sans_bengali, true),
        FontOption("noto_sans_devanagari", "Noto Sans Devanagari", "हिन्दी (Hindi)", R.font.noto_sans_devanagari, true),
        FontOption("serif", "Times / Serif", "Classic Print", R.font.noto_sans, false),
        FontOption("monospace", "Courier / Mono", "Fixed Width", R.font.noto_sans, false),
    )

    fun detectScriptFontId(text: String, fallbackFontId: String = "noto_sans"): String {
        val hasBengali = text.any { it.code in 0x0980..0x09FF }
        val hasDevanagari = text.any { it.code in 0x0900..0x097F }
        return when {
            hasBengali -> "noto_sans_bengali"
            hasDevanagari -> "noto_sans_devanagari"
            else -> fallbackFontId
        }
    }

    fun requiresUnicodeEmbedding(text: String): Boolean {
        return text.any { it.code > 127 }
    }

    fun displayNameForId(fontId: String): String =
        availableFonts.firstOrNull { it.id == fontId }?.displayName ?: "Noto Sans"

    /**
     * Resolves an Android Typeface for accurate glyph shaping (including Bengali/Devanagari
     * conjuncts via HarfBuzz inside StaticLayout/Canvas) when rendering previews or patches.
     * Reuses an extracted embedded PDF font directly when available and covering all glyphs.
     */
    fun getAndroidTypeface(
        context: Context,
        fontId: String,
        text: String,
        bold: Boolean,
        italic: Boolean,
        embeddedFontPath: String? = null,
    ): Typeface {
        val hasIndic = text.any { it.code in 0x0980..0x09FF || it.code in 0x0900..0x097F }
        if (!embeddedFontPath.isNullOrBlank() && !hasIndic) {
            val file = File(embeddedFontPath)
            if (file.exists() && file.length() > 256L) {
                runCatching {
                    val embedded = Typeface.createFromFile(file)
                    if (com.example.domain.engine.TypographyEngine.typefaceCoversText(embedded, text)) {
                        return embedded
                    }
                }
            }
        }

        val effectiveId = detectScriptFontId(text, fontId)
        val style = when {
            bold && italic -> Typeface.BOLD_ITALIC
            bold -> Typeface.BOLD
            italic -> Typeface.ITALIC
            else -> Typeface.NORMAL
        }
        val base = when (effectiveId) {
            "noto_sans_bengali" -> ResourcesCompat.getFont(context, R.font.noto_sans_bengali)
            "noto_sans_devanagari" -> ResourcesCompat.getFont(context, R.font.noto_sans_devanagari)
            "inter" -> ResourcesCompat.getFont(context, R.font.inter)
            "serif" -> Typeface.SERIF
            "monospace" -> Typeface.MONOSPACE
            else -> ResourcesCompat.getFont(context, R.font.noto_sans)
        } ?: Typeface.SANS_SERIF
        return Typeface.create(base, style)
    }

    /**
     * Loads a PDFBox font into the target PDDocument. Prefers reusing an extracted
     * embedded PDF TrueType font if it encodes the replacement text cleanly (including ₹),
     * otherwise selects matched bundled PDType0Font for Unicode/Indic or standard Type1.
     */
    fun loadPdfFont(
        context: Context,
        document: PDDocument,
        requestedFontId: String,
        text: String,
        bold: Boolean,
        italic: Boolean,
        embeddedFontPath: String? = null,
    ): Pair<PDFont, Boolean> {
        val scriptId = detectScriptFontId(text, requestedFontId)
        val hasIndic = scriptId == "noto_sans_bengali" || scriptId == "noto_sans_devanagari"

        // 1. Reuse extracted embedded PDF font if valid and covers every character
        if (!embeddedFontPath.isNullOrBlank() && !hasIndic) {
            val file = File(embeddedFontPath)
            if (file.exists() && file.length() > 256L) {
                runCatching {
                    val embedded = PDType0Font.load(document, file)
                    // Verify encoding succeeds for all characters (rejects subsetted fonts missing new glyphs)
                    embedded.encode(text.replace('\n', ' '))
                    return embedded to true
                }
            }
        }

        val needsUnicode = requiresUnicodeEmbedding(text) || hasIndic

        if (!needsUnicode) {
            val stdFont = when (requestedFontId) {
                "serif" -> when {
                    bold && italic -> PDType1Font.TIMES_BOLD_ITALIC
                    bold -> PDType1Font.TIMES_BOLD
                    italic -> PDType1Font.TIMES_ITALIC
                    else -> PDType1Font.TIMES_ROMAN
                }
                "monospace" -> when {
                    bold && italic -> PDType1Font.COURIER_BOLD_OBLIQUE
                    bold -> PDType1Font.COURIER_BOLD
                    italic -> PDType1Font.COURIER_OBLIQUE
                    else -> PDType1Font.COURIER
                }
                else -> when {
                    bold && italic -> PDType1Font.HELVETICA_BOLD_OBLIQUE
                    bold -> PDType1Font.HELVETICA_BOLD
                    italic -> PDType1Font.HELVETICA_OBLIQUE
                    else -> PDType1Font.HELVETICA
                }
            }
            return stdFont to false
        }

        val fontRes = when (scriptId) {
            "noto_sans_bengali" -> R.font.noto_sans_bengali
            "noto_sans_devanagari" -> R.font.noto_sans_devanagari
            "inter" -> R.font.inter
            else -> R.font.noto_sans
        }
        return try {
            val cachedFontFile = ensureFontCachedOnDisk(context, scriptId, fontRes)
            val embedded = PDType0Font.load(document, cachedFontFile)
            embedded to true
        } catch (_: Exception) {
            try {
                val bytes = context.resources.openRawResource(fontRes).use { it.readBytes() }
                PDType0Font.load(document, ByteArrayInputStream(bytes), true) to true
            } catch (_: Exception) {
                PDType1Font.HELVETICA to false
            }
        }
    }

    private fun ensureFontCachedOnDisk(context: Context, key: String, resId: Int): File {
        val dir = File(context.cacheDir, "embedded_fonts").apply { mkdirs() }
        val file = File(dir, "$key.ttf")
        if (!file.exists() || file.length() == 0L) {
            context.resources.openRawResource(resId).use { src ->
                FileOutputStream(file).use { dst ->
                    src.copyTo(dst)
                }
            }
        }
        return file
    }

    /**
     * Checks whether a PDF font name closely matches one of our bundled/standard
     * fonts so the Export screen can warn honestly if substitution occurred.
     */
    fun isExactFontAvailable(originalPdfFontName: String): Boolean {
        val normalized = originalPdfFontName.lowercase()
        return listOf(
            "helvetica", "times", "courier", "arial", "noto", "inter",
            "bengali", "devanagari",
        ).any { normalized.contains(it) }
    }
}
