package com.example.presentation.editor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.core.ui.theme.CanvasBackdropDark
import com.example.core.ui.theme.CanvasBackdropLight
import com.example.core.util.FontRegistry
import com.example.domain.model.AnnotationKind
import com.example.domain.model.EditorTool
import com.example.domain.model.ElementSource
import com.example.domain.model.PageModel
import com.example.domain.model.SelectionGranularity
import com.example.domain.model.StrokePoint
import com.example.domain.model.TextAlignment
import com.example.domain.model.TextElement
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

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
    onZoomChange: (Float) -> Unit,
    onTapPdfPoint: (Float, Float) -> Unit,
    onCommitStroke: (List<StrokePoint>) -> Unit,
    onMoveAddedText: (String, Float, Float) -> Unit,
    onResizeAddedText: (String, Float, Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var pageBitmap by remember(page.pageIndex) { mutableStateOf<Bitmap?>(null) }
    var panOffset by remember(page.pageIndex, zoomScale <= 1.02f) { mutableStateOf(Offset.Zero) }
    var canvasSizePx by remember { mutableStateOf(IntSize.Zero) }
    val activeStrokePoints = remember { mutableStateListOf<StrokePoint>() }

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

    val backdrop = if (isDarkTheme) CanvasBackdropDark else CanvasBackdropLight
    val nativeOutline = MaterialTheme.colorScheme.secondary
    val ocrOutline = MaterialTheme.colorScheme.tertiary
    val selectedOutline = MaterialTheme.colorScheme.primary
    val modifiedOutline = Color(0xFF0284C7)

    val aspectRatio = (page.widthPt / page.heightPt.coerceAtLeast(1f)).coerceIn(0.45f, 2.2f)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(backdrop)
            .pointerInput(activeTool, zoomScale) {
                if (activeTool != EditorTool.DRAW) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val nextZoom = (zoomScale * zoom).coerceIn(0.6f, 3.5f)
                        if (abs(zoom - 1f) > 0.005f) {
                            onZoomChange(nextZoom)
                        }
                        if (nextZoom > 1.02f) {
                            val maxPanX = (canvasSizePx.width * (nextZoom - 1f)) * 0.6f
                            val maxPanY = (canvasSizePx.height * (nextZoom - 1f)) * 0.6f
                            panOffset = Offset(
                                x = (panOffset.x + pan.x).coerceIn(-maxPanX, maxPanX),
                                y = (panOffset.y + pan.y).coerceIn(-maxPanY, maxPanY),
                            )
                        } else {
                            panOffset = Offset.Zero
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState(), enabled = activeTool != EditorTool.DRAW && zoomScale <= 1.15f)
                .padding(horizontal = 12.dp, vertical = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                color = Color.White,
                shape = RoundedCornerShape(4.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(aspectRatio)
                    .shadow(elevation = 4.dp, shape = RoundedCornerShape(4.dp))
                    .graphicsLayer {
                        scaleX = zoomScale
                        scaleY = zoomScale
                        translationX = panOffset.x
                        translationY = panOffset.y
                    }
                    .onSizeChanged { canvasSizePx = it },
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
                        val drawModifier = when (activeTool) {
                            EditorTool.DRAW -> Modifier.pointerInput(page.pageIndex, canvasSizePx) {
                                detectDragGestures(
                                    onDragStart = { start ->
                                        activeStrokePoints.clear()
                                        val s = pdfScale(canvasSizePx, page)
                                        if (s.first > 0f && s.second > 0f) {
                                            activeStrokePoints.add(StrokePoint(start.x / s.first, start.y / s.second))
                                        }
                                    },
                                    onDrag = { change, _ ->
                                        change.consume()
                                        val s = pdfScale(canvasSizePx, page)
                                        if (s.first > 0f && s.second > 0f) {
                                            activeStrokePoints.add(
                                                StrokePoint(change.position.x / s.first, change.position.y / s.second)
                                            )
                                        }
                                    },
                                    onDragEnd = {
                                        if (activeStrokePoints.size >= 2) {
                                            onCommitStroke(activeStrokePoints.toList())
                                        }
                                        activeStrokePoints.clear()
                                    },
                                    onDragCancel = { activeStrokePoints.clear() },
                                )
                            }
                            else -> Modifier
                                .pointerInput(page.pageIndex, activeTool, granularity, canvasSizePx) {
                                    detectTapGestures { offset ->
                                        val s = pdfScale(canvasSizePx, page)
                                        if (s.first > 0f && s.second > 0f) {
                                            onTapPdfPoint(offset.x / s.first, offset.y / s.second)
                                        }
                                    }
                                }
                                .pointerInput(page.pageIndex, selectedTextId, activeTool, canvasSizePx) {
                                    var draggingAddedId: String? = null
                                    var resizingAddedId: String? = null
                                    var accumX = 0f
                                    var accumY = 0f
                                    detectDragGestures(
                                        onDragStart = { start ->
                                            val s = pdfScale(canvasSizePx, page)
                                            if (s.first <= 0f || s.second <= 0f) return@detectDragGestures
                                            val px = start.x / s.first
                                            val py = start.y / s.second
                                            val selectedAdded = page.addedTextElements.firstOrNull {
                                                it.id == selectedTextId && !it.isDeleted
                                            }
                                            if (selectedAdded != null) {
                                                val nearCorner = abs(px - selectedAdded.bounds.right) < 16f &&
                                                    abs(py - selectedAdded.bounds.bottom) < 16f
                                                if (nearCorner) {
                                                    resizingAddedId = selectedAdded.id
                                                } else if (selectedAdded.bounds.contains(px, py, slop = 6f)) {
                                                    draggingAddedId = selectedAdded.id
                                                }
                                            }
                                            accumX = 0f
                                            accumY = 0f
                                        },
                                        onDrag = { change, dragAmount ->
                                            if (draggingAddedId != null || resizingAddedId != null) {
                                                change.consume()
                                                accumX += dragAmount.x
                                                accumY += dragAmount.y
                                            }
                                        },
                                        onDragEnd = {
                                            val s = pdfScale(canvasSizePx, page)
                                            if (s.first > 0f && s.second > 0f) {
                                                draggingAddedId?.let { id ->
                                                    onMoveAddedText(id, accumX / s.first, accumY / s.second)
                                                }
                                                resizingAddedId?.let { id ->
                                                    onResizeAddedText(id, accumX / s.first, accumY / s.second)
                                                }
                                            }
                                            draggingAddedId = null
                                            resizingAddedId = null
                                        },
                                        onDragCancel = {
                                            draggingAddedId = null
                                            resizingAddedId = null
                                        },
                                    )
                                }
                        }

                        Canvas(
                            modifier = Modifier
                                .fillMaxSize()
                                .then(drawModifier),
                        ) {
                            val sx = size.width / page.widthPt.coerceAtLeast(1f)
                            val sy = size.height / page.heightPt.coerceAtLeast(1f)

                            // 1. Base rendered PDF page bitmap
                            drawImage(
                                image = bmp.asImageBitmap(),
                                dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                            )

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
                                        style = Stroke(width = 2.dp.toPx()),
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

                            // 8. Bounding-box selection overlays
                            if (showOverlayBoxes) {
                                val dashEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 4f), 0f)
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
                                    val alpha = if (isSelected) 0.95f else if (elem.isModified) 0.65f else 0.25f
                                    drawRect(
                                        color = color.copy(alpha = alpha),
                                        topLeft = Offset(elem.bounds.left * sx, elem.bounds.top * sy),
                                        size = Size(elem.bounds.width * sx, elem.bounds.height * sy),
                                        style = Stroke(
                                            width = if (isSelected) 1.8.dp.toPx() else 0.9.dp.toPx(),
                                            pathEffect = if (isSelected) null else dashEffect,
                                        ),
                                    )
                                    if (isSelected && elem.source == ElementSource.USER_ADDED) {
                                        // Resize corner handle
                                        drawCircle(
                                            color = selectedOutline,
                                            radius = 5.dp.toPx(),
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

private fun pdfScale(canvasSize: IntSize, page: PageModel): Pair<Float, Float> {
    if (canvasSize.width <= 0 || canvasSize.height <= 0) return 0f to 0f
    return (canvasSize.width / page.widthPt.coerceAtLeast(1f)) to
        (canvasSize.height / page.heightPt.coerceAtLeast(1f))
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
        val strokeBoost = com.example.core.util.ColorSampler.strokeWidthForWeight(
            fontWeight = elem.fontWeightValue,
            textSizePx = textSizePx,
        )
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            // Always preserve full crisp alpha for ink color so text never looks faded
            color = android.graphics.Color.rgb(
                android.graphics.Color.red(elem.textColorArgb),
                android.graphics.Color.green(elem.textColorArgb),
                android.graphics.Color.blue(elem.textColorArgb),
            )
            textSize = textSizePx
            typeface = FontRegistry.getAndroidTypeface(
                context,
                elem.fontFamilyId,
                elem.text,
                elem.isBold || elem.fontWeightValue >= 600,
                elem.isItalic,
            )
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
        val boxWidthPx = max(24, (elem.bounds.width * sx * 1.1f).toInt())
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

        nativeCanvas.save()
        if (abs(elem.rotationDeg) > 0.1f) {
            nativeCanvas.rotate(
                elem.rotationDeg,
                elem.bounds.centerX * sx,
                elem.bounds.centerY * sy,
            )
        }
        nativeCanvas.translate(elem.bounds.left * sx, elem.bounds.top * sy)
        layout.draw(nativeCanvas)
        nativeCanvas.restore()
    }
}
