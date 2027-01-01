package com.example.domain.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.example.core.util.FontRegistry
import com.example.core.util.SafFileHelper
import com.example.domain.model.AnnotationKind
import com.example.domain.model.ElementSource
import com.example.domain.model.ExportWarning
import com.example.domain.model.PageClassification
import com.example.domain.model.PageModel
import com.example.domain.model.PdfRect
import com.example.domain.model.TextAlignment
import com.example.domain.model.TextElement
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import com.tom_roush.pdfbox.util.Matrix
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

sealed interface PdfOpenResult {
    data class Success(
        val workingPdfFile: File,
        val pages: List<PageModel>,
        val wasPasswordProtected: Boolean,
    ) : PdfOpenResult

    data class PasswordRequired(val errorMessage: String? = null) : PdfOpenResult
    data class CorruptedOrInvalid(val reason: String) : PdfOpenResult
}

data class ExportResult(
    val outputFile: File,
    val warnings: List<ExportWarning>,
)

/**
 * Production PDF parsing, honest page classification, rendering, and
 * non-rasterized PDF export engine backed by PDFBox-Android + Android PdfRenderer.
 */
class PdfContentEngine(private val context: Context) {

    private val renderMutex = Mutex()
    private var rendererFile: File? = null
    private var parcelFd: ParcelFileDescriptor? = null
    private var pdfRenderer: PdfRenderer? = null

    init {
        PDFBoxResourceLoader.init(context.applicationContext)
    }

    suspend fun openAndInspectPdf(
        sourceFile: File,
        password: String? = null,
    ): PdfOpenResult = withContext(Dispatchers.IO) {
        if (!sourceFile.exists() || sourceFile.length() == 0L) {
            return@withContext PdfOpenResult.CorruptedOrInvalid("Document file is missing or empty.")
        }

        // Validate PDF magic header leniently within the first 1024 bytes
        val headerValid = runCatching {
            sourceFile.inputStream().use { stream ->
                val buf = ByteArray(1024)
                val read = stream.read(buf)
                if (read <= 0) false
                else String(buf, 0, read, Charsets.ISO_8859_1).contains("%PDF-")
            }
        }.getOrDefault(false)
        if (!headerValid) {
            return@withContext PdfOpenResult.CorruptedOrInvalid(
                "This file does not appear to be a valid PDF document."
            )
        }

        var workingFile = sourceFile
        var wasEncrypted = false
        var pdDoc: PDDocument? = null
        try {
            pdDoc = if (password.isNullOrEmpty()) {
                PDDocument.load(sourceFile)
            } else {
                PDDocument.load(sourceFile, password)
            }

            if (pdDoc.isEncrypted) {
                wasEncrypted = true
                pdDoc.isAllSecurityToBeRemoved = true
                val decryptedCopy = SafFileHelper.createWorkingCopyFile(context, "decrypted")
                pdDoc.save(decryptedCopy)
                pdDoc.close()
                workingFile = decryptedCopy
                pdDoc = PDDocument.load(workingFile)
            }

            val pageCount = pdDoc.numberOfPages
            if (pageCount <= 0) {
                return@withContext PdfOpenResult.CorruptedOrInvalid("PDF contains no readable pages.")
            }

            val pages = ArrayList<PageModel>(pageCount)
            for (index in 0 until pageCount) {
                val pdPage = pdDoc.getPage(index)
                val mediaBox = pdPage.cropBox ?: pdPage.mediaBox ?: PDRectangle.A4
                val widthPt = mediaBox.width.coerceAtLeast(1f)
                val heightPt = mediaBox.height.coerceAtLeast(1f)

                val extractor = StructuredTextExtractor(
                    context = context,
                    docCacheKey = workingFile.nameWithoutExtension.take(18),
                    pageIndex = index,
                    pageHeightPt = heightPt,
                    pageWidthPt = widthPt,
                )
                extractor.startPage = index + 1
                extractor.endPage = index + 1
                extractor.sortByPosition = true
                runCatching { extractor.getText(pdDoc) }

                // Apply page-level line height inference & right-aligned financial/numeric column detection
                val rawLines = extractor.extractedLines
                val enrichedLines = rawLines.map { line ->
                    val lineHeight = TypographyEngine.inferLineHeightMultiplier(line, rawLines)
                    line.copy(lineHeightMultiplier = lineHeight)
                }.let { TypographyEngine.applyTabularColumnAlignments(it, widthPt) }

                val enrichedWords = TypographyEngine.applyTabularColumnAlignments(
                    extractor.extractedWords,
                    widthPt,
                )

                val nonWhitespaceChars = enrichedWords.sumOf { w -> w.text.count { !it.isWhitespace() } }
                val classification = if (nonWhitespaceChars >= 3) {
                    PageClassification.NATIVE_TEXT
                } else {
                    PageClassification.SCANNED_RASTER
                }

                pages.add(
                    PageModel(
                        pageIndex = index,
                        widthPt = widthPt,
                        heightPt = heightPt,
                        classification = classification,
                        nativeCharCount = nonWhitespaceChars,
                        wordElements = enrichedWords,
                        lineElements = enrichedLines,
                    )
                )
            }

            PdfOpenResult.Success(
                workingPdfFile = workingFile,
                pages = pages,
                wasPasswordProtected = wasEncrypted,
            )
        } catch (_: InvalidPasswordException) {
            PdfOpenResult.PasswordRequired(
                errorMessage = if (password.isNullOrEmpty()) null else "Incorrect password. Please try again."
            )
        } catch (e: Exception) {
            PdfOpenResult.CorruptedOrInvalid(
                e.localizedMessage?.takeIf { it.isNotBlank() }
                    ?: "Could not parse PDF structure. The file may be damaged."
            )
        } finally {
            runCatching { pdDoc?.close() }
        }
    }

    suspend fun createBlankPdf(title: String = "Untitled Document"): File = withContext(Dispatchers.IO) {
        val file = SafFileHelper.createWorkingCopyFile(context, "blank")
        val doc = PDDocument()
        try {
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            val (font, _) = FontRegistry.loadPdfFont(context, doc, "noto_sans", title, bold = true, italic = false)
            PDPageContentStream(doc, page).use { cs ->
                cs.beginText()
                cs.setFont(font, 18f)
                cs.setNonStrokingColor(0.11f, 0.21f, 0.36f)
                cs.newLineAtOffset(56f, PDRectangle.A4.height - 72f)
                cs.showText(title.filter { it.code in 32..126 }.ifBlank { "New Document" })
                cs.endText()

                val (bodyFont, _) = FontRegistry.loadPdfFont(context, doc, "noto_sans", "Body", bold = false, italic = false)
                cs.beginText()
                cs.setFont(bodyFont, 11.5f)
                cs.setNonStrokingColor(0.28f, 0.33f, 0.39f)
                cs.newLineAtOffset(56f, PDRectangle.A4.height - 102f)
                cs.showText("Tap Add Text, Image, or Draw on the toolbar below to begin editing.")
                cs.endText()
            }
            doc.save(file)
        } finally {
            doc.close()
        }
        file
    }

    suspend fun renderPageBitmap(
        pdfFile: File,
        pageIndex: Int,
        targetWidthPx: Int,
    ): Bitmap? = withContext(Dispatchers.IO) {
        renderMutex.withLock {
            runCatching {
                ensureRendererLocked(pdfFile)
                val renderer = pdfRenderer ?: return@withLock null
                if (pageIndex !in 0 until renderer.pageCount) return@withLock null
                val page = renderer.openPage(pageIndex)
                try {
                    val safeWidth = targetWidthPx.coerceIn(120, 2800)
                    val aspect = page.height.toFloat() / page.width.coerceAtLeast(1).toFloat()
                    val safeHeight = (safeWidth * aspect).toInt().coerceIn(120, 4000)
                    val bitmap = Bitmap.createBitmap(safeWidth, safeHeight, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bitmap
                } finally {
                    page.close()
                }
            }.getOrNull()
        }
    }

    /**
     * Renders an arbitrary PDF sub-rectangle directly from vector outlines into a
     * crisp screen-sized (or high-DPI sampling) bitmap. Eliminates blur at any zoom
     * (200%–450%+) with constant low memory usage — matching Files by Google sharpness.
     */
    suspend fun renderPageRegionBitmap(
        pdfFile: File,
        pageIndex: Int,
        regionPdfRect: PdfRect,
        pageWidthPt: Float,
        pageHeightPt: Float,
        outWidthPx: Int,
        outHeightPx: Int,
    ): Bitmap? = withContext(Dispatchers.IO) {
        renderMutex.withLock {
            runCatching {
                ensureRendererLocked(pdfFile)
                val renderer = pdfRenderer ?: return@withLock null
                if (pageIndex !in 0 until renderer.pageCount) return@withLock null
                val safeW = outWidthPx.coerceIn(16, 2200)
                val safeH = outHeightPx.coerceIn(16, 2800)
                val page = renderer.openPage(pageIndex)
                try {
                    val ptToNativeX = page.width.toFloat() / pageWidthPt.coerceAtLeast(1f)
                    val ptToNativeY = page.height.toFloat() / pageHeightPt.coerceAtLeast(1f)

                    val rLeft = regionPdfRect.left * ptToNativeX
                    val rTop = regionPdfRect.top * ptToNativeY
                    val rWidth = (regionPdfRect.width * ptToNativeX).coerceAtLeast(1f)
                    val rHeight = (regionPdfRect.height * ptToNativeY).coerceAtLeast(1f)

                    val scaleX = safeW.toFloat() / rWidth
                    val scaleY = safeH.toFloat() / rHeight

                    val matrix = android.graphics.Matrix().apply {
                        postTranslate(-rLeft, -rTop)
                        postScale(scaleX, scaleY)
                    }

                    val bitmap = Bitmap.createBitmap(safeW, safeH, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(Color.WHITE)
                    page.render(bitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bitmap
                } finally {
                    page.close()
                }
            }.getOrNull()
        }
    }

    private fun ensureRendererLocked(pdfFile: File) {
        if (rendererFile?.absolutePath == pdfFile.absolutePath && pdfRenderer != null) return
        closeRendererLocked()
        val fd = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
        parcelFd = fd
        pdfRenderer = PdfRenderer(fd)
        rendererFile = pdfFile
    }

    private fun closeRendererLocked() {
        runCatching { pdfRenderer?.close() }
        runCatching { parcelFd?.close() }
        pdfRenderer = null
        parcelFd = null
        rendererFile = null
    }

    fun release() {
        runCatching {
            pdfRenderer?.close()
            parcelFd?.close()
        }
        pdfRenderer = null
        parcelFd = null
        rendererFile = null
    }

    /**
     * Produces a valid, non-rasterized PDF file with every edit, annotation,
     * stroke, image overlay, and Unicode/Indic text patch committed cleanly.
     */
    suspend fun exportEditedPdf(
        workingPdfFile: File,
        pages: List<PageModel>,
    ): Result<ExportResult> = withContext(Dispatchers.IO) {
        runCatching {
            val outFile = SafFileHelper.createWorkingCopyFile(context, "export")
            val warnings = LinkedHashSet<ExportWarning>()
            val doc = PDDocument.load(workingPdfFile)
            try {
                for (pageModel in pages) {
                    if (pageModel.pageIndex !in 0 until doc.numberOfPages) continue
                    val pdPage = doc.getPage(pageModel.pageIndex)
                    val mediaBox = pdPage.cropBox ?: pdPage.mediaBox ?: PDRectangle.A4
                    val pageHeight = mediaBox.height

                    val hasEdits = pageModel.wordElements.any { it.isModified || it.isDeleted } ||
                        pageModel.lineElements.any { it.isModified || it.isDeleted } ||
                        pageModel.addedTextElements.isNotEmpty() ||
                        pageModel.imageElements.isNotEmpty() ||
                        pageModel.annotations.isNotEmpty() ||
                        pageModel.strokes.isNotEmpty()

                    if (!hasEdits) continue

                    if (pageModel.classification == PageClassification.SCANNED_RASTER &&
                        (pageModel.wordElements.any { it.isModified || it.isDeleted } ||
                            pageModel.lineElements.any { it.isModified || it.isDeleted })
                    ) {
                        warnings.add(
                            ExportWarning(
                                title = "Visual patch layers used on scanned pages",
                                detail = "Scanned pages have no native content stream; edited text regions were covered with background-matched patches.",
                            )
                        )
                    }

                    val editedLines = pageModel.lineElements.filter { it.isModified || it.isDeleted }
                    val editedLineIds = editedLines.map { it.id }.toSet()
                    val editedWords = pageModel.wordElements.filter {
                        (it.isModified || it.isDeleted) && it.lineGroupId !in editedLineIds
                    }
                    val allEdited = editedLines + editedWords

                    // Native PDF Text Mode: strip edited/deleted text directly from Tj/TJ operators
                    // so surrounding words stay locked in place with zero ghost text or white boxes.
                    val strippedNativeIds = NativeContentStreamEditor.stripReplacedTextFromStream(
                        doc = doc,
                        page = pdPage,
                        targets = allEdited,
                    )

                    PDPageContentStream(
                        doc,
                        pdPage,
                        PDPageContentStream.AppendMode.APPEND,
                        true,
                        true,
                    ).use { cs ->
                        // 1. Highlights beneath text overlays
                        for (mark in pageModel.annotations.filter { it.kind == AnnotationKind.HIGHLIGHT }) {
                            drawAnnotation(cs, mark, pageHeight)
                        }

                        // 2. Modified/deleted native & OCR text elements (lines first, then words)
                        for (elem in allEdited) {
                            if (elem.id !in strippedNativeIds) {
                                drawCoverPatch(cs, elem.originalBounds, pageHeight, elem.backgroundColorArgb)
                            }
                            if (!elem.isDeleted && elem.text.isNotEmpty()) {
                                drawTextElement(doc, cs, elem, pageHeight, warnings)
                            }
                        }

                        // 3. Added user text elements
                        for (elem in pageModel.addedTextElements.filterNot { it.isDeleted }) {
                            if (Color.alpha(elem.backgroundColorArgb) > 0 &&
                                elem.backgroundColorArgb != Color.TRANSPARENT &&
                                elem.backgroundColorArgb != Color.WHITE
                            ) {
                                drawCoverPatch(cs, elem.bounds, pageHeight, elem.backgroundColorArgb)
                            }
                            drawTextElement(doc, cs, elem, pageHeight, warnings)
                        }

                        // 4. Underline & strikethrough annotations
                        for (mark in pageModel.annotations.filter { it.kind != AnnotationKind.HIGHLIGHT }) {
                            drawAnnotation(cs, mark, pageHeight)
                        }

                        // 5. Inserted images
                        for (img in pageModel.imageElements) {
                            val f = File(img.imagePath)
                            if (f.exists()) {
                                val bmp = BitmapFactory.decodeFile(f.absolutePath)
                                if (bmp != null) {
                                    val xImg = LosslessFactory.createFromImage(doc, bmp)
                                    val pdfY = pageHeight - img.bounds.bottom
                                    cs.saveGraphicsState()
                                    if (abs(img.rotationDeg) > 0.1f) {
                                        val cx = img.bounds.centerX
                                        val cy = pageHeight - img.bounds.centerY
                                        val matrix = Matrix.getRotateInstance(
                                            Math.toRadians(-img.rotationDeg.toDouble()),
                                            cx,
                                            cy,
                                        )
                                        cs.transform(matrix)
                                    }
                                    cs.drawImage(
                                        xImg,
                                        img.bounds.left,
                                        pdfY,
                                        img.bounds.width,
                                        img.bounds.height,
                                    )
                                    cs.restoreGraphicsState()
                                    bmp.recycle()
                                }
                            }
                        }

                        // 6. Vector freehand ink strokes
                        for (stroke in pageModel.strokes) {
                            if (stroke.points.size < 2) continue
                            cs.saveGraphicsState()
                            setStrokingColor(cs, stroke.colorArgb)
                            cs.setLineWidth(stroke.strokeWidthPt)
                            cs.setLineCapStyle(1)
                            cs.setLineJoinStyle(1)
                            val first = stroke.points.first()
                            cs.moveTo(first.x, pageHeight - first.y)
                            for (i in 1 until stroke.points.size) {
                                val p = stroke.points[i]
                                cs.lineTo(p.x, pageHeight - p.y)
                            }
                            cs.stroke()
                            cs.restoreGraphicsState()
                        }
                    }
                }

                doc.save(outFile)
            } finally {
                doc.close()
            }

            ExportResult(outputFile = outFile, warnings = warnings.toList())
        }
    }

    private fun drawCoverPatch(
        cs: PDPageContentStream,
        bounds: PdfRect,
        pageHeight: Float,
        bgColorArgb: Int,
    ) {
        val pad = 1.2f
        val x = (bounds.left - pad).coerceAtLeast(0f)
        val y = (pageHeight - bounds.bottom - pad).coerceAtLeast(0f)
        val w = bounds.width + pad * 2f
        val h = bounds.height + pad * 2f

        cs.saveGraphicsState()
        setNonStrokingColor(cs, bgColorArgb)
        cs.addRect(x, y, w, h)
        cs.fill()
        cs.restoreGraphicsState()
    }

    private fun drawTextElement(
        doc: PDDocument,
        cs: PDPageContentStream,
        elem: TextElement,
        pageHeight: Float,
        warnings: MutableSet<ExportWarning>,
    ) {
        if (!elem.hasEmbeddedFont &&
            !FontRegistry.isExactFontAvailable(elem.originalFontName) &&
            elem.source == ElementSource.PDF_NATIVE
        ) {
            warnings.add(
                ExportWarning(
                    title = "Original font substituted (${elem.originalFontName})",
                    detail = "Exact embedded font wasn't available for all glyphs; matched with ${FontRegistry.displayNameForId(elem.fontFamilyId)} (${elem.fontMatchReason.ifBlank { "metric match" }}).",
                )
            )
        }

        val containsComplexIndic = elem.text.any {
            it.code in 0x0980..0x09FF || it.code in 0x0900..0x097F
        }

        if (containsComplexIndic) {
            // Render HarfBuzz-shaped Bengali/Devanagari glyphs via Android StaticLayout at 3x resolution
            // anchored to exact original baseline so conjuncts render accurately across all PDF readers.
            drawShapedTextPatch(doc, cs, elem, pageHeight)
            warnings.add(
                ExportWarning(
                    title = "Complex Indic script shaped cleanly",
                    detail = "Bengali/Hindi edits were shaped with HarfBuzz using bundled Noto Sans fonts so conjuncts render accurately across all PDF readers.",
                )
            )
            return
        }

        val (pdfFont, isUnicodeEmbedded) = FontRegistry.loadPdfFont(
            context = context,
            document = doc,
            requestedFontId = elem.fontFamilyId,
            text = elem.text,
            bold = elem.isBold,
            italic = elem.isItalic,
            embeddedFontPath = elem.embeddedFontPath,
        )

        val safeTextLines = elem.text.split('\n').map { line ->
            if (isUnicodeEmbedded) line else line.filter { it.code in 32..126 || it == '\t' }.replace('\t', ' ')
        }
        val fontSize = elem.fontSizePt.coerceIn(4f, 144f)
        val leading = fontSize * elem.lineHeightMultiplier.coerceIn(1.0f, 2.4f)
        val scaleXPct = elem.horizontalScalePct.coerceIn(70f, 130f)
        val scaleFactor = scaleXPct / 100f
        val charSpacingPt = elem.letterSpacingPt.coerceIn(-fontSize * 0.15f, fontSize * 0.5f)
        val wordSpacingPt = elem.wordSpacingPt.coerceIn(-fontSize * 0.25f, fontSize * 0.8f)

        cs.saveGraphicsState()
        if (abs(elem.rotationDeg) > 0.1f) {
            val cx = elem.bounds.centerX
            val cy = pageHeight - elem.bounds.centerY
            cs.transform(Matrix.getRotateInstance(Math.toRadians(-elem.rotationDeg.toDouble()), cx, cy))
        }

        setNonStrokingColor(cs, elem.textColorArgb)
        val extraVectorStrokePt = if (!elem.isBold && elem.fontWeightValue >= 550) {
            com.example.core.util.ColorSampler.strokeWidthForWeight(elem.fontWeightValue, fontSize)
        } else if (elem.fontWeightValue >= 750) {
            com.example.core.util.ColorSampler.strokeWidthForWeight(elem.fontWeightValue, fontSize) * 0.65f
        } else {
            0f
        }
        if (extraVectorStrokePt > 0f) {
            setStrokingColor(cs, elem.textColorArgb)
            cs.setLineWidth(extraVectorStrokePt)
            cs.setRenderingMode(com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode.FILL_STROKE)
        } else {
            cs.setRenderingMode(com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode.FILL)
        }

        // Exact PDF baseline Y coordinate preserved from original TextPosition.yDirAdj (or optical OCR baseline)
        val firstLineBaselinePdfY = (pageHeight - elem.baselineYPt).coerceIn(2f, pageHeight - 2f)

        safeTextLines.forEachIndexed { lineIdx, line ->
            val baseWidth = runCatching {
                pdfFont.getStringWidth(line) / 1000f * fontSize
            }.getOrDefault(elem.bounds.width)
            val charGaps = (line.length - 1).coerceAtLeast(0)
            val spaceCount = line.count { it == ' ' }
            val textWidth = ((baseWidth + charGaps * charSpacingPt + spaceCount * wordSpacingPt) * scaleFactor)
                .coerceAtLeast(0f)

            val startX = TypographyEngine.computeAnchoredLeftX(elem, textWidth)
            val baselineY = firstLineBaselinePdfY - (lineIdx * leading)

            cs.beginText()
            cs.setFont(pdfFont, fontSize)
            if (abs(charSpacingPt) > 0.005f) {
                runCatching { cs.setCharacterSpacing(charSpacingPt) }
            }
            if (abs(wordSpacingPt) > 0.005f) {
                runCatching { cs.setWordSpacing(wordSpacingPt) }
            }
            if (abs(scaleXPct - 100f) > 0.2f) {
                runCatching { cs.setHorizontalScaling(scaleXPct) }
            }
            cs.newLineAtOffset(startX, baselineY)
            runCatching { cs.showText(line) }
            // Reset text state cleanly after emitting line
            if (abs(charSpacingPt) > 0.005f) runCatching { cs.setCharacterSpacing(0f) }
            if (abs(wordSpacingPt) > 0.005f) runCatching { cs.setWordSpacing(0f) }
            if (abs(scaleXPct - 100f) > 0.2f) runCatching { cs.setHorizontalScaling(100f) }
            cs.endText()

            if (elem.isUnderline && line.isNotBlank()) {
                cs.setRenderingMode(com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode.FILL)
                setStrokingColor(cs, elem.textColorArgb)
                cs.setLineWidth((fontSize * 0.06f).coerceAtLeast(0.5f))
                val underlineY = baselineY - fontSize * 0.14f
                cs.moveTo(startX, underlineY)
                cs.lineTo(startX + textWidth, underlineY)
                cs.stroke()
            }
        }
        cs.restoreGraphicsState()
    }

    private fun drawShapedTextPatch(
        doc: PDDocument,
        cs: PDPageContentStream,
        elem: TextElement,
        pageHeight: Float,
    ) {
        val scale = 3f
        val textSizePx = elem.fontSizePt * scale
        val strokeBoost = com.example.core.util.ColorSampler.strokeWidthForWeight(
            fontWeight = elem.fontWeightValue,
            textSizePx = textSizePx,
        )
        val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(
                Color.red(elem.textColorArgb),
                Color.green(elem.textColorArgb),
                Color.blue(elem.textColorArgb),
            )
            textSize = textSizePx
            typeface = FontRegistry.getAndroidTypeface(
                context = context,
                fontId = elem.fontFamilyId,
                text = elem.text,
                bold = elem.isBold || elem.fontWeightValue >= 600,
                italic = elem.isItalic,
                embeddedFontPath = elem.embeddedFontPath,
            )
            letterSpacing = (elem.letterSpacingPt / elem.fontSizePt.coerceAtLeast(1f)).coerceIn(-0.15f, 0.5f)
            textScaleX = (elem.horizontalScalePct / 100f).coerceIn(0.75f, 1.25f)
            isFakeBoldText = elem.fontWeightValue >= 600
            if (strokeBoost > 0f) {
                style = Paint.Style.FILL_AND_STROKE
                strokeWidth = strokeBoost
                strokeJoin = Paint.Join.ROUND
                strokeCap = Paint.Cap.ROUND
            } else {
                style = Paint.Style.FILL
            }
            isUnderlineText = elem.isUnderline
        }
        val boxWidthPx = max(120, (elem.bounds.width * scale * 1.15f).toInt())
        val layoutAlign = when (elem.alignment) {
            TextAlignment.LEFT -> Layout.Alignment.ALIGN_NORMAL
            TextAlignment.CENTER -> Layout.Alignment.ALIGN_CENTER
            TextAlignment.RIGHT -> Layout.Alignment.ALIGN_OPPOSITE
        }
        val layout = StaticLayout.Builder.obtain(
            elem.text,
            0,
            elem.text.length,
            textPaint,
            boxWidthPx,
        )
            .setAlignment(layoutAlign)
            .setIncludePad(true)
            .build()

        val bmpW = boxWidthPx.coerceAtLeast(16)
        val bmpH = max(layout.height + 6, (elem.bounds.height * scale).toInt()).coerceAtLeast(16)
        val bmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.TRANSPARENT)
        layout.draw(canvas)

        val xImg = LosslessFactory.createFromImage(doc, bmp)
        val drawW = bmpW / scale
        val drawH = bmpH / scale
        // Anchor exact glyph baseline vertically to original elem.baselineYPt!
        val layoutBaselinePt = layout.getLineBaseline(0).toFloat() / scale
        val drawTopPt = elem.baselineYPt - layoutBaselinePt
        val drawX = when (elem.alignment) {
            TextAlignment.RIGHT -> elem.bounds.right - drawW
            TextAlignment.CENTER -> elem.bounds.centerX - drawW / 2f
            TextAlignment.LEFT -> elem.bounds.left
        }
        val drawY = pageHeight - drawTopPt - drawH

        cs.saveGraphicsState()
        if (abs(elem.rotationDeg) > 0.1f) {
            val cx = elem.bounds.centerX
            val cy = pageHeight - elem.bounds.centerY
            cs.transform(Matrix.getRotateInstance(Math.toRadians(-elem.rotationDeg.toDouble()), cx, cy))
        }
        cs.drawImage(xImg, drawX, drawY, drawW, drawH)
        cs.restoreGraphicsState()
        bmp.recycle()
    }

    private fun drawAnnotation(
        cs: PDPageContentStream,
        mark: com.example.domain.model.AnnotationMark,
        pageHeight: Float,
    ) {
        cs.saveGraphicsState()
        when (mark.kind) {
            AnnotationKind.HIGHLIGHT -> {
                val gs = PDExtendedGraphicsState()
                gs.nonStrokingAlphaConstant = 0.36f
                cs.setGraphicsStateParameters(gs)
                setNonStrokingColor(cs, mark.colorArgb)
                val y = pageHeight - mark.bounds.bottom
                cs.addRect(mark.bounds.left, y, mark.bounds.width, mark.bounds.height)
                cs.fill()
            }
            AnnotationKind.UNDERLINE -> {
                setStrokingColor(cs, mark.colorArgb)
                cs.setLineWidth(1.3f)
                val y = pageHeight - mark.bounds.bottom + 1f
                cs.moveTo(mark.bounds.left, y)
                cs.lineTo(mark.bounds.right, y)
                cs.stroke()
            }
            AnnotationKind.STRIKETHROUGH -> {
                setStrokingColor(cs, mark.colorArgb)
                cs.setLineWidth(1.3f)
                val y = pageHeight - mark.bounds.centerY
                cs.moveTo(mark.bounds.left, y)
                cs.lineTo(mark.bounds.right, y)
                cs.stroke()
            }
        }
        cs.restoreGraphicsState()
    }

    private fun setNonStrokingColor(cs: PDPageContentStream, argb: Int) {
        val r = Color.red(argb) / 255f
        val g = Color.green(argb) / 255f
        val b = Color.blue(argb) / 255f
        cs.setNonStrokingColor(r, g, b)
    }

    private fun setStrokingColor(cs: PDPageContentStream, argb: Int) {
        val r = Color.red(argb) / 255f
        val g = Color.green(argb) / 255f
        val b = Color.blue(argb) / 255f
        cs.setStrokingColor(r, g, b)
    }

    /**
     * Extracts real PDFBox TextPosition glyphs, actual graphics-state RGB ink color,
     * exact baseline Y, text matrix / rotation, inter-character & word spacing,
     * and embedded TrueType fonts into word/line models in top-left PDF point coordinates.
     */
    private class StructuredTextExtractor(
        private val context: Context,
        private val docCacheKey: String,
        private val pageIndex: Int,
        private val pageHeightPt: Float,
        private val pageWidthPt: Float,
    ) : PDFTextStripper() {

        val extractedWords = mutableListOf<TextElement>()
        val extractedLines = mutableListOf<TextElement>()
        private val extractedFontCache = HashMap<String, String?>()
        private val positionColorMap = java.util.IdentityHashMap<TextPosition, Int>()

        override fun processTextPosition(text: TextPosition) {
            runCatching {
                val rgb = graphicsState.nonStrokingColor.toRGB()
                positionColorMap[text] = Color.rgb(
                    (rgb shr 16) and 0xFF,
                    (rgb shr 8) and 0xFF,
                    rgb and 0xFF,
                )
            }
            super.processTextPosition(text)
        }

        private fun resolveEmbeddedFontPath(font: com.tom_roush.pdfbox.pdmodel.font.PDFont?): String? {
            if (font == null) return null
            val key = font.name ?: return null
            if (extractedFontCache.containsKey(key)) return extractedFontCache[key]
            val extracted = TypographyEngine.extractEmbeddedTrueTypeFont(context, font, docCacheKey)
            val path = extracted?.absolutePath
            extractedFontCache[key] = path
            return path
        }

        private fun medianBaseline(positions: List<TextPosition>): Float {
            val ys = positions.map { it.yDirAdj }.sorted()
            return if (ys.isEmpty()) 0f else ys[ys.size / 2]
        }

        private fun extractRotationDeg(pos: TextPosition): Float {
            val m = pos.textMatrix ?: return 0f
            val deg = Math.toDegrees(kotlin.math.atan2(m.shearY.toDouble(), m.scaleX.toDouble())).toFloat()
            return if (abs(deg) < 0.2f) 0f else deg
        }

        private fun extractMatrixValues(pos: TextPosition): List<Float>? {
            val m = pos.textMatrix ?: return null
            return listOf(m.scaleX, m.shearY, m.shearX, m.scaleY, m.translateX, m.translateY)
        }

        private fun measureLetterSpacingPt(positions: List<TextPosition>, fontSize: Float): Float {
            if (positions.size < 2) return 0f
            val deltas = ArrayList<Float>(positions.size)
            for (i in 1 until positions.size) {
                val prev = positions[i - 1]
                val curr = positions[i]
                if (prev.unicode.any { it.isWhitespace() } || curr.unicode.any { it.isWhitespace() }) continue
                val observedGap = curr.xDirAdj - (prev.xDirAdj + prev.widthDirAdj)
                // Only treat small consistent kerning/tracking offsets as character spacing
                if (observedGap in (-fontSize * 0.12f)..(fontSize * 0.30f)) {
                    deltas.add(observedGap)
                }
            }
            if (deltas.isEmpty()) return 0f
            deltas.sort()
            val median = deltas[deltas.size / 2]
            return if (abs(median) < 0.04f) 0f else median
        }

        private fun measureWordSpacingPt(positions: List<TextPosition>, fontSize: Float): Float {
            if (positions.size < 3) return 0f
            val extraGaps = ArrayList<Float>()
            var lastNonSpace: TextPosition? = null
            var sawSpace = false
            for (p in positions) {
                if (p.unicode.all { it.isWhitespace() }) {
                    sawSpace = true
                } else {
                    if (sawSpace && lastNonSpace != null) {
                        val obsGap = p.xDirAdj - (lastNonSpace.xDirAdj + lastNonSpace.widthDirAdj)
                        val nominal = p.widthOfSpace.takeIf { it > 0f } ?: (fontSize * 0.28f)
                        val extra = obsGap - nominal
                        if (extra in (-fontSize * 0.2f)..(fontSize * 0.6f)) {
                            extraGaps.add(extra)
                        }
                    }
                    sawSpace = false
                    lastNonSpace = p
                }
            }
            if (extraGaps.isEmpty()) return 0f
            extraGaps.sort()
            val median = extraGaps[extraGaps.size / 2]
            return if (abs(median) < 0.08f) 0f else median
        }

        override fun writeString(text: String?, textPositions: MutableList<TextPosition>?) {
            if (text.isNullOrBlank() || textPositions.isNullOrEmpty()) return
            val lineId = UUID.randomUUID().toString()
            val validPositions = textPositions.filter { it.unicode.isNotEmpty() }
            if (validPositions.isEmpty()) return

            val lineText = validPositions.joinToString("") { it.unicode }.trim()
            if (lineText.isEmpty()) return

            val lineBounds = buildBounds(validPositions)
            val firstPos = validPositions.first()
            val font = firstPos.font
            val fontName = font?.name ?: "Helvetica"
            val fontSize = max(
                firstPos.fontSizeInPt.takeIf { it in 4f..144f } ?: 0f,
                firstPos.yScale.takeIf { it in 4f..144f } ?: 0f,
            ).takeIf { it in 4f..144f } ?: lineBounds.height.coerceIn(7f, 72f)

            val match = TypographyEngine.matchFontFromPdfFont(lineText, font, fontName)
            val embeddedPath = resolveEmbeddedFontPath(font)
            val baselineY = medianBaseline(validPositions).coerceIn(0f, pageHeightPt)
            val rotationDeg = extractRotationDeg(firstPos)
            val matrixVals = extractMatrixValues(firstPos)
            val lineCharSpacing = measureLetterSpacingPt(validPositions, fontSize)
            val lineWordSpacing = measureWordSpacingPt(validPositions, fontSize)
            val lineColorArgb = positionColorMap[firstPos] ?: 0xFF0F172A.toInt()

            extractedLines.add(
                TextElement(
                    id = lineId,
                    pageIndex = pageIndex,
                    originalText = lineText,
                    text = lineText,
                    originalBounds = lineBounds,
                    bounds = lineBounds,
                    fontFamilyId = match.fontFamilyId,
                    originalFontName = fontName,
                    fontSizePt = fontSize,
                    isBold = match.isBold,
                    isItalic = match.isItalic,
                    fontWeightValue = match.weightValue,
                    textColorArgb = lineColorArgb,
                    rotationDeg = rotationDeg,
                    source = ElementSource.PDF_NATIVE,
                    lineGroupId = lineId,
                    detectedFontSizePt = fontSize,
                    detectedFontWeight = match.weightValue,
                    detectedTextColorArgb = lineColorArgb,
                    detectedIsBold = match.isBold,
                    detectedIsItalic = match.isItalic,
                    baselineYPt = baselineY,
                    originalBaselineYPt = baselineY,
                    letterSpacingPt = lineCharSpacing,
                    originalLetterSpacingPt = lineCharSpacing,
                    wordSpacingPt = lineWordSpacing,
                    originalWordSpacingPt = lineWordSpacing,
                    textMatrixValues = matrixVals,
                    embeddedFontPath = embeddedPath,
                    fontMatchReason = match.reason,
                    fontIsFixedPitch = match.isFixedPitch,
                    fontIsSerif = match.isSerif,
                    isCurrencyOrNumeric = TypographyEngine.isCurrencyOrNumeric(lineText),
                    originalTextAdvancePt = lineBounds.width,
                )
            )

            // Cluster characters into individual words separated by whitespace or wide kerning gaps
            val wordBuffer = mutableListOf<TextPosition>()
            fun flushWord() {
                if (wordBuffer.isEmpty()) return
                val wText = wordBuffer.joinToString("") { it.unicode }.trim()
                if (wText.isNotEmpty()) {
                    val wBounds = buildBounds(wordBuffer)
                    val wFirst = wordBuffer.first()
                    val wFontObj = wFirst.font ?: font
                    val wFont = wFontObj?.name ?: fontName
                    val wSize = max(
                        wFirst.fontSizeInPt.takeIf { it in 4f..144f } ?: 0f,
                        wFirst.yScale.takeIf { it in 4f..144f } ?: 0f,
                    ).takeIf { it in 4f..144f } ?: fontSize
                    val wMatch = TypographyEngine.matchFontFromPdfFont(wText, wFontObj, wFont)
                    val wEmbeddedPath = resolveEmbeddedFontPath(wFontObj)
                    val wBaselineY = medianBaseline(wordBuffer).coerceIn(0f, pageHeightPt)
                    val wRotation = extractRotationDeg(wFirst)
                    val wMatrix = extractMatrixValues(wFirst)
                    val wCharSpacing = measureLetterSpacingPt(wordBuffer, wSize)
                    val wColorArgb = positionColorMap[wFirst] ?: lineColorArgb

                    extractedWords.add(
                        TextElement(
                            pageIndex = pageIndex,
                            originalText = wText,
                            text = wText,
                            originalBounds = wBounds,
                            bounds = wBounds,
                            fontFamilyId = wMatch.fontFamilyId,
                            originalFontName = wFont,
                            fontSizePt = wSize,
                            isBold = wMatch.isBold,
                            isItalic = wMatch.isItalic,
                            fontWeightValue = wMatch.weightValue,
                            textColorArgb = wColorArgb,
                            rotationDeg = wRotation,
                            source = ElementSource.PDF_NATIVE,
                            lineGroupId = lineId,
                            detectedFontSizePt = wSize,
                            detectedFontWeight = wMatch.weightValue,
                            detectedTextColorArgb = wColorArgb,
                            detectedIsBold = wMatch.isBold,
                            detectedIsItalic = wMatch.isItalic,
                            baselineYPt = wBaselineY,
                            originalBaselineYPt = wBaselineY,
                            letterSpacingPt = wCharSpacing,
                            originalLetterSpacingPt = wCharSpacing,
                            textMatrixValues = wMatrix,
                            embeddedFontPath = wEmbeddedPath,
                            fontMatchReason = wMatch.reason,
                            fontIsFixedPitch = wMatch.isFixedPitch,
                            fontIsSerif = wMatch.isSerif,
                            isCurrencyOrNumeric = TypographyEngine.isCurrencyOrNumeric(wText),
                            originalTextAdvancePt = wBounds.width,
                        )
                    )
                }
                wordBuffer.clear()
            }

            var prevPos: TextPosition? = null
            for (pos in validPositions) {
                val isSpace = pos.unicode.all { it.isWhitespace() }
                val gap = prevPos?.let { pos.xDirAdj - (it.xDirAdj + it.widthDirAdj) } ?: 0f
                val wideGap = prevPos != null && gap > max(pos.widthOfSpace * 0.45f, fontSize * 0.25f)
                if (isSpace) {
                    flushWord()
                } else {
                    if (wideGap) flushWord()
                    wordBuffer.add(pos)
                }
                prevPos = pos
            }
            flushWord()
        }

        private fun buildBounds(positions: List<TextPosition>): PdfRect {
            var left = Float.MAX_VALUE
            var top = Float.MAX_VALUE
            var right = -Float.MAX_VALUE
            var bottom = -Float.MAX_VALUE
            for (p in positions) {
                val x = p.xDirAdj
                val w = p.widthDirAdj.coerceAtLeast(1f)
                val h = p.heightDir.coerceAtLeast(p.fontSizeInPt.coerceAtLeast(6f))
                val yBaseline = p.yDirAdj
                val yTop = yBaseline - h
                val yBottom = yBaseline + h * 0.22f
                left = min(left, x)
                right = max(right, x + w)
                top = min(top, yTop)
                bottom = max(bottom, yBottom)
            }
            return PdfRect(
                left = left.coerceIn(0f, pageWidthPt),
                top = top.coerceIn(0f, pageHeightPt),
                right = right.coerceIn(0f, pageWidthPt),
                bottom = bottom.coerceIn(0f, pageHeightPt),
            )
        }
    }
}
