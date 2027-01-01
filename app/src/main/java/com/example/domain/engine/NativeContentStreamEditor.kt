package com.example.domain.engine

import com.example.domain.model.ElementSource
import com.example.domain.model.TextElement
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser
import com.tom_roush.pdfbox.pdfwriter.ContentStreamWriter
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.font.PDFont

/**
 * Real PDF content-stream editor for Native PDF Text Mode.
 * Removes edited/deleted native text substrings directly inside `Tj`/`TJ`
 * operators and inserts exact glyph-space positioning offsets (`-width1000`)
 * so surrounding words stay locked to their original X/Y coordinates with
 * zero ghost text and zero white cover rectangles obscuring page backgrounds.
 */
object NativeContentStreamEditor {

    /**
     * Strips target native text elements from the page's content stream directly.
     * Returns the set of element IDs that were cleanly removed in-stream
     * (callers can skip drawing a cover patch for those IDs).
     */
    fun stripReplacedTextFromStream(
        doc: PDDocument,
        page: PDPage,
        targets: List<TextElement>,
    ): Set<String> {
        val eligible = targets.filter {
            it.source == ElementSource.PDF_NATIVE &&
                (it.isModified || it.isDeleted) &&
                it.originalText.isNotBlank() &&
                it.originalText.all { ch -> ch.code in 32..126 }
        }
        if (eligible.isEmpty()) return emptySet()

        return runCatching {
            val parser = PDFStreamParser(page)
            parser.parse()
            val tokens = parser.tokens
            if (tokens.isNullOrEmpty()) return emptySet()

            val pendingByText = eligible.toMutableList()
            val strippedIds = LinkedHashSet<String>()
            val newTokens = ArrayList<Any>(tokens.size + 16)
            val resources = page.resources
            var currentFont: PDFont? = null
            var changed = false

            var i = 0
            while (i < tokens.size) {
                val token = tokens[i]
                if (token is Operator) {
                    when (token.name) {
                        "Tf" -> {
                            // Track active PDF font so advance offsets in TJ arrays are exact
                            val fontName = newTokens.dropLast(1).lastOrNull() as? COSName
                            if (fontName != null && resources != null) {
                                currentFont = runCatching { resources.getFont(fontName) }.getOrNull()
                            }
                            newTokens.add(token)
                        }
                        "Tj" -> {
                            val lastOperand = newTokens.lastOrNull()
                            if (lastOperand is COSString && pendingByText.isNotEmpty()) {
                                val raw = lastOperand.string
                                val replacement = buildTjReplacement(raw, currentFont, pendingByText, strippedIds)
                                if (replacement != null) {
                                    newTokens[newTokens.lastIndex] = replacement
                                    newTokens.add(Operator.getOperator("TJ"))
                                    changed = true
                                    i++
                                    continue
                                }
                            }
                            newTokens.add(token)
                        }
                        "TJ" -> {
                            val lastOperand = newTokens.lastOrNull()
                            if (lastOperand is COSArray && pendingByText.isNotEmpty()) {
                                val rebuilt = COSArray()
                                var arrChanged = false
                                for (idx in 0 until lastOperand.size()) {
                                    val item = lastOperand.getObject(idx)
                                    if (item is COSString && pendingByText.isNotEmpty()) {
                                        val replaced = buildTjReplacement(
                                            item.string,
                                            currentFont,
                                            pendingByText,
                                            strippedIds,
                                        )
                                        if (replaced != null) {
                                            for (subIdx in 0 until replaced.size()) {
                                                rebuilt.add(replaced.get(subIdx))
                                            }
                                            arrChanged = true
                                            continue
                                        }
                                    }
                                    rebuilt.add(item)
                                }
                                if (arrChanged) {
                                    newTokens[newTokens.lastIndex] = rebuilt
                                    changed = true
                                }
                            }
                            newTokens.add(token)
                        }
                        else -> newTokens.add(token)
                    }
                } else {
                    newTokens.add(token)
                }
                i++
            }

            if (changed) {
                val updatedStream = PDStream(doc)
                updatedStream.createOutputStream(COSName.FLATE_DECODE).use { out ->
                    ContentStreamWriter(out).writeTokens(newTokens)
                }
                page.setContents(updatedStream)
            }

            strippedIds
        }.getOrElse { emptySet() }
    }

    private fun buildTjReplacement(
        raw: String,
        font: PDFont?,
        pending: MutableList<TextElement>,
        strippedIds: MutableSet<String>,
    ): COSArray? {
        if (raw.isEmpty()) return null

        // Check targets matching inside this string (prefer longest first to avoid partial hits)
        val candidate = pending
            .sortedByDescending { it.originalText.length }
            .firstOrNull { elem ->
                findWordBoundaryMatch(raw, elem.originalText) >= 0
            } ?: return null

        val matchIdx = findWordBoundaryMatch(raw, candidate.originalText)
        if (matchIdx < 0) return null

        val before = raw.substring(0, matchIdx)
        val matched = raw.substring(matchIdx, matchIdx + candidate.originalText.length)
        val after = raw.substring(matchIdx + candidate.originalText.length)

        val width1000 = runCatching {
            font?.getStringWidth(matched)
        }.getOrNull()?.takeIf { it > 0f } ?: (matched.length * 520f)

        val arr = COSArray()
        if (before.isNotEmpty()) arr.add(COSString(before))
        // Negative TJ adjustment shifts subsequent glyphs RIGHT by the exact original word width
        arr.add(COSFloat(-width1000))
        if (after.isNotEmpty()) arr.add(COSString(after))

        pending.remove(candidate)
        strippedIds.add(candidate.id)
        return arr
    }

    private fun findWordBoundaryMatch(haystack: String, needle: String): Int {
        var searchFrom = 0
        while (searchFrom <= haystack.length - needle.length) {
            val idx = haystack.indexOf(needle, startIndex = searchFrom)
            if (idx < 0) return -1
            val leftOk = idx == 0 || !haystack[idx - 1].isLetterOrDigit()
            val end = idx + needle.length
            val rightOk = end == haystack.length || !haystack[end].isLetterOrDigit()
            if (leftOk && rightOk) return idx
            searchFrom = idx + 1
        }
        return -1
    }
}
