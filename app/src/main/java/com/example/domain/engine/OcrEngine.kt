package com.example.domain.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import com.example.core.util.ColorSampler
import com.example.core.util.FontRegistry
import com.example.core.util.SafFileHelper
import com.example.domain.model.ElementSource
import com.example.domain.model.OcrLanguage
import com.example.domain.model.PdfRect
import com.example.domain.model.TextElement
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.googlecode.tesseract.android.TessBaseAPI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.util.UUID

sealed interface OcrResult {
    data class Success(
        val language: OcrLanguage,
        val words: List<TextElement>,
        val lines: List<TextElement>,
    ) : OcrResult

    data class BengaliModelMissing(
        val expectedPath: String,
    ) : OcrResult

    data class Failure(val message: String) : OcrResult
}

/**
 * Dual-Engine OCR pipeline (models download automatically from official sources
 * on first launch and run 100% offline afterward):
 * - English / Latin: Google Play Services ML Kit Text Recognition (unbundled)
 * - Hindi / Devanagari: Google Play Services ML Kit Devanagari Recognition (unbundled)
 * - Bengali: Tesseract4Android with official ben.traineddata (never substitutes Latin OCR)
 */
class OcrEngine(private val context: Context) {

    fun isBengaliModelInstalled(): Boolean {
        val model = SafFileHelper.bengaliTrainedDataFile(context)
        return model.exists() && model.length() > 1024L
    }

    suspend fun recognizePage(
        pageBitmap: Bitmap,
        pageIndex: Int,
        pageWidthPt: Float,
        pageHeightPt: Float,
        language: OcrLanguage,
    ): OcrResult = withContext(Dispatchers.Default) {
        val scaleX = pageWidthPt / pageBitmap.width.coerceAtLeast(1).toFloat()
        val scaleY = pageHeightPt / pageBitmap.height.coerceAtLeast(1).toFloat()

        when (language) {
            OcrLanguage.ENGLISH -> runMlKit(
                bitmap = pageBitmap,
                pageIndex = pageIndex,
                scaleX = scaleX,
                scaleY = scaleY,
                language = language,
                isDevanagari = false,
            )
            OcrLanguage.HINDI -> runMlKit(
                bitmap = pageBitmap,
                pageIndex = pageIndex,
                scaleX = scaleX,
                scaleY = scaleY,
                language = language,
                isDevanagari = true,
            )
            OcrLanguage.BENGALI -> runTesseractBengali(
                bitmap = pageBitmap,
                pageIndex = pageIndex,
                scaleX = scaleX,
                scaleY = scaleY,
            )
        }
    }

    private suspend fun runMlKit(
        bitmap: Bitmap,
        pageIndex: Int,
        scaleX: Float,
        scaleY: Float,
        language: OcrLanguage,
        isDevanagari: Boolean,
    ): OcrResult {
        val recognizer = if (isDevanagari) {
            TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build())
        } else {
            TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        }
        return try {
            val image = InputImage.fromBitmap(bitmap, 0)
            val result = recognizer.process(image).await()
            val words = mutableListOf<TextElement>()
            val lines = mutableListOf<TextElement>()

            for (block in result.textBlocks) {
                for (line in block.lines) {
                    val lineBox = line.boundingBox ?: continue
                    val lineRectPx = RectF(lineBox)
                    val linePdfRect = PdfRect(
                        left = lineBox.left * scaleX,
                        top = lineBox.top * scaleY,
                        right = lineBox.right * scaleX,
                        bottom = lineBox.bottom * scaleY,
                    )
                    val pxPerPtY = if (scaleY > 0f) 1f / scaleY else 1f
                    val lineStyle = ColorSampler.analyzeTextStyle(
                        bitmap = bitmap,
                        boxInBitmapPx = lineRectPx,
                        pxPerPtY = pxPerPtY,
                        hintFontSizePt = (linePdfRect.height * 0.80f).coerceIn(6f, 64f),
                    )
                    val lineId = UUID.randomUUID().toString()
                    val fontSizePt = (lineStyle.measuredFontSizePt ?: (linePdfRect.height * 0.80f)).coerceIn(6f, 64f)
                    val fontId = if (isDevanagari) "noto_sans_devanagari" else "noto_sans"

                    lines.add(
                        TextElement(
                            id = lineId,
                            pageIndex = pageIndex,
                            originalText = line.text,
                            text = line.text,
                            originalBounds = linePdfRect,
                            bounds = linePdfRect,
                            fontFamilyId = FontRegistry.detectScriptFontId(line.text, fontId),
                            originalFontName = if (isDevanagari) "OCR Devanagari" else "OCR Latin",
                            fontSizePt = fontSizePt,
                            isBold = lineStyle.isBold,
                            fontWeightValue = lineStyle.estimatedFontWeight,
                            textColorArgb = lineStyle.inkColorArgb,
                            backgroundColorArgb = lineStyle.backgroundColorArgb,
                            source = ElementSource.OCR_DETECTED,
                            lineGroupId = lineId,
                            ocrConfidence = line.confidence,
                            styleAutoMatched = true,
                            detectedInkDensity = lineStyle.inkDensity,
                        )
                    )

                    for (el in line.elements) {
                        val wBox = el.boundingBox ?: continue
                        val wRectPx = RectF(wBox)
                        val wPdfRect = PdfRect(
                            left = wBox.left * scaleX,
                            top = wBox.top * scaleY,
                            right = wBox.right * scaleX,
                            bottom = wBox.bottom * scaleY,
                        )
                        val wStyle = ColorSampler.analyzeTextStyle(
                            bitmap = bitmap,
                            boxInBitmapPx = wRectPx,
                            pxPerPtY = pxPerPtY,
                            hintFontSizePt = (wPdfRect.height * 0.80f).coerceIn(6f, 64f),
                        )
                        words.add(
                            TextElement(
                                pageIndex = pageIndex,
                                originalText = el.text,
                                text = el.text,
                                originalBounds = wPdfRect,
                                bounds = wPdfRect,
                                fontFamilyId = FontRegistry.detectScriptFontId(el.text, fontId),
                                originalFontName = if (isDevanagari) "OCR Devanagari" else "OCR Latin",
                                fontSizePt = (wStyle.measuredFontSizePt ?: (wPdfRect.height * 0.80f)).coerceIn(6f, 64f),
                                isBold = wStyle.isBold,
                                fontWeightValue = wStyle.estimatedFontWeight,
                                textColorArgb = wStyle.inkColorArgb,
                                backgroundColorArgb = wStyle.backgroundColorArgb,
                                source = ElementSource.OCR_DETECTED,
                                lineGroupId = lineId,
                                ocrConfidence = el.confidence,
                                styleAutoMatched = true,
                                detectedInkDensity = wStyle.inkDensity,
                            )
                        )
                    }
                }
            }
            val enrichedLines = TypographyEngine.applyTabularColumnAlignments(lines, scaleX * bitmap.width)
            val enrichedWords = TypographyEngine.applyTabularColumnAlignments(words, scaleX * bitmap.width)
            OcrResult.Success(language = language, words = enrichedWords, lines = enrichedLines)
        } catch (e: Exception) {
            OcrResult.Failure(e.localizedMessage ?: "Offline OCR recognition failed.")
        } finally {
            runCatching { recognizer.close() }
        }
    }

    private fun runTesseractBengali(
        bitmap: Bitmap,
        pageIndex: Int,
        scaleX: Float,
        scaleY: Float,
    ): OcrResult {
        val modelFile = SafFileHelper.bengaliTrainedDataFile(context)
        if (!modelFile.exists() || modelFile.length() <= 1024L) {
            return OcrResult.BengaliModelMissing(modelFile.absolutePath)
        }

        val dataPath = SafFileHelper.tessdataDir(context).parentFile?.absolutePath
            ?: return OcrResult.Failure("Unable to locate Tesseract data directory.")

        var tess: TessBaseAPI? = null
        return try {
            tess = TessBaseAPI()
            val initialized = tess.init(dataPath, "ben")
            if (!initialized) {
                return OcrResult.Failure(
                    "Failed to initialize Tesseract Bengali engine with ben.traineddata."
                )
            }
            tess.pageSegMode = TessBaseAPI.PageSegMode.PSM_AUTO
            tess.setImage(bitmap)
            // Force recognition before reading iterator
            tess.utF8Text

            val words = mutableListOf<TextElement>()
            val lines = mutableListOf<TextElement>()
            val iterator = tess.resultIterator
            if (iterator != null) {
                iterator.begin()
                var currentLineId = UUID.randomUUID().toString()
                // Collect lines
                do {
                    val lineText = iterator.getUTF8Text(TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE)
                        ?.trim().orEmpty()
                    val lineRect = iterator.getBoundingRect(TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE)
                    if (lineText.isNotEmpty() && lineRect != null && !lineRect.isEmpty) {
                        currentLineId = UUID.randomUUID().toString()
                        val pxRect = RectF(lineRect)
                        val pdfRect = PdfRect(
                            left = lineRect.left * scaleX,
                            top = lineRect.top * scaleY,
                            right = lineRect.right * scaleX,
                            bottom = lineRect.bottom * scaleY,
                        )
                        val pxPerPtY = if (scaleY > 0f) 1f / scaleY else 1f
                        val style = ColorSampler.analyzeTextStyle(
                            bitmap = bitmap,
                            boxInBitmapPx = pxRect,
                            pxPerPtY = pxPerPtY,
                            hintFontSizePt = (pdfRect.height * 0.76f).coerceIn(7f, 60f),
                        )
                        lines.add(
                            TextElement(
                                id = currentLineId,
                                pageIndex = pageIndex,
                                originalText = lineText,
                                text = lineText,
                                originalBounds = pdfRect,
                                bounds = pdfRect,
                                fontFamilyId = "noto_sans_bengali",
                                originalFontName = "Tesseract ben",
                                fontSizePt = (style.measuredFontSizePt ?: (pdfRect.height * 0.76f)).coerceIn(7f, 60f),
                                isBold = style.isBold,
                                fontWeightValue = style.estimatedFontWeight,
                                textColorArgb = style.inkColorArgb,
                                backgroundColorArgb = style.backgroundColorArgb,
                                source = ElementSource.OCR_DETECTED,
                                lineGroupId = currentLineId,
                                ocrConfidence = iterator.confidence(TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE) / 100f,
                                styleAutoMatched = true,
                                detectedInkDensity = style.inkDensity,
                            )
                        )
                    }
                } while (iterator.next(TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE))

                // Collect words
                iterator.begin()
                do {
                    val wordText = iterator.getUTF8Text(TessBaseAPI.PageIteratorLevel.RIL_WORD)
                        ?.trim().orEmpty()
                    val wordRect = iterator.getBoundingRect(TessBaseAPI.PageIteratorLevel.RIL_WORD)
                    if (wordText.isNotEmpty() && wordRect != null && !wordRect.isEmpty) {
                        val pxRect = RectF(wordRect)
                        val pdfRect = PdfRect(
                            left = wordRect.left * scaleX,
                            top = wordRect.top * scaleY,
                            right = wordRect.right * scaleX,
                            bottom = wordRect.bottom * scaleY,
                        )
                        val pxPerPtY = if (scaleY > 0f) 1f / scaleY else 1f
                        val style = ColorSampler.analyzeTextStyle(
                            bitmap = bitmap,
                            boxInBitmapPx = pxRect,
                            pxPerPtY = pxPerPtY,
                            hintFontSizePt = (pdfRect.height * 0.76f).coerceIn(7f, 60f),
                        )
                        val parentLine = lines.firstOrNull { line ->
                            pdfRect.centerY in line.bounds.top..line.bounds.bottom
                        }?.id ?: currentLineId
                        words.add(
                            TextElement(
                                pageIndex = pageIndex,
                                originalText = wordText,
                                text = wordText,
                                originalBounds = pdfRect,
                                bounds = pdfRect,
                                fontFamilyId = "noto_sans_bengali",
                                originalFontName = "Tesseract ben",
                                fontSizePt = (style.measuredFontSizePt ?: (pdfRect.height * 0.76f)).coerceIn(7f, 60f),
                                isBold = style.isBold,
                                fontWeightValue = style.estimatedFontWeight,
                                textColorArgb = style.inkColorArgb,
                                backgroundColorArgb = style.backgroundColorArgb,
                                source = ElementSource.OCR_DETECTED,
                                lineGroupId = parentLine,
                                ocrConfidence = iterator.confidence(TessBaseAPI.PageIteratorLevel.RIL_WORD) / 100f,
                                styleAutoMatched = true,
                                detectedInkDensity = style.inkDensity,
                            )
                        )
                    }
                } while (iterator.next(TessBaseAPI.PageIteratorLevel.RIL_WORD))
            }
            val enrichedLines = TypographyEngine.applyTabularColumnAlignments(lines, scaleX * bitmap.width)
            val enrichedWords = TypographyEngine.applyTabularColumnAlignments(words, scaleX * bitmap.width)
            OcrResult.Success(language = OcrLanguage.BENGALI, words = enrichedWords, lines = enrichedLines)
        } catch (e: Exception) {
            OcrResult.Failure(e.localizedMessage ?: "Tesseract Bengali OCR failed.")
        } finally {
            runCatching { tess?.recycle() }
        }
    }
}
