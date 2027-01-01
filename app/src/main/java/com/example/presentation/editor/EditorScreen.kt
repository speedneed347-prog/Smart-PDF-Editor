package com.example.presentation.editor

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.domain.model.EditorTool
import com.example.domain.model.LoadStatus
import com.example.domain.model.OcrLanguage
import com.example.domain.model.PageClassification
import com.example.presentation.components.EditingToolbar
import com.example.presentation.components.PasswordDialog
import com.example.presentation.components.SmartReplaceSheet
import com.example.presentation.components.ThumbnailDrawer

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(
    viewModel: EditorViewModel,
    darkModeOverride: Boolean?,
    onNavigateBack: () -> Unit,
    onNavigateExport: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val isDark = darkModeOverride ?: isSystemInDarkTheme()
    var showOcrMenu by remember { mutableStateOf(false) }

    BackHandler(onBack = onNavigateBack)

    val pickOverlayImageLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            viewModel.insertImageFromUri(uri)
        }
    }

    val importTrainedDataLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importBengaliTrainedData(uri)
        }
    }

    LaunchedEffect(state.snackbarMessage) {
        state.snackbarMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearSnackbar()
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Column {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ),
                    navigationIcon = {
                        IconButton(
                            onClick = onNavigateBack,
                            modifier = Modifier.testTag("editor_back_button"),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                                contentDescription = stringResource(R.string.cd_back),
                            )
                        }
                    },
                    title = {
                        Column {
                            Text(
                                text = state.documentName.ifBlank { "Document" },
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val page = state.currentPage
                            if (page != null) {
                                val isNative = page.classification == PageClassification.NATIVE_TEXT
                                Surface(
                                    color = if (isNative) {
                                        MaterialTheme.colorScheme.secondaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.tertiaryContainer
                                    },
                                    shape = RoundedCornerShape(4.dp),
                                    modifier = Modifier.padding(top = 2.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Layers,
                                            contentDescription = null,
                                            tint = if (isNative) {
                                                MaterialTheme.colorScheme.onSecondaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.onTertiaryContainer
                                            },
                                            modifier = Modifier.size(11.dp),
                                        )
                                        Spacer(modifier = Modifier.width(3.dp))
                                        Text(
                                            text = page.classification.label,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (isNative) {
                                                MaterialTheme.colorScheme.onSecondaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.onTertiaryContainer
                                            },
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                    },
                    actions = {
                        if (state.loadStatus == LoadStatus.Ready) {
                            IconButton(
                                onClick = { viewModel.undo() },
                                enabled = state.canUndo,
                                modifier = Modifier.testTag("editor_undo_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.Undo,
                                    contentDescription = stringResource(R.string.cd_undo),
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            IconButton(
                                onClick = { viewModel.redo() },
                                enabled = state.canRedo,
                                modifier = Modifier.testTag("editor_redo_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.Redo,
                                    contentDescription = stringResource(R.string.cd_redo),
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            Box {
                                IconButton(
                                    onClick = { showOcrMenu = true },
                                    modifier = Modifier.testTag("editor_ocr_menu_button"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.DocumentScanner,
                                        contentDescription = "Run offline OCR",
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                                DropdownMenu(
                                    expanded = showOcrMenu,
                                    onDismissRequest = { showOcrMenu = false },
                                ) {
                                    OcrLanguage.entries.forEach { lang ->
                                        val isBenMissing = lang == OcrLanguage.BENGALI && !state.isBengaliModelInstalled
                                        DropdownMenuItem(
                                            text = {
                                                Column {
                                                    Text(
                                                        text = "OCR: ${lang.label}",
                                                        style = MaterialTheme.typography.labelLarge,
                                                    )
                                                    Text(
                                                        text = if (isBenMissing) {
                                                            "Auto-download official model (~836 KB)"
                                                        } else {
                                                            lang.scriptLabel
                                                        },
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                            },
                                            onClick = {
                                                showOcrMenu = false
                                                if (isBenMissing) {
                                                    viewModel.downloadBengaliModelAndNotify()
                                                } else {
                                                    viewModel.runOcrOnCurrentPage(lang)
                                                }
                                            },
                                        )
                                    }
                                    if (!state.isBengaliModelInstalled) {
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    text = "Import ben.traineddata (Offline)",
                                                    style = MaterialTheme.typography.labelLarge,
                                                )
                                            },
                                            onClick = {
                                                showOcrMenu = false
                                                importTrainedDataLauncher.launch(arrayOf("*/*"))
                                            },
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = if (state.showTextOverlayBoxes) "Hide text boxes" else "Show text boxes",
                                                style = MaterialTheme.typography.labelLarge,
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = if (state.showTextOverlayBoxes) {
                                                    Icons.Outlined.VisibilityOff
                                                } else {
                                                    Icons.Outlined.Visibility
                                                },
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        },
                                        onClick = {
                                            showOcrMenu = false
                                            viewModel.toggleOverlayBoxes()
                                        },
                                    )
                                }
                            }
                            IconButton(
                                onClick = { viewModel.toggleThumbnailDrawer() },
                                modifier = Modifier.testTag("editor_thumbnails_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.GridView,
                                    contentDescription = stringResource(R.string.cd_thumbnails),
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            IconButton(
                                onClick = {
                                    viewModel.prepareExportSummary()
                                    onNavigateExport()
                                },
                                modifier = Modifier.testTag("editor_export_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.FileUpload,
                                    contentDescription = stringResource(R.string.cd_export),
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(21.dp),
                                )
                            }
                        }
                    },
                )
                HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
                if (state.isOcrRunning) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        },
        bottomBar = {
            if (state.loadStatus == LoadStatus.Ready) {
                EditingToolbar(
                    activeTool = state.activeTool,
                    granularity = state.granularity,
                    currentPageIndex = state.currentPageIndex,
                    pageCount = state.pageCount,
                    zoomScale = state.zoomScale,
                    onSelectTool = { tool ->
                        if (tool == EditorTool.ADD_IMAGE) {
                            pickOverlayImageLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        } else {
                            viewModel.selectTool(tool)
                        }
                    },
                    onToggleGranularity = { viewModel.toggleGranularity() },
                    onPrevPage = { viewModel.setPageIndex(state.currentPageIndex - 1) },
                    onNextPage = { viewModel.setPageIndex(state.currentPageIndex + 1) },
                    onZoomOut = { viewModel.zoomOut() },
                    onZoomIn = { viewModel.zoomIn() },
                    onResetZoom = { viewModel.resetZoom() },
                )
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            when (val status = state.loadStatus) {
                LoadStatus.Idle, is LoadStatus.Loading -> {
                    val message = (status as? LoadStatus.Loading)?.message ?: "Opening document…"
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        CircularProgressIndicator(strokeWidth = 2.5.dp)
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                is LoadStatus.Error -> {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(24.dp),
                    ) {
                        Column(
                            modifier = Modifier.padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.ErrorOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(36.dp),
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = "Cannot Open Document",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = status.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            Button(
                                onClick = onNavigateBack,
                                shape = RoundedCornerShape(8.dp),
                            ) {
                                Text("Back to Home")
                            }
                        }
                    }
                }
                is LoadStatus.PasswordRequired -> {
                    PasswordDialog(
                        fileName = status.fileName,
                        errorMessage = status.errorMessage,
                        onSubmitPassword = { pwd -> viewModel.submitPdfPassword(pwd) },
                        onDismiss = onNavigateBack,
                    )
                }
                LoadStatus.Ready -> {
                    Column(modifier = Modifier.fillMaxSize()) {
                        // Honest context banner for scanned raster pages / OCR status
                        val currentPage = state.currentPage
                        val bannerText = state.statusBannerMessage
                        if (bannerText != null && currentPage != null) {
                            Surface(
                                color = if (currentPage.classification == PageClassification.SCANNED_RASTER) {
                                    MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.72f)
                                } else {
                                    MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f)
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = bannerText,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (currentPage.classification == PageClassification.SCANNED_RASTER) {
                                            MaterialTheme.colorScheme.onTertiaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.onSecondaryContainer
                                        },
                                        modifier = Modifier.weight(1f),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (currentPage.classification == PageClassification.SCANNED_RASTER && !state.isOcrRunning) {
                                        TextButton(
                                            onClick = { showOcrMenu = true },
                                            modifier = Modifier.testTag("banner_run_ocr_button"),
                                        ) {
                                            Text("Run OCR")
                                        }
                                    }
                                }
                            }
                            HorizontalDivider(
                                thickness = 1.dp,
                                color = MaterialTheme.colorScheme.outlineVariant,
                            )
                        }

                        // Collapsible page thumbnail strip
                        AnimatedVisibility(visible = state.showThumbnailDrawer) {
                            ThumbnailDrawer(
                                pages = state.pages,
                                currentPageIndex = state.currentPageIndex,
                                onLoadThumbnail = { idx -> viewModel.loadThumbnailBitmap(idx) },
                                onSelectPage = { idx -> viewModel.setPageIndex(idx) },
                            )
                        }

                        // Main interactive PDF workspace canvas
                        if (currentPage != null) {
                            EditorCanvas(
                                page = currentPage,
                                zoomScale = state.zoomScale,
                                isDarkTheme = isDark,
                                activeTool = state.activeTool,
                                granularity = state.granularity,
                                selectedTextId = state.selectedTextElement?.id,
                                selectedImageId = state.selectedImageId,
                                showOverlayBoxes = state.showTextOverlayBoxes,
                                drawColorArgb = state.drawColorArgb,
                                strokeWidthPt = state.strokeWidthPt,
                                onLoadPageBitmap = { idx -> viewModel.loadPageBitmap(idx) },
                                onLoadCrispRegion = { idx, rect, w, h ->
                                    viewModel.loadPageRegionBitmap(idx, rect, w, h)
                                },
                                onZoomChange = { viewModel.setZoom(it) },
                                onTapPdfPoint = { x, y -> viewModel.onCanvasTap(x, y) },
                                onCommitStroke = { pts -> viewModel.addFreehandStroke(pts) },
                                onMoveAddedText = { id, dx, dy -> viewModel.moveAddedText(id, dx, dy) },
                                onResizeAddedText = { id, dw, dh -> viewModel.resizeAddedText(id, dw, dh) },
                                modifier = Modifier.weight(1f),
                            )
                        } else {
                            OutlinedButton(
                                onClick = onNavigateBack,
                                modifier = Modifier.align(Alignment.CenterHorizontally),
                            ) {
                                Text("Return Home")
                            }
                        }
                    }
                }
            }
        }
    }

    val sheetElement = state.selectedTextElement
    if (state.showReplaceSheet && sheetElement != null) {
        val currentPage = state.currentPage
        val pageWords = currentPage?.wordElements.orEmpty()
        val availWidthPt = if (currentPage != null && sheetElement.source != com.example.domain.model.ElementSource.USER_ADDED) {
            com.example.domain.engine.TypographyEngine.computeAvailableWidthPt(
                element = sheetElement,
                samePageWords = pageWords,
                pageWidthPt = currentPage.widthPt,
            )
        } else {
            sheetElement.bounds.width
        }
        SmartReplaceSheet(
            element = sheetElement,
            availableWidthPt = availWidthPt,
            sameLineNeighbors = pageWords,
            onDismiss = { viewModel.dismissReplaceSheet() },
            onApply = { updated -> viewModel.applyTextReplacement(updated) },
            onDelete = { el -> viewModel.deleteTextElement(el) },
        )
    }
}
