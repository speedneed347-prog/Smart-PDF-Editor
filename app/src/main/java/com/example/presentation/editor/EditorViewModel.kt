package com.example.presentation.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.net.Uri
import android.util.LruCache
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.core.util.ColorSampler
import com.example.core.util.FontRegistry
import com.example.core.util.SafFileHelper
import com.example.data.db.RecentDocEntity
import com.example.data.repo.DocumentRepository
import com.example.domain.engine.DocxEngine
import com.example.domain.engine.ImageToPdfEngine
import com.example.domain.engine.OcrEngine
import com.example.domain.engine.OcrModelManager
import com.example.domain.engine.OcrModelStatus
import com.example.domain.engine.OcrModelsState
import com.example.domain.engine.OcrResult
import com.example.domain.engine.PdfContentEngine
import com.example.domain.engine.PdfOpenResult
import com.example.domain.model.AnnotationKind
import com.example.domain.model.AnnotationMark
import com.example.domain.model.EditCommand
import com.example.domain.model.EditorTool
import com.example.domain.model.EditorUiState
import com.example.domain.model.ElementSource
import com.example.domain.model.ExportWarning
import com.example.domain.model.FreehandStroke
import com.example.domain.model.LoadStatus
import com.example.domain.model.OcrLanguage
import com.example.domain.model.OverlayImageElement
import com.example.domain.model.PageClassification
import com.example.domain.model.PageModel
import com.example.domain.model.PdfRect
import com.example.domain.model.SelectionGranularity
import com.example.domain.model.StrokePoint
import com.example.domain.model.TextElement
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.abs
import kotlin.math.hypot

class EditorViewModel(
    private val appContext: Context,
    private val repository: DocumentRepository,
    private val pdfEngine: PdfContentEngine,
    private val ocrEngine: OcrEngine,
    private val ocrModelManager: OcrModelManager,
    private val docxEngine: DocxEngine,
    private val imageToPdfEngine: ImageToPdfEngine,
) : ViewModel() {

    val ocrModelsState: StateFlow<OcrModelsState> = ocrModelManager.state

    private val _uiState = MutableStateFlow(
        EditorUiState(isBengaliModelInstalled = ocrEngine.isBengaliModelInstalled())
    )
    val uiState: StateFlow<EditorUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            ocrModelManager.state.collect { models ->
                val benReady = models.bengali is OcrModelStatus.Ready || ocrEngine.isBengaliModelInstalled()
                _uiState.update { cur ->
                    if (cur.isBengaliModelInstalled == benReady) cur
                    else cur.copy(isBengaliModelInstalled = benReady)
                }
            }
        }
    }

    private val undoStack = ArrayDeque<EditCommand>()
    private val redoStack = ArrayDeque<EditCommand>()

    private var pendingSourceCopy: File? = null
    private var pendingDisplayName: String = ""
    private var pendingSourceUri: String = ""
    private var pendingMimeType: String = "application/pdf"
    private var pendingExtension: String = "pdf"
    private var lastExportedFile: File? = null

    private val pageBitmapCache = object : LruCache<String, Bitmap>(16 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }

    private val thumbnailCache = object : LruCache<Int, Bitmap>(4 * 1024) {
        override fun sizeOf(key: Int, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }

    fun openFromUri(uri: Uri) {
        viewModelScope.launch {
            resetWorkspace()
            _uiState.update { it.copy(loadStatus = LoadStatus.Loading("Copying document safely…")) }
            val copyResult = SafFileHelper.copyUriToWorkspace(appContext, uri)
            val copied = copyResult.getOrElse { err ->
                _uiState.update {
                    it.copy(loadStatus = LoadStatus.Error(err.localizedMessage ?: "Failed to import document."))
                }
                return@launch
            }
            pendingSourceCopy = copied.cacheFile
            pendingDisplayName = copied.displayName
            pendingSourceUri = copied.sourceUriString
            pendingMimeType = copied.mimeType
            pendingExtension = copied.extension

            routeAndOpenFile(
                file = copied.cacheFile,
                extension = copied.extension,
                displayName = copied.displayName,
                mimeType = copied.mimeType,
                sourceUri = copied.sourceUriString,
                password = null,
            )
        }
    }

    fun openRecentDocument(doc: RecentDocEntity) {
        viewModelScope.launch {
            resetWorkspace()
            _uiState.update { it.copy(loadStatus = LoadStatus.Loading("Reopening document…")) }
            val cached = File(doc.cachePath)
            val fileToOpen = if (cached.exists() && cached.length() > 0L) {
                cached
            } else if (doc.sourceUri.isNotBlank()) {
                val reCopy = SafFileHelper.copyUriToWorkspace(appContext, Uri.parse(doc.sourceUri))
                reCopy.getOrNull()?.cacheFile
            } else {
                null
            }

            if (fileToOpen == null) {
                _uiState.update {
                    it.copy(
                        loadStatus = LoadStatus.Error(
                            "The cached copy is no longer available. Please reopen the file from Home."
                        )
                    )
                }
                return@launch
            }

            pendingSourceCopy = fileToOpen
            pendingDisplayName = doc.displayName
            pendingSourceUri = doc.sourceUri
            pendingMimeType = doc.mimeType
            pendingExtension = doc.fileExtension

            openPdfFile(
                pdfFile = fileToOpen,
                displayName = doc.displayName,
                sourceUri = doc.sourceUri,
                mimeType = doc.mimeType,
                extension = doc.fileExtension,
                password = null,
                initialPageIndex = doc.lastPageIndex,
            )
        }
    }

    fun createBlankDocument() {
        viewModelScope.launch {
            resetWorkspace()
            _uiState.update { it.copy(loadStatus = LoadStatus.Loading("Creating blank A4 document…")) }
            val name = "Untitled_${System.currentTimeMillis() % 10000}.pdf"
            val blank = runCatching { pdfEngine.createBlankPdf("New Document") }.getOrElse { err ->
                _uiState.update {
                    it.copy(loadStatus = LoadStatus.Error(err.localizedMessage ?: "Failed to create blank PDF."))
                }
                return@launch
            }
            pendingSourceCopy = blank
            pendingDisplayName = name
            pendingSourceUri = ""
            pendingMimeType = "application/pdf"
            pendingExtension = "pdf"

            openPdfFile(
                pdfFile = blank,
                displayName = name,
                sourceUri = "",
                mimeType = "application/pdf",
                extension = "pdf",
                password = null,
            )
        }
    }

    fun submitPdfPassword(password: String) {
        val file = pendingSourceCopy ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(loadStatus = LoadStatus.Loading("Decrypting working copy…")) }
            openPdfFile(
                pdfFile = file,
                displayName = pendingDisplayName,
                sourceUri = pendingSourceUri,
                mimeType = pendingMimeType,
                extension = pendingExtension,
                password = password,
            )
        }
    }

    private suspend fun routeAndOpenFile(
        file: File,
        extension: String,
        displayName: String,
        mimeType: String,
        sourceUri: String,
        password: String?,
    ) {
        when (extension.lowercase()) {
            "pdf" -> openPdfFile(file, displayName, sourceUri, mimeType, extension, password)
            "docx" -> {
                _uiState.update { it.copy(loadStatus = LoadStatus.Loading("Parsing DOCX structure…")) }
                val pdfCopy = docxEngine.convertDocxToWorkingPdf(file).getOrElse { err ->
                    _uiState.update {
                        it.copy(loadStatus = LoadStatus.Error(err.localizedMessage ?: "Could not parse DOCX file."))
                    }
                    return
                }
                openPdfFile(pdfCopy, displayName, sourceUri, mimeType, extension, null)
            }
            "txt" -> {
                _uiState.update { it.copy(loadStatus = LoadStatus.Loading("Formatting text document…")) }
                val pdfCopy = docxEngine.convertTextToWorkingPdf(file).getOrElse { err ->
                    _uiState.update {
                        it.copy(loadStatus = LoadStatus.Error(err.localizedMessage ?: "Could not read TXT file."))
                    }
                    return
                }
                openPdfFile(pdfCopy, displayName, sourceUri, mimeType, extension, null)
            }
            "jpg", "jpeg", "png", "tif", "tiff" -> {
                _uiState.update { it.copy(loadStatus = LoadStatus.Loading("Preparing image for OCR editing…")) }
                val pdfCopy = imageToPdfEngine.convertImageToWorkingPdf(file, extension).getOrElse { err ->
                    _uiState.update {
                        it.copy(loadStatus = LoadStatus.Error(err.localizedMessage ?: "Unsupported or invalid image file."))
                    }
                    return
                }
                openPdfFile(pdfCopy, displayName, sourceUri, mimeType, extension, null)
            }
            else -> {
                // Attempt PDF inspection in case extension was omitted
                openPdfFile(file, displayName, sourceUri, mimeType, extension, password)
            }
        }
    }

    private suspend fun openPdfFile(
        pdfFile: File,
        displayName: String,
        sourceUri: String,
        mimeType: String,
        extension: String,
        password: String?,
        initialPageIndex: Int = 0,
    ) {
        when (val result = pdfEngine.openAndInspectPdf(pdfFile, password)) {
            is PdfOpenResult.PasswordRequired -> {
                _uiState.update {
                    it.copy(
                        loadStatus = LoadStatus.PasswordRequired(
                            fileName = displayName,
                            errorMessage = result.errorMessage,
                        )
                    )
                }
            }
            is PdfOpenResult.CorruptedOrInvalid -> {
                _uiState.update {
                    it.copy(loadStatus = LoadStatus.Error(result.reason))
                }
            }
            is PdfOpenResult.Success -> {
                val safePage = initialPageIndex.coerceIn(0, (result.pages.size - 1).coerceAtLeast(0))
                val nativeCount = result.pages.count { it.classification == PageClassification.NATIVE_TEXT }
                val scannedCount = result.pages.size - nativeCount

                val docId = runCatching {
                    repository.upsertDocument(
                        RecentDocEntity(
                            displayName = displayName,
                            sourceUri = sourceUri,
                            cachePath = result.workingPdfFile.absolutePath,
                            mimeType = mimeType,
                            fileExtension = extension,
                            pageCount = result.pages.size,
                            nativePagesCount = nativeCount,
                            scannedPagesCount = scannedCount,
                            fileSizeBytes = result.workingPdfFile.length(),
                            isPasswordProtected = result.wasPasswordProtected,
                            lastPageIndex = safePage,
                        )
                    )
                }.getOrDefault(0L)

                _uiState.update {
                    it.copy(
                        loadStatus = LoadStatus.Ready,
                        documentId = docId,
                        documentName = displayName,
                        workingPdfPath = result.workingPdfFile.absolutePath,
                        originalSourceUri = sourceUri,
                        originalMimeType = mimeType,
                        originalExtension = extension,
                        isPasswordProtected = result.wasPasswordProtected,
                        pages = result.pages,
                        currentPageIndex = safePage,
                        zoomScale = 1f,
                        activeTool = EditorTool.SELECT,
                        selectedTextElement = null,
                        selectedImageId = null,
                        showReplaceSheet = false,
                        isBengaliModelInstalled = ocrEngine.isBengaliModelInstalled(),
                        exportState = it.exportState.copy(
                            suggestedFileName = SafFileHelper.suggestExportFileName(displayName),
                            exportedSuccessMessage = null,
                            errorMessage = null,
                        ),
                        statusBannerMessage = if (result.pages[safePage].classification == PageClassification.SCANNED_RASTER) {
                            "Scanned raster page detected — run OCR to enable text editing."
                        } else null,
                    )
                }
            }
        }
    }

    suspend fun loadPageBitmap(pageIndex: Int, widthPx: Int = 1800): Bitmap? {
        val path = _uiState.value.workingPdfPath
        if (path.isBlank()) return null
        val key = "${pageIndex}_$widthPx"
        pageBitmapCache.get(key)?.let { return it }
        val bmp = pdfEngine.renderPageBitmap(File(path), pageIndex, widthPx) ?: return null
        pageBitmapCache.put(key, bmp)
        return bmp
    }

    suspend fun loadPageRegionBitmap(
        pageIndex: Int,
        regionPdfRect: PdfRect,
        outWidthPx: Int,
        outHeightPx: Int,
    ): Bitmap? {
        val path = _uiState.value.workingPdfPath
        val page = _uiState.value.pages.getOrNull(pageIndex) ?: return null
        if (path.isBlank()) return null
        return pdfEngine.renderPageRegionBitmap(
            pdfFile = File(path),
            pageIndex = pageIndex,
            regionPdfRect = regionPdfRect,
            pageWidthPt = page.widthPt,
            pageHeightPt = page.heightPt,
            outWidthPx = outWidthPx,
            outHeightPx = outHeightPx,
        )
    }

    suspend fun loadThumbnailBitmap(pageIndex: Int): Bitmap? {
        val path = _uiState.value.workingPdfPath
        if (path.isBlank()) return null
        thumbnailCache.get(pageIndex)?.let { return it }
        val bmp = pdfEngine.renderPageBitmap(File(path), pageIndex, 220) ?: return null
        thumbnailCache.put(pageIndex, bmp)
        return bmp
    }

    fun selectTool(tool: EditorTool) {
        _uiState.update { state ->
            when (tool) {
                EditorTool.REPLACE, EditorTool.EDIT -> {
                    val selected = state.selectedTextElement
                    if (selected != null) {
                        state.copy(activeTool = tool, showReplaceSheet = true)
                    } else {
                        state.copy(
                            activeTool = tool,
                            snackbarMessage = "Tap any text box on the page to edit or replace.",
                        )
                    }
                }
                EditorTool.DELETE -> {
                    val selected = state.selectedTextElement
                    if (selected != null) {
                        deleteTextElement(selected)
                        state.copy(activeTool = EditorTool.SELECT)
                    } else if (state.selectedImageId != null) {
                        removeSelectedImage()
                        state.copy(activeTool = EditorTool.SELECT)
                    } else {
                        state.copy(
                            activeTool = tool,
                            snackbarMessage = "Tap any text or image to delete it.",
                        )
                    }
                }
                else -> state.copy(activeTool = tool)
            }
        }
    }

    fun toggleGranularity() {
        _uiState.update {
            val next = if (it.granularity == SelectionGranularity.WORD) {
                SelectionGranularity.LINE
            } else {
                SelectionGranularity.WORD
            }
            it.copy(granularity = next, selectedTextElement = null)
        }
    }

    fun toggleThumbnailDrawer() {
        _uiState.update { it.copy(showThumbnailDrawer = !it.showThumbnailDrawer) }
    }

    fun toggleOverlayBoxes() {
        _uiState.update { it.copy(showTextOverlayBoxes = !it.showTextOverlayBoxes) }
    }

    fun setPageIndex(pageIndex: Int) {
        val state = _uiState.value
        val clamped = pageIndex.coerceIn(0, (state.pageCount - 1).coerceAtLeast(0))
        if (clamped == state.currentPageIndex) return
        val newPage = state.pages.getOrNull(clamped)
        _uiState.update {
            it.copy(
                currentPageIndex = clamped,
                selectedTextElement = null,
                selectedImageId = null,
                showReplaceSheet = false,
                statusBannerMessage = if (newPage?.classification == PageClassification.SCANNED_RASTER &&
                    newPage.wordElements.isEmpty()
                ) {
                    "Scanned page — run OCR to extract selectable text regions."
                } else null,
            )
        }
        viewModelScope.launch {
            if (state.documentId > 0L) {
                repository.touchDocument(state.documentId, clamped)
            }
        }
    }

    fun setZoom(scale: Float) {
        _uiState.update { it.copy(zoomScale = scale.coerceIn(0.5f, 4.5f)) }
    }

    fun zoomIn() = setZoom(_uiState.value.zoomScale + 0.25f)
    fun zoomOut() = setZoom(_uiState.value.zoomScale - 0.25f)
    fun resetZoom() = setZoom(1f)

    fun setOcrLanguage(language: OcrLanguage) {
        _uiState.update {
            it.copy(
                selectedOcrLanguage = language,
                isBengaliModelInstalled = ocrEngine.isBengaliModelInstalled(),
            )
        }
    }

    fun runOcrOnCurrentPage(language: OcrLanguage = _uiState.value.selectedOcrLanguage) {
        val state = _uiState.value
        val page = state.currentPage ?: return
        if (state.isOcrRunning) return

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isOcrRunning = true,
                    selectedOcrLanguage = language,
                    statusBannerMessage = "Running offline ${language.label} OCR (${language.scriptLabel})…",
                )
            }
            val bitmap = loadPageBitmap(page.pageIndex, widthPx = 1600)
            if (bitmap == null) {
                _uiState.update {
                    it.copy(
                        isOcrRunning = false,
                        statusBannerMessage = null,
                        snackbarMessage = "Unable to render page for OCR.",
                    )
                }
                return@launch
            }

            when (val res = ocrEngine.recognizePage(bitmap, page.pageIndex, page.widthPt, page.heightPt, language)) {
                is OcrResult.BengaliModelMissing -> {
                    ocrModelManager.downloadBengaliModel()
                    _uiState.update {
                        it.copy(
                            isOcrRunning = false,
                            isBengaliModelInstalled = false,
                            statusBannerMessage = "Downloading official Bengali OCR model (ben.traineddata, ~836 KB)…",
                            snackbarMessage = "Downloading official Bengali OCR model… Please retry in a moment.",
                        )
                    }
                }
                is OcrResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            isOcrRunning = false,
                            statusBannerMessage = null,
                            snackbarMessage = res.message,
                        )
                    }
                }
                is OcrResult.Success -> {
                    if (res.words.isEmpty() && res.lines.isEmpty()) {
                        _uiState.update {
                            it.copy(
                                isOcrRunning = false,
                                statusBannerMessage = "No ${language.label} text regions detected on this page.",
                            )
                        }
                    } else {
                        val cmd = EditCommand.ApplyOcrCommand(
                            pageIndex = page.pageIndex,
                            language = language,
                            previousWords = page.wordElements,
                            previousLines = page.lineElements,
                            previousLang = page.ocrLanguageApplied,
                            newWords = res.words,
                            newLines = res.lines,
                        )
                        executeCommand(cmd)
                        _uiState.update {
                            it.copy(
                                isOcrRunning = false,
                                statusBannerMessage = "Detected ${res.words.size} words (${language.label}) · Tap any box to correct.",
                                showTextOverlayBoxes = true,
                            )
                        }
                    }
                }
            }
        }
    }

    fun downloadBengaliModelAndNotify() {
        ocrModelManager.downloadBengaliModel()
        _uiState.update {
            it.copy(
                statusBannerMessage = "Downloading official Bengali OCR model (ben.traineddata, ~836 KB)…",
                snackbarMessage = "Downloading official Bengali OCR model…",
            )
        }
    }

    fun importBengaliTrainedData(uri: Uri) {
        viewModelScope.launch {
            SafFileHelper.importBengaliTrainedData(appContext, uri)
                .onSuccess {
                    ocrModelManager.markBengaliInstalled()
                    _uiState.update {
                        it.copy(
                            isBengaliModelInstalled = true,
                            snackbarMessage = "Bengali OCR model installed. Running Bengali OCR…",
                        )
                    }
                    runOcrOnCurrentPage(OcrLanguage.BENGALI)
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(snackbarMessage = err.localizedMessage ?: "Failed to import ben.traineddata.")
                    }
                }
        }
    }

    /**
     * Central tap dispatcher in PDF point coordinates (0..pageWidthPt, 0..pageHeightPt).
     */
    fun onCanvasTap(pdfX: Float, pdfY: Float) {
        val state = _uiState.value
        val page = state.currentPage ?: return

        val hitImage = page.imageElements.lastOrNull { it.bounds.contains(pdfX, pdfY, slop = 6f) }
        val hitText = page.addedTextElements.lastOrNull { !it.isDeleted && it.bounds.contains(pdfX, pdfY, slop = 6f) }
            ?: page.selectableElements(state.granularity)
                .filter { !it.isDeleted }
                .firstOrNull { it.bounds.contains(pdfX, pdfY, slop = 5f) }

        when (state.activeTool) {
            EditorTool.SELECT -> {
                if (hitText != null) {
                    val alreadySelected = state.selectedTextElement?.id == hitText.id
                    if (alreadySelected) {
                        openReplaceSheetWithSampledColors(hitText)
                    } else {
                        _uiState.update {
                            it.copy(selectedTextElement = hitText, selectedImageId = null)
                        }
                    }
                } else if (hitImage != null) {
                    _uiState.update {
                        it.copy(selectedImageId = hitImage.id, selectedTextElement = null)
                    }
                } else {
                    _uiState.update {
                        it.copy(selectedTextElement = null, selectedImageId = null)
                    }
                }
            }
            EditorTool.EDIT, EditorTool.REPLACE -> {
                if (hitText != null) {
                    openReplaceSheetWithSampledColors(hitText)
                } else {
                    _uiState.update {
                        it.copy(snackbarMessage = "No text box at this spot. Switch to Add Text to insert new text.")
                    }
                }
            }
            EditorTool.DELETE -> {
                if (hitText != null) {
                    deleteTextElement(hitText)
                } else if (hitImage != null) {
                    executeCommand(EditCommand.RemoveImageCommand(page.pageIndex, hitImage))
                    _uiState.update { it.copy(selectedImageId = null, snackbarMessage = "Image removed.") }
                }
            }
            EditorTool.ADD_TEXT -> {
                val width = (page.widthPt * 0.42f).coerceIn(110f, 240f)
                val height = 28f
                val left = (pdfX - 10f).coerceIn(8f, (page.widthPt - width - 8f).coerceAtLeast(8f))
                val top = (pdfY - height / 2f).coerceIn(8f, (page.heightPt - height - 8f).coerceAtLeast(8f))
                val bounds = PdfRect(left, top, left + width, top + height)
                val newElement = TextElement(
                    pageIndex = page.pageIndex,
                    originalText = "",
                    text = "",
                    originalBounds = bounds,
                    bounds = bounds,
                    fontFamilyId = "noto_sans",
                    originalFontName = "Noto Sans",
                    fontSizePt = 13f,
                    textColorArgb = state.drawColorArgb,
                    backgroundColorArgb = 0x00FFFFFF,
                    source = ElementSource.USER_ADDED,
                )
                _uiState.update {
                    it.copy(
                        selectedTextElement = newElement,
                        showReplaceSheet = true,
                        activeTool = EditorTool.SELECT,
                    )
                }
            }
            EditorTool.HIGHLIGHT -> {
                val targetRect = hitText?.bounds ?: PdfRect(
                    left = (pdfX - 42f).coerceAtLeast(0f),
                    top = (pdfY - 8f).coerceAtLeast(0f),
                    right = (pdfX + 42f).coerceAtMost(page.widthPt),
                    bottom = (pdfY + 8f).coerceAtMost(page.heightPt),
                )
                executeCommand(
                    EditCommand.AddAnnotationCommand(
                        page.pageIndex,
                        AnnotationMark(
                            pageIndex = page.pageIndex,
                            kind = AnnotationKind.HIGHLIGHT,
                            bounds = targetRect,
                            colorArgb = state.highlightColorArgb,
                        ),
                    )
                )
            }
            EditorTool.UNDERLINE -> {
                val targetRect = hitText?.bounds ?: PdfRect(
                    left = (pdfX - 45f).coerceAtLeast(0f),
                    top = (pdfY - 6f).coerceAtLeast(0f),
                    right = (pdfX + 45f).coerceAtMost(page.widthPt),
                    bottom = (pdfY + 6f).coerceAtMost(page.heightPt),
                )
                executeCommand(
                    EditCommand.AddAnnotationCommand(
                        page.pageIndex,
                        AnnotationMark(
                            pageIndex = page.pageIndex,
                            kind = AnnotationKind.UNDERLINE,
                            bounds = targetRect,
                            colorArgb = 0xFF0F766E.toInt(),
                        ),
                    )
                )
            }
            EditorTool.STRIKETHROUGH -> {
                val targetRect = hitText?.bounds ?: PdfRect(
                    left = (pdfX - 45f).coerceAtLeast(0f),
                    top = (pdfY - 6f).coerceAtLeast(0f),
                    right = (pdfX + 45f).coerceAtMost(page.widthPt),
                    bottom = (pdfY + 6f).coerceAtMost(page.heightPt),
                )
                executeCommand(
                    EditCommand.AddAnnotationCommand(
                        page.pageIndex,
                        AnnotationMark(
                            pageIndex = page.pageIndex,
                            kind = AnnotationKind.STRIKETHROUGH,
                            bounds = targetRect,
                            colorArgb = 0xFFB3261E.toInt(),
                        ),
                    )
                )
            }
            EditorTool.ERASER -> eraseAtPoint(page, pdfX, pdfY)
            EditorTool.DRAW, EditorTool.ADD_IMAGE -> Unit
        }
    }

    private fun openReplaceSheetWithSampledColors(element: TextElement) {
        viewModelScope.launch {
            var enriched = element
            if (!element.isModified && element.source != ElementSource.USER_ADDED) {
                val page = _uiState.value.pages.getOrNull(element.pageIndex)
                val path = _uiState.value.workingPdfPath
                if (page != null && path.isNotBlank()) {
                    // Render a razor-sharp ~600 DPI vector crop around ONLY this word/line
                    // so color grading, ink depth, weight, and font size are measured cleanly
                    // without blurry anti-aliasing fringes.
                    val padPt = 5f
                    val cropRect = PdfRect(
                        left = (element.originalBounds.left - padPt).coerceAtLeast(0f),
                        top = (element.originalBounds.top - padPt).coerceAtLeast(0f),
                        right = (element.originalBounds.right + padPt).coerceAtMost(page.widthPt),
                        bottom = (element.originalBounds.bottom + padPt).coerceAtMost(page.heightPt),
                    )
                    val sampleScale = (480f / cropRect.width.coerceAtLeast(12f)).coerceIn(4f, 10f)
                    val cropW = (cropRect.width * sampleScale).toInt().coerceIn(64, 960)
                    val cropH = (cropRect.height * sampleScale).toInt().coerceIn(32, 480)

                    val cropBmp = pdfEngine.renderPageRegionBitmap(
                        pdfFile = File(path),
                        pageIndex = element.pageIndex,
                        regionPdfRect = cropRect,
                        pageWidthPt = page.widthPt,
                        pageHeightPt = page.heightPt,
                        outWidthPx = cropW,
                        outHeightPx = cropH,
                    )

                    if (cropBmp != null) {
                        val sx = cropBmp.width / cropRect.width.coerceAtLeast(1f)
                        val sy = cropBmp.height / cropRect.height.coerceAtLeast(1f)
                        val innerRectPx = RectF(
                            (element.originalBounds.left - cropRect.left) * sx,
                            (element.originalBounds.top - cropRect.top) * sy,
                            (element.originalBounds.right - cropRect.left) * sx,
                            (element.originalBounds.bottom - cropRect.top) * sy,
                        )
                        val style = withContext(Dispatchers.Default) {
                            ColorSampler.analyzeTextStyle(
                                bitmap = cropBmp,
                                boxInBitmapPx = innerRectPx,
                                pxPerPtY = sy,
                                hintBoldFromPdfFont = element.isBold,
                                hintFontSizePt = element.fontSizePt,
                            )
                        }
                        cropBmp.recycle()
                        val isNative = element.source == ElementSource.PDF_NATIVE
                        // For native PDF text, trust exact PDF content-stream font size & real RGB ink unless missing
                        val resolvedFontSize = if (isNative && element.fontSizePt in 4f..144f) {
                            element.fontSizePt
                        } else {
                            style.measuredFontSizePt ?: element.fontSizePt
                        }
                        val resolvedWeight = if (isNative && element.detectedFontWeight > 400) {
                            maxOf(element.detectedFontWeight, style.estimatedFontWeight)
                        } else {
                            style.estimatedFontWeight
                        }
                        val isNumeric = com.example.domain.engine.TypographyEngine.isCurrencyOrNumeric(element.originalText)
                        val matchReason = element.fontMatchReason.ifBlank {
                            if (element.source == ElementSource.OCR_DETECTED) {
                                "Optical stroke match · $resolvedWeight"
                            } else {
                                "Native descriptor match"
                            }
                        }
                        enriched = element.copy(
                            backgroundColorArgb = style.backgroundColorArgb,
                            textColorArgb = style.inkColorArgb,
                            fontWeightValue = resolvedWeight,
                            isBold = resolvedWeight >= 600 || element.isBold,
                            fontSizePt = resolvedFontSize,
                            styleAutoMatched = true,
                            detectedFontSizePt = resolvedFontSize,
                            detectedFontWeight = resolvedWeight,
                            detectedTextColorArgb = style.inkColorArgb,
                            detectedBgColorArgb = style.backgroundColorArgb,
                            detectedInkDensity = style.inkDensity,
                            detectedIsBold = resolvedWeight >= 600 || element.isBold,
                            detectedIsItalic = element.isItalic,
                            isCurrencyOrNumeric = isNumeric,
                            fontMatchReason = matchReason,
                        )
                    }
                }
            }
            _uiState.update {
                it.copy(
                    selectedTextElement = enriched,
                    selectedImageId = null,
                    showReplaceSheet = true,
                )
            }
        }
    }

    fun applyTextReplacement(updated: TextElement) {
        val state = _uiState.value
        val page = state.pages.getOrNull(updated.pageIndex) ?: return

        val existingAdded = page.addedTextElements.firstOrNull { it.id == updated.id }
        val command = if (updated.source == ElementSource.USER_ADDED && existingAdded == null) {
            EditCommand.AddTextCommand(updated.pageIndex, updated)
        } else {
            val previous = existingAdded
                ?: page.wordElements.firstOrNull { it.id == updated.id }
                ?: page.lineElements.firstOrNull { it.id == updated.id }
                ?: state.selectedTextElement
                ?: updated
            EditCommand.UpdateTextCommand(
                pageIndex = updated.pageIndex,
                previous = previous,
                updated = updated,
                granularity = if (updated.id == updated.lineGroupId &&
                    page.lineElements.any { it.id == updated.id }
                ) {
                    SelectionGranularity.LINE
                } else {
                    SelectionGranularity.WORD
                },
            )
        }

        executeCommand(command)
        _uiState.update {
            it.copy(
                selectedTextElement = updated,
                showReplaceSheet = false,
                snackbarMessage = "Edit applied to working copy.",
            )
        }
    }

    fun deleteTextElement(element: TextElement) {
        val state = _uiState.value
        val page = state.pages.getOrNull(element.pageIndex) ?: return
        val cmd = if (element.source == ElementSource.USER_ADDED) {
            EditCommand.DeleteAddedTextCommand(element.pageIndex, element)
        } else {
            EditCommand.UpdateTextCommand(
                pageIndex = element.pageIndex,
                previous = element,
                updated = element.copy(isDeleted = true, isModified = true),
                granularity = if (page.lineElements.any { it.id == element.id }) {
                    SelectionGranularity.LINE
                } else {
                    SelectionGranularity.WORD
                },
            )
        }
        executeCommand(cmd)
        _uiState.update {
            it.copy(
                selectedTextElement = null,
                showReplaceSheet = false,
                snackbarMessage = "Text region deleted.",
            )
        }
    }

    fun moveAddedText(elementId: String, deltaPdfX: Float, deltaPdfY: Float) {
        val state = _uiState.value
        val page = state.currentPage ?: return
        val el = page.addedTextElements.firstOrNull { it.id == elementId } ?: return
        val newLeft = (el.bounds.left + deltaPdfX).coerceIn(0f, (page.widthPt - el.bounds.width).coerceAtLeast(0f))
        val newTop = (el.bounds.top + deltaPdfY).coerceIn(0f, (page.heightPt - el.bounds.height).coerceAtLeast(0f))
        val moved = el.copy(
            bounds = PdfRect(newLeft, newTop, newLeft + el.bounds.width, newTop + el.bounds.height),
            isModified = true,
        )
        executeCommand(EditCommand.UpdateTextCommand(page.pageIndex, el, moved, SelectionGranularity.WORD))
        _uiState.update { it.copy(selectedTextElement = moved) }
    }

    fun resizeAddedText(elementId: String, deltaWidthPt: Float, deltaHeightPt: Float) {
        val state = _uiState.value
        val page = state.currentPage ?: return
        val el = page.addedTextElements.firstOrNull { it.id == elementId } ?: return
        val newW = (el.bounds.width + deltaWidthPt).coerceIn(48f, page.widthPt - el.bounds.left)
        val newH = (el.bounds.height + deltaHeightPt).coerceIn(18f, page.heightPt - el.bounds.top)
        val resized = el.copy(
            bounds = PdfRect(el.bounds.left, el.bounds.top, el.bounds.left + newW, el.bounds.top + newH),
            fontSizePt = (el.fontSizePt + deltaHeightPt * 0.25f).coerceIn(7f, 64f),
            isModified = true,
        )
        executeCommand(EditCommand.UpdateTextCommand(page.pageIndex, el, resized, SelectionGranularity.WORD))
        _uiState.update { it.copy(selectedTextElement = resized) }
    }

    fun insertImageFromUri(uri: Uri) {
        val page = _uiState.value.currentPage ?: return
        viewModelScope.launch {
            val copied = SafFileHelper.copyUriToWorkspace(appContext, uri).getOrElse { err ->
                _uiState.update { it.copy(snackbarMessage = err.localizedMessage ?: "Failed to import image.") }
                return@launch
            }
            val bmp = withContext(Dispatchers.IO) {
                imageToPdfEngine.decodeImageSafely(copied.cacheFile, maxDimensionPx = 1200)
            }
            if (bmp == null) {
                _uiState.update { it.copy(snackbarMessage = "Selected image could not be decoded.") }
                return@launch
            }
            val aspect = bmp.height.toFloat() / bmp.width.coerceAtLeast(1).toFloat()
            bmp.recycle()

            val targetW = (page.widthPt * 0.36f).coerceIn(80f, 240f)
            val targetH = (targetW * aspect).coerceIn(50f, page.heightPt * 0.45f)
            val left = (page.widthPt - targetW) / 2f
            val top = (page.heightPt - targetH) / 2f

            val imageEl = OverlayImageElement(
                pageIndex = page.pageIndex,
                imagePath = copied.cacheFile.absolutePath,
                bounds = PdfRect(left, top, left + targetW, top + targetH),
            )
            executeCommand(EditCommand.AddImageCommand(page.pageIndex, imageEl))
            _uiState.update {
                it.copy(
                    selectedImageId = imageEl.id,
                    activeTool = EditorTool.SELECT,
                    snackbarMessage = "Image added to page ${page.pageIndex + 1}.",
                )
            }
        }
    }

    fun removeSelectedImage() {
        val state = _uiState.value
        val page = state.currentPage ?: return
        val id = state.selectedImageId ?: return
        val img = page.imageElements.firstOrNull { it.id == id } ?: return
        executeCommand(EditCommand.RemoveImageCommand(page.pageIndex, img))
        _uiState.update { it.copy(selectedImageId = null) }
    }

    fun addFreehandStroke(points: List<StrokePoint>) {
        val state = _uiState.value
        val page = state.currentPage ?: return
        if (points.size < 2) return
        val stroke = FreehandStroke(
            id = UUID.randomUUID().toString(),
            pageIndex = page.pageIndex,
            points = points,
            colorArgb = state.drawColorArgb,
            strokeWidthPt = state.strokeWidthPt,
        )
        executeCommand(EditCommand.AddStrokeCommand(page.pageIndex, stroke))
    }

    private fun eraseAtPoint(page: PageModel, pdfX: Float, pdfY: Float) {
        // Check strokes first
        val hitStroke = page.strokes.lastOrNull { stroke ->
            stroke.points.any { p -> hypot(p.x - pdfX, p.y - pdfY) <= 14f }
        }
        if (hitStroke != null) {
            executeCommand(EditCommand.RemoveStrokeCommand(page.pageIndex, hitStroke))
            return
        }
        // Check annotations
        val hitMark = page.annotations.lastOrNull { it.bounds.contains(pdfX, pdfY, slop = 8f) }
        if (hitMark != null) {
            executeCommand(EditCommand.RemoveAnnotationCommand(page.pageIndex, hitMark))
            return
        }
        // Check added text
        val hitAdded = page.addedTextElements.lastOrNull { it.bounds.contains(pdfX, pdfY, slop = 8f) }
        if (hitAdded != null) {
            executeCommand(EditCommand.DeleteAddedTextCommand(page.pageIndex, hitAdded))
            return
        }
        // Check inserted image
        val hitImg = page.imageElements.lastOrNull { it.bounds.contains(pdfX, pdfY, slop = 8f) }
        if (hitImg != null) {
            executeCommand(EditCommand.RemoveImageCommand(page.pageIndex, hitImg))
        }
    }

    fun undo() {
        val cmd = undoStack.removeLastOrNull() ?: return
        val state = _uiState.value
        val updatedPages = state.pages.map { page ->
            if (page.pageIndex == cmd.pageIndex) cmd.revert(page) else page
        }
        redoStack.addLast(cmd)
        _uiState.update {
            it.copy(
                pages = updatedPages,
                undoCount = undoStack.size,
                redoCount = redoStack.size,
                selectedTextElement = null,
                snackbarMessage = "Undid: ${cmd.summary}",
            )
        }
    }

    fun redo() {
        val cmd = redoStack.removeLastOrNull() ?: return
        val state = _uiState.value
        val updatedPages = state.pages.map { page ->
            if (page.pageIndex == cmd.pageIndex) cmd.apply(page) else page
        }
        undoStack.addLast(cmd)
        _uiState.update {
            it.copy(
                pages = updatedPages,
                undoCount = undoStack.size,
                redoCount = redoStack.size,
                selectedTextElement = null,
                snackbarMessage = "Redid: ${cmd.summary}",
            )
        }
    }

    private fun executeCommand(cmd: EditCommand) {
        val state = _uiState.value
        val updatedPages = state.pages.map { page ->
            if (page.pageIndex == cmd.pageIndex) cmd.apply(page) else page
        }
        undoStack.addLast(cmd)
        redoStack.clear()
        _uiState.update {
            it.copy(
                pages = updatedPages,
                undoCount = undoStack.size,
                redoCount = 0,
            )
        }
        viewModelScope.launch {
            if (state.documentId > 0L) {
                repository.updateEditStats(state.documentId, undoStack.size, state.currentPageIndex)
                repository.logEdit(
                    documentId = state.documentId,
                    pageIndex = cmd.pageIndex,
                    actionType = cmd::class.simpleName ?: "EDIT",
                    summary = cmd.summary,
                    engineMode = cmd.engineMode,
                )
            }
        }
    }

    fun dismissReplaceSheet() {
        _uiState.update { it.copy(showReplaceSheet = false) }
    }

    fun clearSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    fun prepareExportSummary() {
        val state = _uiState.value
        val warnings = mutableListOf<ExportWarning>()

        val modifiedNative = state.pages.flatMap { it.wordElements + it.lineElements }
            .filter { it.isModified && !it.isDeleted && it.source == ElementSource.PDF_NATIVE }
        val substitutedFonts = modifiedNative
            .map { it.originalFontName }
            .filter { !FontRegistry.isExactFontAvailable(it) }
            .distinct()
        if (substitutedFonts.isNotEmpty()) {
            warnings.add(
                ExportWarning(
                    title = "Original font unavailable (${substitutedFonts.size})",
                    detail = "${substitutedFonts.take(3).joinToString(", ")} will be substituted with bundled Noto Sans fonts.",
                )
            )
        }

        val hasScannedEdits = state.pages.any { page ->
            page.classification == PageClassification.SCANNED_RASTER &&
                (page.wordElements.any { it.isModified || it.isDeleted } ||
                    page.lineElements.any { it.isModified || it.isDeleted })
        }
        if (hasScannedEdits) {
            warnings.add(
                ExportWarning(
                    title = "Visual patch layers active",
                    detail = "Scanned pages cannot be rewritten at the PDF operator level. Replaced text is covered with background-matched patch layers.",
                )
            )
        }

        val hasIndicEdits = state.pages.flatMap {
            it.wordElements.filter { e -> e.isModified } +
                it.lineElements.filter { e -> e.isModified } +
                it.addedTextElements
        }.any { elem ->
            elem.text.any { it.code in 0x0980..0x09FF || it.code in 0x0900..0x097F }
        }
        if (hasIndicEdits) {
            warnings.add(
                ExportWarning(
                    title = "Indic conjunct shaping enabled",
                    detail = "Bengali/Hindi text edits are shaped with HarfBuzz using bundled Noto Sans fonts so ligatures remain accurate in external PDF viewers.",
                )
            )
        }

        _uiState.update {
            it.copy(
                exportState = it.exportState.copy(
                    suggestedFileName = SafFileHelper.suggestExportFileName(it.documentName),
                    warnings = warnings,
                    exportedSuccessMessage = null,
                    errorMessage = null,
                )
            )
        }
    }

    fun exportToDestinationUri(destinationUri: Uri) {
        val state = _uiState.value
        val workingPath = state.workingPdfPath
        if (workingPath.isBlank()) return

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    exportState = it.exportState.copy(
                        isExporting = true,
                        errorMessage = null,
                        exportedSuccessMessage = null,
                    )
                )
            }
            val result = pdfEngine.exportEditedPdf(File(workingPath), state.pages)
            val exportRes = result.getOrElse { err ->
                _uiState.update {
                    it.copy(
                        exportState = it.exportState.copy(
                            isExporting = false,
                            errorMessage = err.localizedMessage ?: "Failed to generate edited PDF.",
                        )
                    )
                }
                return@launch
            }

            lastExportedFile = exportRes.outputFile
            val writeRes = SafFileHelper.copyFileToDestinationUri(appContext, exportRes.outputFile, destinationUri)
            writeRes.onSuccess { bytes ->
                _uiState.update {
                    it.copy(
                        exportState = it.exportState.copy(
                            isExporting = false,
                            warnings = exportRes.warnings,
                            lastExportSizeBytes = bytes,
                            exportedSuccessMessage = "Saved valid PDF (${SafFileHelper.formatFileSize(bytes)}). Original file was untouched.",
                        )
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        exportState = it.exportState.copy(
                            isExporting = false,
                            errorMessage = err.localizedMessage ?: "Could not write to the selected destination.",
                        )
                    )
                }
            }
        }
    }

    fun getLastExportedFile(): File? = lastExportedFile

    private fun resetWorkspace() {
        undoStack.clear()
        redoStack.clear()
        pageBitmapCache.evictAll()
        thumbnailCache.evictAll()
        lastExportedFile = null
    }

    override fun onCleared() {
        super.onCleared()
        pdfEngine.release()
        pageBitmapCache.evictAll()
        thumbnailCache.evictAll()
    }

    class Factory(
        private val appContext: Context,
        private val repository: DocumentRepository,
        private val pdfEngine: PdfContentEngine,
        private val ocrEngine: OcrEngine,
        private val ocrModelManager: OcrModelManager,
        private val docxEngine: DocxEngine,
        private val imageToPdfEngine: ImageToPdfEngine,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return EditorViewModel(
                appContext,
                repository,
                pdfEngine,
                ocrEngine,
                ocrModelManager,
                docxEngine,
                imageToPdfEngine,
            ) as T
        }
    }
}
