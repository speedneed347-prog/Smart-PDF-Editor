package com.example.domain.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.example.core.util.FontRegistry
import com.example.core.util.SafFileHelper
import com.example.domain.model.TextAlignment
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.poi.xwpf.usermodel.ParagraphAlignment
import org.apache.poi.xwpf.usermodel.XWPFDocument
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.File
import java.io.FileInputStream
import java.util.zip.ZipFile

data class StyledParagraph(
    val text: String,
    val fontSizePt: Float = 12f,
    val isBold: Boolean = false,
    val isItalic: Boolean = false,
    val alignment: TextAlignment = TextAlignment.LEFT,
)

/**
 * Reads DOCX files via Apache POI (XWPFDocument) preserving paragraph text,
 * bold/italic styling, sizes, and alignment, and converts them into editable
 * working PDFs in cacheDir. Includes a clean OOXML Zip/XmlPullParser fallback
 * for Android environments where StAX factory resolution is restricted.
 */
class DocxEngine(private val context: Context) {

    suspend fun convertDocxToWorkingPdf(docxFile: File): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val paragraphs = extractParagraphs(docxFile)
                .ifEmpty { listOf(StyledParagraph("(Empty document)")) }
            writeParagraphsToPdf(paragraphs, prefix = "docx")
        }
    }

    suspend fun convertTextToWorkingPdf(txtFile: File): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val raw = txtFile.readText(Charsets.UTF_8)
            val paragraphs = raw.split(Regex("\\r?\\n")).map { line ->
                StyledParagraph(text = line.ifEmpty { " " }, fontSizePt = 11.5f)
            }.ifEmpty { listOf(StyledParagraph("(Empty text file)")) }
            writeParagraphsToPdf(paragraphs, prefix = "txt")
        }
    }

    private fun extractParagraphs(docxFile: File): List<StyledParagraph> {
        return runCatching {
            extractWithApachePoi(docxFile)
        }.getOrElse {
            extractWithXmlPullParser(docxFile)
        }
    }

    private fun extractWithApachePoi(docxFile: File): List<StyledParagraph> {
        val result = mutableListOf<StyledParagraph>()
        FileInputStream(docxFile).use { fis ->
            val document = XWPFDocument(fis)
            try {
                for (p in document.paragraphs) {
                    val text = p.text ?: continue
                    val firstRun = p.runs.firstOrNull { !it.text().isNullOrBlank() }
                    val alignment = when (p.alignment) {
                        ParagraphAlignment.CENTER -> TextAlignment.CENTER
                        ParagraphAlignment.RIGHT, ParagraphAlignment.END -> TextAlignment.RIGHT
                        else -> TextAlignment.LEFT
                    }
                    val size = firstRun?.fontSizeAsDouble?.toFloat()?.takeIf { it in 6f..72f } ?: 12f
                    val isBold = firstRun?.isBold ?: false
                    val isItalic = firstRun?.isItalic ?: false
                    result.add(
                        StyledParagraph(
                            text = text,
                            fontSizePt = size,
                            isBold = isBold,
                            isItalic = isItalic,
                            alignment = alignment,
                        )
                    )
                }
                for (table in document.tables) {
                    for (row in table.rows) {
                        val rowText = row.tableCells.joinToString("  |  ") { cell ->
                            cell.text.replace('\n', ' ').trim()
                        }
                        if (rowText.isNotBlank()) {
                            result.add(StyledParagraph(text = rowText, fontSizePt = 10.5f))
                        }
                    }
                }
            } finally {
                document.close()
            }
        }
        return result
    }

    private fun extractWithXmlPullParser(docxFile: File): List<StyledParagraph> {
        val paragraphs = mutableListOf<StyledParagraph>()
        ZipFile(docxFile).use { zip ->
            val entry = zip.getEntry("word/document.xml") ?: return emptyList()
            zip.getInputStream(entry).use { stream ->
                val parser = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }
                    .newPullParser()
                parser.setInput(stream, "UTF-8")
                val currentText = StringBuilder()
                var bold = false
                var italic = false
                var inText = false
                var event = parser.eventType
                while (event != XmlPullParser.END_DOCUMENT) {
                    when (event) {
                        XmlPullParser.START_TAG -> when (parser.name) {
                            "p" -> {
                                currentText.clear()
                                bold = false
                                italic = false
                            }
                            "b" -> bold = true
                            "i" -> italic = true
                            "t" -> inText = true
                            "tab" -> currentText.append("    ")
                            "br" -> currentText.append("\n")
                        }
                        XmlPullParser.TEXT -> if (inText) currentText.append(parser.text)
                        XmlPullParser.END_TAG -> when (parser.name) {
                            "t" -> inText = false
                            "p" -> {
                                paragraphs.add(
                                    StyledParagraph(
                                        text = currentText.toString(),
                                        fontSizePt = 12f,
                                        isBold = bold,
                                        isItalic = italic,
                                    )
                                )
                            }
                        }
                    }
                    event = parser.next()
                }
            }
        }
        return paragraphs
    }

    private fun writeParagraphsToPdf(
        paragraphs: List<StyledParagraph>,
        prefix: String,
    ): File {
        val outFile = SafFileHelper.createWorkingCopyFile(context, prefix)
        val doc = PDDocument()
        try {
            val pageSize = PDRectangle.A4
            val marginX = 50f
            val marginTop = 52f
            val marginBottom = 52f
            val usableWidth = pageSize.width - marginX * 2f

            var page = PDPage(pageSize)
            doc.addPage(page)
            var cs = PDPageContentStream(doc, page)
            var cursorY = pageSize.height - marginTop

            fun startNewPage() {
                cs.close()
                page = PDPage(pageSize)
                doc.addPage(page)
                cs = PDPageContentStream(doc, page)
                cursorY = pageSize.height - marginTop
            }

            for (para in paragraphs) {
                if (para.text.isBlank()) {
                    cursorY -= para.fontSizePt * 0.85f
                    if (cursorY < marginBottom) startNewPage()
                    continue
                }
                val hasIndic = para.text.any {
                    it.code in 0x0980..0x09FF || it.code in 0x0900..0x097F
                }
                if (hasIndic) {
                    val scale = 2.5f
                    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.parseColor("#171B21")
                        textSize = para.fontSizePt * scale
                        typeface = FontRegistry.getAndroidTypeface(
                            context,
                            FontRegistry.detectScriptFontId(para.text),
                            para.text,
                            para.isBold,
                            para.isItalic,
                        )
                    }
                    val layoutAlign = when (para.alignment) {
                        TextAlignment.LEFT -> Layout.Alignment.ALIGN_NORMAL
                        TextAlignment.CENTER -> Layout.Alignment.ALIGN_CENTER
                        TextAlignment.RIGHT -> Layout.Alignment.ALIGN_OPPOSITE
                    }
                    val layout = StaticLayout.Builder.obtain(
                        para.text,
                        0,
                        para.text.length,
                        paint,
                        (usableWidth * scale).toInt(),
                    ).setAlignment(layoutAlign).build()

                    val bmpH = layout.height.coerceAtLeast(16)
                    val ptH = bmpH / scale
                    if (cursorY - ptH < marginBottom) startNewPage()
                    val bmp = Bitmap.createBitmap((usableWidth * scale).toInt(), bmpH, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(Color.WHITE)
                    layout.draw(Canvas(bmp))
                    val xImg = LosslessFactory.createFromImage(doc, bmp)
                    cs.drawImage(xImg, marginX, cursorY - ptH, usableWidth, ptH)
                    bmp.recycle()
                    cursorY -= (ptH + 6f)
                } else {
                    val (font, isEmbedded) = FontRegistry.loadPdfFont(
                        context = context,
                        document = doc,
                        requestedFontId = "noto_sans",
                        text = para.text,
                        bold = para.isBold,
                        italic = para.isItalic,
                    )
                    val sanitized = if (isEmbedded) para.text else para.text.filter { it.code in 32..126 }
                    val wrappedLines = wrapLine(sanitized, font, para.fontSizePt, usableWidth)
                    val leading = para.fontSizePt * 1.38f

                    for (line in wrappedLines) {
                        if (cursorY - leading < marginBottom) startNewPage()
                        val lineW = runCatching {
                            font.getStringWidth(line) / 1000f * para.fontSizePt
                        }.getOrDefault(0f)
                        val x = when (para.alignment) {
                            TextAlignment.LEFT -> marginX
                            TextAlignment.CENTER -> marginX + (usableWidth - lineW) / 2f
                            TextAlignment.RIGHT -> pageSize.width - marginX - lineW
                        }
                        cs.beginText()
                        cs.setFont(font, para.fontSizePt)
                        cs.setNonStrokingColor(0.09f, 0.11f, 0.13f)
                        cs.newLineAtOffset(x, cursorY - para.fontSizePt)
                        runCatching { cs.showText(line) }
                        cs.endText()
                        cursorY -= leading
                    }
                    cursorY -= 4f
                }
            }

            cs.close()
            doc.save(outFile)
        } finally {
            doc.close()
        }
        return outFile
    }

    private fun wrapLine(
        text: String,
        font: com.tom_roush.pdfbox.pdmodel.font.PDFont,
        fontSize: Float,
        maxWidth: Float,
    ): List<String> {
        val words = text.split(" ")
        val lines = mutableListOf<String>()
        var current = ""
        for (word in words) {
            val candidate = if (current.isEmpty()) word else "$current $word"
            val width = runCatching { font.getStringWidth(candidate) / 1000f * fontSize }
                .getOrDefault(0f)
            if (width <= maxWidth || current.isEmpty()) {
                current = candidate
            } else {
                lines.add(current)
                current = word
            }
        }
        if (current.isNotEmpty()) lines.add(current)
        return lines
    }
}
