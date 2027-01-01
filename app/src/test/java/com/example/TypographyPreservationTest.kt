package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.core.util.FontRegistry
import com.example.domain.engine.PdfContentEngine
import com.example.domain.engine.PdfOpenResult
import com.example.domain.engine.TypographyEngine
import com.example.domain.engine.WidthFitStatus
import com.example.domain.model.PdfRect
import com.example.domain.model.TextAlignment
import com.example.domain.model.TextElement
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TypographyPreservationTest {

    @Test
    fun `currency and numerical detection identifies INR rupees decimals and commas`() {
        assertTrue(TypographyEngine.isCurrencyOrNumeric("₹ 2,491.00"))
        assertTrue(TypographyEngine.isCurrencyOrNumeric("₹ 11.80"))
        assertTrue(TypographyEngine.isCurrencyOrNumeric("₹2491"))
        assertTrue(TypographyEngine.isCurrencyOrNumeric("2,491.00"))
        assertTrue(TypographyEngine.isCurrencyOrNumeric("Rs. 1,250.50"))
        assertFalse(TypographyEngine.isCurrencyOrNumeric("average"))
        assertFalse(TypographyEngine.isCurrencyOrNumeric("Passenger Details"))
        assertTrue(FontRegistry.requiresUnicodeEmbedding("₹ 2,491.00"))
    }

    @Test
    fun `tabular right-aligned numerical column detection anchors both amounts cleanly`() {
        val row1 = TextElement(
            pageIndex = 0,
            originalText = "₹ 2,491.00",
            text = "₹ 2,491.00",
            originalBounds = PdfRect(440f, 180f, 520f, 194f),
            bounds = PdfRect(440f, 180f, 520f, 194f),
            fontSizePt = 11f,
            baselineYPt = 191f,
            originalBaselineYPt = 191f,
        )
        val row2 = TextElement(
            pageIndex = 0,
            originalText = "₹ 11.80",
            text = "₹ 11.80",
            originalBounds = PdfRect(458f, 200f, 520f, 214f),
            bounds = PdfRect(458f, 200f, 520f, 214f),
            fontSizePt = 11f,
            baselineYPt = 211f,
            originalBaselineYPt = 211f,
        )
        val label = TextElement(
            pageIndex = 0,
            originalText = "Total",
            text = "Total",
            originalBounds = PdfRect(56f, 180f, 92f, 194f),
            bounds = PdfRect(56f, 180f, 92f, 194f),
            fontSizePt = 11f,
            baselineYPt = 191f,
            originalBaselineYPt = 191f,
        )

        val aligned = TypographyEngine.applyTabularColumnAlignments(listOf(label, row1, row2), pageWidthPt = 595f)
        val alignedLabel = aligned.first { it.originalText == "Total" }
        val alignedRow1 = aligned.first { it.originalText == "₹ 2,491.00" }
        val alignedRow2 = aligned.first { it.originalText == "₹ 11.80" }

        assertEquals(TextAlignment.LEFT, alignedLabel.alignment)
        assertEquals(TextAlignment.RIGHT, alignedRow1.alignment)
        assertEquals(TextAlignment.RIGHT, alignedRow2.alignment)
        assertTrue(alignedRow1.isCurrencyOrNumeric)
        assertTrue(alignedRow2.isCurrencyOrNumeric)

        // When ₹ 11.80 is edited to a longer amount ₹ 11,240.80, right edge remains locked to 520.0 pt!
        val widerAnchoredLeft = TypographyEngine.computeAnchoredLeftX(alignedRow2, renderedWidthPt = 72f)
        assertEquals(520f, widerAnchoredLeft + 72f, 0.01f)
    }

    @Test
    fun `adaptive width management preserves size then tightens tracking then scales then flags overflow`() {
        val exact = TypographyEngine.computeAdaptiveFit(
            text = "total",
            targetWidthPt = 40f,
            fontSizePt = 12f,
            measureWidthPt = { spacing, scale ->
                TypographyEngine.measureApproxWidthPt("total", 12f, spacing, scale, false, false)
            },
        )
        assertEquals(WidthFitStatus.EXACT_FIT, exact.status)
        assertEquals(100f, exact.horizontalScalePct, 0.01f)

        val tightened = TypographyEngine.computeAdaptiveFit(
            text = "average",
            targetWidthPt = 42f,
            fontSizePt = 12f,
            measureWidthPt = { spacing, scale ->
                TypographyEngine.measureApproxWidthPt("average", 12f, spacing, scale, false, false)
            },
        )
        assertTrue(
            tightened.status == WidthFitStatus.TIGHTENED_SPACING ||
                tightened.status == WidthFitStatus.SCALED_HORIZONTALLY
        )
        assertTrue(tightened.horizontalScalePct >= 85f)

        val overflow = TypographyEngine.computeAdaptiveFit(
            text = "extraordinarilylongreplacement",
            targetWidthPt = 42f,
            fontSizePt = 12f,
            measureWidthPt = { spacing, scale ->
                TypographyEngine.measureApproxWidthPt(
                    "extraordinarilylongreplacement",
                    12f,
                    spacing,
                    scale,
                    false,
                    false,
                )
            },
        )
        assertEquals(WidthFitStatus.OVERFLOW, overflow.status)
        assertTrue(overflow.overflowPt > 0f)
        assertEquals(85f, overflow.horizontalScalePct, 0.01f)
    }

    @Test
    fun `quality report detects baseline shift overlap risk and unwanted spacing`() {
        val word = TextElement(
            pageIndex = 0,
            originalText = "average",
            text = "average",
            originalBounds = PdfRect(100f, 100f, 145f, 114f),
            bounds = PdfRect(100f, 100f, 145f, 114f),
            fontSizePt = 12f,
            fontWeightValue = 400,
            detectedFontSizePt = 12f,
            detectedFontWeight = 400,
            baselineYPt = 111.5f,
            originalBaselineYPt = 111.5f,
        )
        val neighbor = TextElement(
            pageIndex = 0,
            originalText = "cost",
            text = "cost",
            originalBounds = PdfRect(150f, 100f, 178f, 114f),
            bounds = PdfRect(150f, 100f, 178f, 114f),
            fontSizePt = 12f,
            baselineYPt = 111.5f,
            originalBaselineYPt = 111.5f,
        )

        val cleanReport = TypographyEngine.computeQualityReport(
            edited = word.copy(text = "typical"),
            measuredWidthPt = 42f,
            sameLineNeighbors = listOf(word, neighbor),
        )
        assertEquals(0f, cleanReport.fontSizeDeltaPt, 0.01f)
        assertEquals(0f, cleanReport.baselineDeltaPt, 0.01f)
        assertFalse(cleanReport.hasOverlapRisk)
        assertFalse(cleanReport.hasUnwantedSpacing)

        val badReport = TypographyEngine.computeQualityReport(
            edited = word.copy(
                text = "representative",
                baselineYPt = 114.5f,
                horizontalScalePct = 78f,
                fontWeightValue = 700,
            ),
            measuredWidthPt = 75f,
            sameLineNeighbors = listOf(word, neighbor),
        )
        assertEquals(3f, badReport.baselineDeltaPt, 0.01f)
        assertEquals(300, badReport.weightDelta)
        assertTrue(badReport.hasOverlapRisk)
        assertTrue(badReport.hasUnwantedSpacing)
    }

    @Test
    fun `font matcher detects bold serif and monospace descriptors accurately`() {
        val serifMatch = TypographyEngine.matchFontFromPdfFont("Report", PDType1Font.TIMES_BOLD, "Times-Bold")
        assertEquals("serif", serifMatch.fontFamilyId)
        assertTrue(serifMatch.isBold)
        assertTrue(serifMatch.isSerif)
        assertEquals(700, serifMatch.weightValue)

        val monoMatch = TypographyEngine.matchFontFromPdfFont("123.45", PDType1Font.COURIER, "Courier")
        assertEquals("monospace", monoMatch.fontFamilyId)
        assertTrue(monoMatch.isFixedPitch)
        assertEquals(400, monoMatch.weightValue)
    }

    @Test
    fun `truetype os2 fsType embedding guard rejects restricted license fonts`() {
        fun buildMinimalSfnt(fsType: Int): ByteArray {
            val bytes = ByteArray(64)
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
            buf.putInt(0, 0x00010000) // TrueType sfnt tag
            buf.putShort(4, 1) // 1 table
            // Table directory entry at offset 12
            "OS/2".toByteArray(Charsets.US_ASCII).copyInto(bytes, 12)
            buf.putInt(20, 32) // offset
            buf.putInt(24, 16) // length
            buf.putShort(32 + 8, fsType.toShort())
            return bytes
        }

        val restricted = buildMinimalSfnt(0x0002)
        val editable = buildMinimalSfnt(0x0008)
        assertTrue(TypographyEngine.isValidTrueTypeOrOpenType(restricted))
        assertTrue(TypographyEngine.isRestrictedEmbedding(restricted))
        assertFalse(TypographyEngine.isRestrictedEmbedding(editable))
    }

    @Test
    fun `native PDF extraction and export preserve font size baseline and surrounding words`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val engine = PdfContentEngine(context)

        val srcFile = File.createTempFile("qa_typo_src_", ".pdf", context.cacheDir)
        try {
            PDDocument().use { doc ->
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA_BOLD, 12f)
                    cs.setNonStrokingColor(0.08f, 0.14f, 0.25f)
                    cs.newLineAtOffset(56f, 740f)
                    cs.showText("The average fare today")
                    cs.endText()
                }
                doc.save(srcFile)
            }

            val openResult = engine.openAndInspectPdf(srcFile) as PdfOpenResult.Success
            val page0 = openResult.pages.first()
            val avgWord = page0.wordElements.first { it.originalText == "average" }
            val fareWord = page0.wordElements.first { it.originalText == "fare" }

            // Verify exact extracted font size & bold weight
            assertEquals(12f, avgWord.fontSizePt, 0.25f)
            assertTrue(avgWord.isBold)
            assertTrue(avgWord.baselineYPt > 90f && avgWord.baselineYPt < 115f)
            assertTrue(abs(avgWord.baselineYPt - fareWord.baselineYPt) <= 0.5f)

            // Replace "average" with "typical" preserving original baseline & bounds
            val editedAvg = avgWord.copy(text = "typical", isModified = true)
            val updatedPage = page0.copy(
                wordElements = page0.wordElements.map { if (it.id == avgWord.id) editedAvg else it }
            )
            val exportResult = engine.exportEditedPdf(openResult.workingPdfFile, listOf(updatedPage)).getOrThrow()

            // Re-open exported PDF and verify surrounding word "fare" stays intact and "typical" lands on same baseline
            val reopened = engine.openAndInspectPdf(exportResult.outputFile) as PdfOpenResult.Success
            val outWords = reopened.pages.first().wordElements
            val outFare = outWords.first { it.originalText == "fare" }
            val outTypical = outWords.first { it.originalText == "typical" }

            assertEquals(fareWord.originalBounds.left, outFare.originalBounds.left, 1.0f)
            assertEquals(fareWord.baselineYPt, outFare.baselineYPt, 0.5f)
            assertEquals(avgWord.baselineYPt, outTypical.baselineYPt, 0.75f)
            assertEquals(avgWord.fontSizePt, outTypical.fontSizePt, 0.25f)

            exportResult.outputFile.delete()
        } finally {
            srcFile.delete()
        }
    }
}
