package com.example.domain.model

/**
 * Real reversible command stack supporting full Undo / Redo across
 * text edits, deletions, additions, moves/resizes, images, annotations,
 * freehand strokes, and OCR extraction.
 */
sealed interface EditCommand {
    val pageIndex: Int
    val summary: String
    val engineMode: String

    fun apply(page: PageModel): PageModel
    fun revert(page: PageModel): PageModel

    data class UpdateTextCommand(
        override val pageIndex: Int,
        val previous: TextElement,
        val updated: TextElement,
        val granularity: SelectionGranularity,
    ) : EditCommand {
        override val summary: String
            get() = if (updated.isDeleted) {
                "Deleted \"${previous.text.take(24)}\""
            } else if (previous.text != updated.text) {
                "Replaced \"${previous.text.take(18)}\" → \"${updated.text.take(18)}\""
            } else {
                "Formatted \"${updated.text.take(22)}\""
            }
        override val engineMode: String
            get() = if (updated.requiresPatchLayer) "SCANNED_RASTER" else "NATIVE_TEXT"

        override fun apply(page: PageModel): PageModel = replaceElement(page, updated)
        override fun revert(page: PageModel): PageModel = replaceElement(page, previous)

        private fun replaceElement(page: PageModel, target: TextElement): PageModel {
            return when (target.source) {
                ElementSource.USER_ADDED -> page.copy(
                    addedTextElements = page.addedTextElements.map { if (it.id == target.id) target else it }
                )
                else -> {
                    val newWords = page.wordElements.map { if (it.id == target.id) target else it }
                    val newLines = page.lineElements.map { if (it.id == target.id) target else it }
                    // When editing a whole line, also mark member words deleted/hidden to prevent double overlay
                    val updatedWords = if (target.lineGroupId == target.id && granularity == SelectionGranularity.LINE) {
                        newWords.map { word ->
                            if (word.lineGroupId == target.id && word.id != target.id) {
                                word.copy(isDeleted = target.isDeleted, isModified = target.isModified)
                            } else {
                                word
                            }
                        }
                    } else {
                        newWords
                    }
                    page.copy(wordElements = updatedWords, lineElements = newLines)
                }
            }
        }
    }

    data class AddTextCommand(
        override val pageIndex: Int,
        val element: TextElement,
    ) : EditCommand {
        override val summary: String = "Added \"${element.text.take(24)}\""
        override val engineMode: String = "USER_ADDED"

        override fun apply(page: PageModel): PageModel =
            page.copy(addedTextElements = page.addedTextElements + element)

        override fun revert(page: PageModel): PageModel =
            page.copy(addedTextElements = page.addedTextElements.filterNot { it.id == element.id })
    }

    data class DeleteAddedTextCommand(
        override val pageIndex: Int,
        val element: TextElement,
    ) : EditCommand {
        override val summary: String = "Removed added text"
        override val engineMode: String = "USER_ADDED"

        override fun apply(page: PageModel): PageModel =
            page.copy(addedTextElements = page.addedTextElements.filterNot { it.id == element.id })

        override fun revert(page: PageModel): PageModel =
            page.copy(addedTextElements = page.addedTextElements + element)
    }

    data class AddImageCommand(
        override val pageIndex: Int,
        val image: OverlayImageElement,
    ) : EditCommand {
        override val summary: String = "Inserted image"
        override val engineMode: String = "OVERLAY_IMAGE"

        override fun apply(page: PageModel): PageModel =
            page.copy(imageElements = page.imageElements + image)

        override fun revert(page: PageModel): PageModel =
            page.copy(imageElements = page.imageElements.filterNot { it.id == image.id })
    }

    data class RemoveImageCommand(
        override val pageIndex: Int,
        val image: OverlayImageElement,
    ) : EditCommand {
        override val summary: String = "Removed image"
        override val engineMode: String = "OVERLAY_IMAGE"

        override fun apply(page: PageModel): PageModel =
            page.copy(imageElements = page.imageElements.filterNot { it.id == image.id })

        override fun revert(page: PageModel): PageModel =
            page.copy(imageElements = page.imageElements + image)
    }

    data class AddAnnotationCommand(
        override val pageIndex: Int,
        val annotation: AnnotationMark,
    ) : EditCommand {
        override val summary: String = "Added ${annotation.kind.name.lowercase()}"
        override val engineMode: String = "ANNOTATION"

        override fun apply(page: PageModel): PageModel =
            page.copy(annotations = page.annotations + annotation)

        override fun revert(page: PageModel): PageModel =
            page.copy(annotations = page.annotations.filterNot { it.id == annotation.id })
    }

    data class RemoveAnnotationCommand(
        override val pageIndex: Int,
        val annotation: AnnotationMark,
    ) : EditCommand {
        override val summary: String = "Erased ${annotation.kind.name.lowercase()}"
        override val engineMode: String = "ANNOTATION"

        override fun apply(page: PageModel): PageModel =
            page.copy(annotations = page.annotations.filterNot { it.id == annotation.id })

        override fun revert(page: PageModel): PageModel =
            page.copy(annotations = page.annotations + annotation)
    }

    data class AddStrokeCommand(
        override val pageIndex: Int,
        val stroke: FreehandStroke,
    ) : EditCommand {
        override val summary: String = "Freehand ink stroke"
        override val engineMode: String = "VECTOR_PATH"

        override fun apply(page: PageModel): PageModel =
            page.copy(strokes = page.strokes + stroke)

        override fun revert(page: PageModel): PageModel =
            page.copy(strokes = page.strokes.filterNot { it.id == stroke.id })
    }

    data class RemoveStrokeCommand(
        override val pageIndex: Int,
        val stroke: FreehandStroke,
    ) : EditCommand {
        override val summary: String = "Erased ink stroke"
        override val engineMode: String = "VECTOR_PATH"

        override fun apply(page: PageModel): PageModel =
            page.copy(strokes = page.strokes.filterNot { it.id == stroke.id })

        override fun revert(page: PageModel): PageModel =
            page.copy(strokes = page.strokes + stroke)
    }

    data class ApplyOcrCommand(
        override val pageIndex: Int,
        val language: OcrLanguage,
        val previousWords: List<TextElement>,
        val previousLines: List<TextElement>,
        val previousLang: OcrLanguage?,
        val newWords: List<TextElement>,
        val newLines: List<TextElement>,
    ) : EditCommand {
        override val summary: String = "OCR (${language.label}): ${newWords.size} regions"
        override val engineMode: String = "SCANNED_RASTER"

        override fun apply(page: PageModel): PageModel = page.copy(
            wordElements = newWords,
            lineElements = newLines,
            ocrLanguageApplied = language,
        )

        override fun revert(page: PageModel): PageModel = page.copy(
            wordElements = previousWords,
            lineElements = previousLines,
            ocrLanguageApplied = previousLang,
        )
    }
}
