package com.example.domain.model

sealed interface LoadStatus {
    data object Idle : LoadStatus
    data class Loading(val message: String = "Opening document…") : LoadStatus
    data class PasswordRequired(
        val fileName: String,
        val errorMessage: String? = null,
    ) : LoadStatus
    data object Ready : LoadStatus
    data class Error(val message: String) : LoadStatus
}

data class ExportUiState(
    val isExporting: Boolean = false,
    val suggestedFileName: String = "document_edited.pdf",
    val warnings: List<ExportWarning> = emptyList(),
    val lastExportSizeBytes: Long? = null,
    val exportedSuccessMessage: String? = null,
    val errorMessage: String? = null,
)

data class EditorUiState(
    val loadStatus: LoadStatus = LoadStatus.Idle,
    val documentId: Long = 0L,
    val documentName: String = "",
    val workingPdfPath: String = "",
    val originalSourceUri: String = "",
    val originalMimeType: String = "application/pdf",
    val originalExtension: String = "pdf",
    val isPasswordProtected: Boolean = false,
    val pages: List<PageModel> = emptyList(),
    val currentPageIndex: Int = 0,
    val zoomScale: Float = 1f,
    val activeTool: EditorTool = EditorTool.SELECT,
    val granularity: SelectionGranularity = SelectionGranularity.WORD,
    val selectedTextElement: TextElement? = null,
    val selectedImageId: String? = null,
    val showReplaceSheet: Boolean = false,
    val showThumbnailDrawer: Boolean = false,
    val showTextOverlayBoxes: Boolean = true,
    val drawColorArgb: Int = 0xFF1B365D.toInt(),
    val highlightColorArgb: Int = 0x66FACC15,
    val strokeWidthPt: Float = 2.5f,
    val undoCount: Int = 0,
    val redoCount: Int = 0,
    val isOcrRunning: Boolean = false,
    val selectedOcrLanguage: OcrLanguage = OcrLanguage.ENGLISH,
    val isBengaliModelInstalled: Boolean = false,
    val statusBannerMessage: String? = null,
    val snackbarMessage: String? = null,
    val exportState: ExportUiState = ExportUiState(),
) {
    val currentPage: PageModel? get() = pages.getOrNull(currentPageIndex)
    val pageCount: Int get() = pages.size
    val canUndo: Boolean get() = undoCount > 0
    val canRedo: Boolean get() = redoCount > 0
    val hasUnsavedChanges: Boolean get() = undoCount > 0
    val nativePagesCount: Int get() = pages.count { it.classification == PageClassification.NATIVE_TEXT }
    val scannedPagesCount: Int get() = pages.count { it.classification == PageClassification.SCANNED_RASTER }
}
