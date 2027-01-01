package com.example.presentation.editor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.core.ui.theme.CanvasBackdropDark
import com.example.core.ui.theme.CanvasBackdropLight
import com.example.core.util.ColorSampler
import com.example.core.util.FontRegistry
import com.example.domain.model.AnnotationKind
import com.example.domain.model.EditorTool
import com.example.domain.model.ElementSource
import com.example.domain.model.PageModel
import com.example.domain.model.PdfRect
import com.example.domain.model.SelectionGranularity
import com.example.domain.model.StrokePoint
import com.example.domain.model.TextAlignment
import com.example.domain.model.TextElement
import java.io.File
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private data class CrispTile(
    val pageIndex: Int,
    val rectPt: PdfRect,
    val bitmap: Bitmap,
)

/**
 * Interactive PDF & OCR Canvas with unified centroid-anchored pinch-to-zoom,
 * smooth panning, and exact inverse coordinate mapping so tapping/editing OCR
 * and native text works reliably at ANY zoom level (50%–450%).
 */
@Composable
fun EditorCanvas(
    page: PageModel,
    zoomScale: Float,
    isDarkTheme: Boolean,
    activeTool: EditorTool,
    granularity: SelectionGranularity,
    selectedTextId: String?,
    selectedImageId: String?,
    showOverlayBoxes: Boolean,
    drawColorArgb: Int,
    strokeWidthPt: Float,
    onLoadPageBitmap: suspend (Int) -> Bitmap?,
    onLoadCrispRegion: suspend (pageIndex: Int, regionPdfRect: PdfRect, outWidthPx: Int, outHeightPx: Int) -> Bitmap?,
    onZoomChange: (Float) -> Unit,
    onTapPdfPoint: (Float, Float) -> Unit,
    onCommitStroke: (List<StrokePoint>) -> Unit,
    onMoveAddedText: (String, Float, Float) -> Unit,
    onResizeAddedText: (String, Float, Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val density = LocalDensity.current

    var pageBitmap by remember(page.pageIndex) { mutableStateOf<Bitmap?>(null) }
    var crispTile by remember(page.pageIndex) { mutableStateOf<CrispTile?>(null) }
    val crispTilePaint = remember { Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG) }
    // Local gesture zoom mirrors external zoomScale smoothly without restarting pointerInput
    var localZoom by remember(page.pageIndex) { mutableFloatStateOf(zoomScale) }
    var panOffset by remember(page.pageIndex) { mutableStateOf(Offset.Zero) }
    var viewportSizePx by remember { mutableStateOf(IntSize.Zero) }
    val activeStrokePoints = remember { mutableStateListOf<StrokePoint>() }

    // Keep external toolbar +/-/reset buttons synchronized with local pinch zoom
    LaunchedEffect(zoomScale) {
        if (abs(zoomScale - localZoom) > 0.01f) {
            localZoom = zoomScale
            if (zoomScale <= 1.02f) {
                panOffset = Offset.Zero
            }
        }
    }

    // Cache decoded overlay image bitmaps
    val imageBitmaps = remember(page.imageElements) {
        buildMap<String, Bitmap> {
            page.imageElements.forEach { img ->
                val f = File(img.imagePath)
                if (f.exists()) {
                    BitmapFactory.decodeFile(f.absolutePath)?.let { put(img.id, it) }
                }
            }
        }
    }

    LaunchedEffect(page.pageIndex) {
        pageBitmap = onLoadPageBitmap(page.pageIndex)
    }

    // Always read fresh state inside long-lived gesture coroutine (critical right after OCR!)
    val currentPage by rememberUpdatedState(page)
    val currentTool by rememberUpdatedState(activeTool)
    val currentSelectedTextId by rememberUpdatedState(selectedTextId)
    val currentOnLoadCrispRegion by rememberUpdatedState(onLoadCrispRegion)
    val currentOnZoomChange by rememberUpdatedState(onZoomChange)
    val currentOnTapPdfPoint by rememberUpdatedState(onTapPdfPoint)
    val currentOnCommitStroke by rememberUpdatedState(onCommitStroke)
    val currentOnMoveAddedText by rememberUpdatedState(onMoveAddedText)
    val currentOnResizeAddedText by rememberUpdatedState(onResizeAddedText)

    val backdrop = if (isDarkTheme) CanvasBackdropDark else CanvasBackdropLight
    val nativeOutline = MaterialTheme.colorScheme.secondary
    val ocrOutline = MaterialTheme.colorScheme.tertiary
    val selectedOutline = MaterialTheme.colorScheme.primary
    val modifiedOutline = Color(0xFF0284C7)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(backdrop)
            .clipToBounds()
            .onSizeChanged { viewportSizePx = it },
        contentAlignment = Alignment.Center,
    ) {
        val horizontalPadPx = with(density) { 12.dp.toPx() }
        val verticalPadPx = with(density) { 14.dp.toPx() }

        val availW = (constraints.maxWidth.toFloat() - horizontalPadPx * 2f).coerceAtLeast(100f)
        val availH = (constraints.maxHeight.toFloat() - verticalPadPx * 2f).coerceAtLeast(100f)
        val pageAspect = (page.widthPt / page.heightPt.coerceAtLeast(1f)).coerceIn(0.4f, 2.5f)

        // Base fit-inside-viewport size at 1.0x zoom
        val fitWidthPx: Float
        val fitHeightPx: Float
        if (availW / availH <= pageAspect) {
            fitWidthPx = availW
            fitHeightPx = availW / pageAspect
        } else {
            fitHeightPx = availH
            fitWidthPx = availH * pageAspect
        }

        val pageWidthDp = with(density) { fitWidthPx.toDp() }
        val pageHeightDp = with(density) { fitHeightPx.toDp() }

        val currentFitW by rememberUpdatedState(fitWidthPx)
        val currentFitH by rememberUpdatedState(fitHeightPx)

        // Helper: exact inverse transform from viewport screen coordinates -> PDF point space
        fun viewportToPdfPoint(vpPos: Offset): Offset {
            val vpW = viewportSizePx.width.toFloat().coerceAtLeast(1f)
            val vpH = viewportSizePx.height.toFloat().coerceAtLeast(1f)
            val vpCenter = Offset(vpW / 2f, vpH / 2f)
            val z = localZoom.coerceAtLeast(0.5f)
            val unscaledCenterOffset = (vpPos - vpCenter - panOffset) / z
            val pageLocalX = unscaledCenterOffset.x + currentFitW / 2f
            val pageLocalY = unscaledCenterOffset.y + currentFitH / 2f
            val pdfX = (pageLocalX / currentFitW.coerceAtLeast(1f)) * currentPage.widthPt
            val pdfY = (pageLocalY / currentFitH.coerceAtLeast(1f)) * currentPage.heightPt
            return Offset(pdfX, pdfY)
        }

        fun clampPan(rawPan: Offset, z: Float): Offset {
            val vpW = viewportSizePx.width.toFloat().coerceAtLeast(1f)
            val vpH = viewportSizePx.height.toFloat().coerceAtLeast(1f)
            val scaledW = currentFitW * z
            val scaledH = currentFitH * z
            val maxX = max(0f, (scaledW - vpW) / 2f + 48f)
            val maxY = max(0f, (scaledH - vpH) / 2f + 64f)
            return Offset(
                x = rawPan.x.coerceIn(-maxX, maxX),
                y = rawPan.y.coerceIn(-maxY, maxY),
            )
        }

        // Debounced crisp vector tile re-rendering for the visible slice when zoomed in
        LaunchedEffect(page.pageIndex, localZoom, panOffset, viewportSizePx, fitWidthPx, fitHeightPx) {
            if (localZoom <= 1.15f || viewportSizePx.width <= 0 || viewportSizePx.height <= 0) {
                crispTile = null
                return@LaunchedEffect
            }
            delay(110L)

            val vpW = viewportSizePx.width.toFloat()
            val vpH = viewportSizePx.height.toFloat()
            val topLeftPdf = viewportToPdfPoint(Offset.Zero)
            val bottomRightPdf = viewportToPdfPoint(Offset(vpW, vpH))

            val padX = (bottomRightPdf.x - topLeftPdf.x).coerceAtLeast(10f) * 0.08f
            val padY = (bottomRightPdf.y - topLeftPdf.y).coerceAtLeast(10f) * 0.08f

            val left = (min(topLeftPdf.x, bottomRightPdf.x) - padX).coerceIn(0f, page.widthPt)
            val top = (min(topLeftPdf.y, bottomRightPdf.y) - padY).coerceIn(0f, page.heightPt)
            val right = (max(topLeftPdf.x, bottomRightPdf.x) + padX).coerceIn(0f, page.widthPt)
            val bottom = (max(topLeftPdf.y, bottomRightPdf.y) + padY).coerceIn(0f, page.heightPt)

            val region = PdfRect(left, top, right, bottom)
            if (region.width < 2f || region.height < 2f) {
                crispTile = null
                return@LaunchedEffect
            }

            // Preserve exact square pixel aspect ratio while matching physical screen pixels
            val screenPxPerPtX = (fitWidthPx * localZoom) / page.widthPt.coerceAtLeast(1f)
            val screenPxPerPtY = (fitHeightPx * localZoom) / page.heightPt.coerceAtLeast(1f)
            val rawW = region.width * screenPxPerPtX
            val rawH = region.height * screenPxPerPtY
            val fitCap = min(1f, min(1800f / rawW.coerceAtLeast(1f), 2200f / rawH.coerceAtLeast(1f)))
            val outW = (rawW * fitCap).roundToInt().coerceIn(64, 1800)
            val outH = (rawH * fitCap).roundToInt().coerceIn(64, 2200)

            val tileBmp = currentOnLoadCrispRegion(page.pageIndex, region, outW, outH)
            if (tileBmp != null) {
                // Swap reference without manual recycle so RenderThread cannot draw a recycled bitmap
                crispTile = CrispTile(
                    pageIndex = page.pageIndex,
                    rectPt = region,
                    bitmap = tileBmp,
                )
            }
        }

        val touchSlopPx = with(density) { 8.dp.toPx() }

        // Single unified gesture processor: never restarts on zoom/OCR changes!
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(page.pageIndex) {
                    awaitEachGesture {
                        val firstDown = awaitFirstDown(requireUnconsumed = false)
                        val downPos = firstDown.position
                        var movedBeyondSlop = false
                        var enteredMultiTouch = false
                        var lastSinglePos = downPos

                        // Check if user grabbed an added text box or its resize corner
                        var draggingAddedId: String? = null
                        var resizingAddedId: String? = null
                        var addedDragAccumPdf = Offset.Zero

                        val startPdf = viewportToPdfPoint(downPos)
                        if (currentTool != EditorTool.DRAW) {
                            val selectedAdded = currentPage.addedTextElements.firstOrNull {
                                it.id == currentSelectedTextId && !it.isDeleted
                            }
                            if (selectedAdded != null) {
                                val cornerTolerance = 18f / localZoom.coerceAtLeast(0.6f)
                                val nearCorner = abs(startPdf.x - selectedAdded.bounds.right) < cornerTolerance &&
                                    abs(startPdf.y - selectedAdded.bounds.bottom) < cornerTolerance
                                if (nearCorner) {
                                    resizingAddedId = selectedAdded.id
                                } else if (selectedAdded.bounds.contains(startPdf.x, startPdf.y, slop = 6f)) {
                                    draggingAddedId = selectedAdded.id
                                }
                            }
                        } else {
                            activeStrokePoints.clear()
                            activeStrokePoints.add(StrokePoint(startPdf.x, startPdf.y))
                        }

                        var committedStroke = false

                        while (true) {
                            val event = awaitPointerEvent()
                            val pressedChanges = event.changes.filter { it.pressed }

                            if (pressedChanges.isEmpty()) {
                                // All fingers lifted
                                if (!enteredMultiTouch && !movedBeyondSlop) {
                                    // Crisp tap at exact zoomed/panned PDF coordinate!
                                    activeStrokePoints.clear()
                                    val tapPdf = viewportToPdfPoint(downPos)
                                    val p = currentPage
                                    if (tapPdf.x in -12f..(p.widthPt + 12f) &&
                                        tapPdf.y in -12f..(p.heightPt + 12f)
                                    ) {
                                        currentOnTapPdfPoint(
                                            tapPdf.x.coerceIn(0f, p.widthPt),
                                            tapPdf.y.coerceIn(0f, p.heightPt),
                                        )
                                    }
                                } else if (!enteredMultiTouch) {
                                    if (committedStroke && activeStrokePoints.size >= 2) {
                                        currentOnCommitStroke(activeStrokePoints.toList())
                                        activeStrokePoints.clear()
                                    } else {
                                        draggingAddedId?.let { id ->
                                            currentOnMoveAddedText(id, addedDragAccumPdf.x, addedDragAccumPdf.y)
                                        }
                                        resizingAddedId?.let { id ->
                                            currentOnResizeAddedText(id, addedDragAccumPdf.x, addedDragAccumPdf.y)
                                        }
                                    }
                                }
                                activeStrokePoints.clear()
                                break
                            }

                            if (pressedChanges.size >= 2) {
                                // Two-finger smooth pinch-to-zoom & pan around finger centroid!
                                if (!enteredMultiTouch) {
                                    enteredMultiTouch = true
                                    activeStrokePoints.clear()
                                    draggingAddedId = null
                                    resizingAddedId = null
                                    movedBeyondSlop = true
                                }
                                val zoomChange = event.calculateZoom()
                                val panChange = event.calculatePan()
                                val centroid = event.calculateCentroid(useCurrent = true)

                                val oldZoom = localZoom
                                val newZoom = (oldZoom * zoomChange).coerceIn(0.5f, 4.5f)
                                val vpW = viewportSizePx.width.toFloat().coerceAtLeast(1f)
                                val vpH = viewportSizePx.height.toFloat().coerceAtLeast(1f)
                                val vpCenter = Offset(vpW / 2f, vpH / 2f)

                                // Keep the exact document pixel between the two fingers anchored smoothly
                                val zoomRatio = newZoom / oldZoom
                                val centroidRel = centroid - vpCenter
                                val anchoredPan = (panOffset - centroidRel) * zoomRatio + centroidRel + panChange
                                val clamped = clampPan(anchoredPan, newZoom)

                                localZoom = newZoom
                                panOffset = clamped
                                if (abs(zoomChange - 1f) > 0.002f) {
                                    currentOnZoomChange(newZoom)
                                }
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            } else if (!enteredMultiTouch) {
                                // Single finger gesture
                                val change = pressedChanges.first()
                                val delta = change.position - lastSinglePos
                                lastSinglePos = change.position

                                if (!movedBeyondSlop && (change.position - downPos).getDistance() > touchSlopPx) {
                                    movedBeyondSlop = true
                                }

                                if (movedBeyondSlop) {
                                    if (currentTool == EditorTool.DRAW) {
                                        committedStroke = true
                                        val pt = viewportToPdfPoint(change.position)
                                        val p = currentPage
                                        activeStrokePoints.add(
                                            StrokePoint(
                                                pt.x.coerceIn(0f, p.widthPt),
                                                pt.y.coerceIn(0f, p.heightPt),
                                            )
                                        )
                                        change.consume()
                                    } else if (draggingAddedId != null || resizingAddedId != null) {
                                        val z = localZoom.coerceAtLeast(0.5f)
                                        addedDragAccumPdf += Offset(
                                            x = (delta.x / z) / currentFitW.coerceAtLeast(1f) * currentPage.widthPt,
                                            y = (delta.y / z) / currentFitH.coerceAtLeast(1f) * currentPage.heightPt,
                                        )
                                        change.consume()
                                    } else {
                                        // Smooth single-finger pan when zoomed in (or slightly zoomed)
                                        val nextPan = clampPan(panOffset + delta, localZoom)
                                        if (nextPan != panOffset) {
                                            panOffset = nextPan
                                            change.consume()
                                        }
                                    }
                                }
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                color = Color.White,
                shape = RoundedCornerShape(4.dp),
                modifier = Modifier
                    .size(width = pageWidthDp, height = pageHeightDp)
                    .graphicsLayer {
                        transformOrigin = TransformOrigin.Center
                        scaleX = localZoom
                        scaleY = localZoom
                        translationX = panOffset.x
                        translationY = panOffset.y
                    }
                    .shadow(elevation = 4.dp, shape = RoundedCornerShape(4.dp)),
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    val bmp = pageBitmap
                    if (bmp == null) {
                        CircularProgressIndicator(
                            modifier = Modifier
                                .size(28.dp)
                                .align(Alignment.Center),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val sx = size.width / page.widthPt.coerceAtLeast(1f)
                            val sy = size.height / page.heightPt.coerceAtLeast(1f)

                            // 1. Base rendered PDF page bitmap (high quality filtering)
                            drawImage(
                                image = bmp.asImageBitmap(),
                                dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                                filterQuality = FilterQuality.High,
                            )

                            // 1b. Crisp vector tile overlay for the zoomed visible region (exact sub-pixel align)
                            val activeTile = crispTile
                            if (activeTile != null &&
                                activeTile.pageIndex == page.pageIndex &&
                                !activeTile.bitmap.isRecycled
                            ) {
                                drawIntoCanvas { canvas ->
                                    canvas.nativeCanvas.drawBitmap(
                                        activeTile.bitmap,
                                        null,
                                        android.graphics.RectF(
                                            activeTile.rectPt.left * sx,
                                            activeTile.rectPt.top * sy,
                                            activeTile.rectPt.right * sx,
                                            activeTile.rectPt.bottom * sy,
                                        ),
                                        crispTilePaint,
                                    )
                                }
                            }

                            // 2. Highlights beneath edited text patches
                            page.annotations.filter { it.kind == AnnotationKind.HIGHLIGHT }.forEach { mark ->
                                drawRect(
                                    color = Color(mark.colorArgb).copy(alpha = 0.36f),
                                    topLeft = Offset(mark.bounds.left * sx, mark.bounds.top * sy),
                                    size = Size(mark.bounds.width * sx, mark.bounds.height * sy),
                                )
                            }

                            // 3. Modified & deleted native/OCR text patches (lines first, then words)
                            val editedLines = page.lineElements.filter { it.isModified || it.isDeleted }
                            val editedLineIds = editedLines.map { it.id }.toSet()
                            val editedWords = page.wordElements.filter {
                                (it.isModified || it.isDeleted) && it.lineGroupId !in editedLineIds
                            }
                            (editedLines + editedWords).forEach { elem ->
                                val padX = 1.2f * sx
                                val padY = 1.2f * sy
                                drawRect(
                                    color = Color(elem.backgroundColorArgb),
                                    topLeft = Offset(
                                        (elem.originalBounds.left * sx - padX).coerceAtLeast(0f),
                                        (elem.originalBounds.top * sy - padY).coerceAtLeast(0f),
                                    ),
                                    size = Size(
                                        elem.originalBounds.width * sx + padX * 2f,
                                        elem.originalBounds.height * sy + padY * 2f,
                                    ),
                                )
                                if (!elem.isDeleted && elem.text.isNotEmpty()) {
                                    drawShapedTextOverlay(context, elem, sx, sy)
                                }
                            }

                            // 4. Added user text elements
                            page.addedTextElements.filterNot { it.isDeleted }.forEach { elem ->
                                if (android.graphics.Color.alpha(elem.backgroundColorArgb) > 0 &&
                                    elem.backgroundColorArgb != android.graphics.Color.WHITE
                                ) {
                                    drawRect(
                                        color = Color(elem.backgroundColorArgb),
                                        topLeft = Offset(elem.bounds.left * sx, elem.bounds.top * sy),
                                        size = Size(elem.bounds.width * sx, elem.bounds.height * sy),
                                    )
                                }
                                drawShapedTextOverlay(context, elem, sx, sy)
                            }

                            // 5. Underline & Strikethrough annotations
                            page.annotations.filter { it.kind != AnnotationKind.HIGHLIGHT }.forEach { mark ->
                                val y = if (mark.kind == AnnotationKind.UNDERLINE) {
                                    mark.bounds.bottom * sy
                                } else {
                                    mark.bounds.centerY * sy
                                }
                                drawLine(
                                    color = Color(mark.colorArgb),
                                    start = Offset(mark.bounds.left * sx, y),
                                    end = Offset(mark.bounds.right * sx, y),
                                    strokeWidth = 1.5f * sx,
                                )
                            }

                            // 6. Inserted overlay images
                            page.imageElements.forEach { img ->
                                val imgBmp = imageBitmaps[img.id]
                                if (imgBmp != null) {
                                    drawImage(
                                        image = imgBmp.asImageBitmap(),
                                        dstOffset = IntOffset(
                                            (img.bounds.left * sx).roundToInt(),
                                            (img.bounds.top * sy).roundToInt(),
                                        ),
                                        dstSize = IntSize(
                                            (img.bounds.width * sx).roundToInt().coerceAtLeast(1),
                                            (img.bounds.height * sy).roundToInt().coerceAtLeast(1),
                                        ),
                                    )
                                }
                                if (img.id == selectedImageId) {
                                    drawRect(
                                        color = selectedOutline,
                                        topLeft = Offset(img.bounds.left * sx, img.bounds.top * sy),
                                        size = Size(img.bounds.width * sx, img.bounds.height * sy),
                                        style = Stroke(width = (2.dp.toPx() / localZoom.coerceAtLeast(1f))),
                                    )
                                }
                            }

                            // 7. Committed freehand strokes + active stroke
                            page.strokes.forEach { stroke ->
                                drawStrokePath(stroke.points, Color(stroke.colorArgb), stroke.strokeWidthPt * sx, sx, sy)
                            }
                            if (activeStrokePoints.size >= 2) {
                                drawStrokePath(
                                    activeStrokePoints,
                                    Color(drawColorArgb),
                                    strokeWidthPt * sx,
                                    sx,
                                    sy,
                                )
                            }

                            // 8. Bounding-box selection overlays scaled cleanly so lines stay crisp when zoomed
                            if (showOverlayBoxes) {
                                val invZ = 1f / localZoom.coerceIn(0.6f, 3.5f)
                                val dashEffect = PathEffect.dashPathEffect(floatArrayOf(6f * invZ, 4f * invZ), 0f)
                                val candidates = page.selectableElements(granularity).filterNot { it.isDeleted }
                                candidates.forEach { elem ->
                                    val isSelected = elem.id == selectedTextId
                                    val color = when {
                                        isSelected -> selectedOutline
                                        elem.isModified -> modifiedOutline
                                        elem.source == ElementSource.OCR_DETECTED -> ocrOutline
                                        elem.source == ElementSource.USER_ADDED -> selectedOutline
                                        else -> nativeOutline
                                    }
                                    val alpha = if (isSelected) 0.95f else if (elem.isModified) 0.65f else 0.16f
                                    drawRect(
                                        color = color.copy(alpha = alpha),
                                        topLeft = Offset(elem.bounds.left * sx, elem.bounds.top * sy),
                                        size = Size(elem.bounds.width * sx, elem.bounds.height * sy),
                                        style = Stroke(
                                            width = (if (isSelected) 1.8.dp.toPx() else 0.9.dp.toPx()) * invZ,
                                            pathEffect = if (isSelected) null else dashEffect,
                                        ),
                                    )
                                    if (isSelected && elem.source == ElementSource.USER_ADDED) {
                                        drawCircle(
                                            color = selectedOutline,
                                            radius = 5.dp.toPx() * invZ,
                                            center = Offset(elem.bounds.right * sx, elem.bounds.bottom * sy),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun DrawScope.drawStrokePath(
    points: List<StrokePoint>,
    color: Color,
    strokeWidthPx: Float,
    sx: Float,
    sy: Float,
) {
    if (points.size < 2) return
    val path = Path().apply {
        moveTo(points.first().x * sx, points.first().y * sy)
        for (i in 1 until points.size) {
            lineTo(points[i].x * sx, points[i].y * sy)
        }
    }
    drawPath(
        path = path,
        color = color,
        style = Stroke(
            width = strokeWidthPx.coerceAtLeast(2f),
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        ),
    )
}

private fun DrawScope.drawShapedTextOverlay(
    context: android.content.Context,
    elem: TextElement,
    sx: Float,
    sy: Float,
) {
    drawIntoCanvas { canvas ->
        val nativeCanvas = canvas.nativeCanvas
        val textSizePx = (elem.fontSizePt * sy).coerceAtLeast(6f)
        val strokeBoost = ColorSampler.strokeWidthForWeight(
            fontWeight = elem.fontWeightValue,
            textSizePx = textSizePx,
        )
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.rgb(
                android.graphics.Color.red(elem.textColorArgb),
                android.graphics.Color.green(elem.textColorArgb),
                android.graphics.Color.blue(elem.textColorArgb),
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
        val measuredLinePx = paint.measureText(elem.text.substringBefore('\n'))
        val boxWidthPx = max(
            max(24, (elem.bounds.width * sx * 1.1f).toInt()),
            (measuredLinePx + 8f).toInt(),
        )
        val align = when (elem.alignment) {
            TextAlignment.LEFT -> Layout.Alignment.ALIGN_NORMAL
            TextAlignment.CENTER -> Layout.Alignment.ALIGN_CENTER
            TextAlignment.RIGHT -> Layout.Alignment.ALIGN_OPPOSITE
        }
        val layout = StaticLayout.Builder.obtain(
            elem.text,
            0,
            elem.text.length,
            paint,
            boxWidthPx,
        ).setAlignment(align).setIncludePad(false).build()

        // Lock exact glyph baseline vertically to original extracted/OCR baselineYPt
        val firstBaselinePx = layout.getLineBaseline(0).toFloat()
        val drawTopPx = elem.baselineYPt * sy - firstBaselinePx
        val drawLeftPx = when (elem.alignment) {
            TextAlignment.RIGHT -> elem.bounds.right * sx - boxWidthPx
            TextAlignment.CENTER -> elem.bounds.centerX * sx - boxWidthPx / 2f
            TextAlignment.LEFT -> elem.bounds.left * sx
        }

        nativeCanvas.save()
        if (abs(elem.rotationDeg) > 0.1f) {
            nativeCanvas.rotate(
                elem.rotationDeg,
                elem.bounds.centerX * sx,
                elem.bounds.centerY * sy,
            )
        }
        nativeCanvas.translate(drawLeftPx, drawTopPx)
        layout.draw(nativeCanvas)
        nativeCanvas.restore()
    }
}
