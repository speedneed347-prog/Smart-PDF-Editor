package com.example.presentation.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.FormatAlignLeft
import androidx.compose.material.icons.automirrored.outlined.FormatAlignRight
import androidx.compose.material.icons.outlined.Balance
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FormatAlignCenter
import androidx.compose.material.icons.outlined.FormatBold
import androidx.compose.material.icons.outlined.FormatItalic
import androidx.compose.material.icons.outlined.FormatUnderlined
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.RotateRight
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.core.ui.theme.DocumentColorSwatches
import com.example.core.ui.theme.fontFamilyForText
import com.example.core.ui.theme.tabular
import com.example.core.util.FontRegistry
import com.example.domain.engine.TypographyEngine
import com.example.domain.engine.WidthFitStatus
import com.example.domain.model.ElementSource
import com.example.domain.model.TextAlignment
import com.example.domain.model.TextElement

private val BgMatchSwatches = listOf(
    0xFFFFFFFF.toInt(), // Pure White
    0xFFFBF9F4.toInt(), // Warm Paper
    0xFFF1F5F9.toInt(), // Cool Tint
    0xFFFEF9C3.toInt(), // Cream Note
    0xFF1F2937.toInt(), // Dark Band
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SmartReplaceSheet(
    element: TextElement,
    onDismiss: () -> Unit,
    onApply: (TextElement) -> Unit,
    onDelete: (TextElement) -> Unit,
    availableWidthPt: Float = element.bounds.width,
    sameLineNeighbors: List<TextElement> = emptyList(),
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val haptics = LocalHapticFeedback.current

    var draftText by remember(element.id) { mutableStateOf(element.text) }
    var fontId by remember(element.id) { mutableStateOf(element.fontFamilyId) }
    var fontSizePt by remember(element.id) { mutableFloatStateOf(element.fontSizePt.coerceIn(7f, 48f)) }
    var fontWeightValue by remember(element.id) { mutableIntStateOf(element.fontWeightValue.coerceIn(300, 900)) }
    var isBold by remember(element.id) { mutableStateOf(element.isBold || element.fontWeightValue >= 600) }
    var isItalic by remember(element.id) { mutableStateOf(element.isItalic) }
    var isUnderline by remember(element.id) { mutableStateOf(element.isUnderline) }
    var alignment by remember(element.id) { mutableStateOf(element.alignment) }
    var textColorArgb by remember(element.id) { mutableIntStateOf(element.textColorArgb) }
    var bgColorArgb by remember(element.id) { mutableIntStateOf(element.backgroundColorArgb) }
    var rotationDeg by remember(element.id) { mutableFloatStateOf(element.rotationDeg) }
    var letterSpacingPt by remember(element.id) { mutableFloatStateOf(element.letterSpacingPt) }
    var horizontalScalePct by remember(element.id) { mutableFloatStateOf(element.horizontalScalePct.coerceIn(75f, 120f)) }
    var showEmptyError by remember { mutableStateOf(false) }

    val context = androidx.compose.ui.platform.LocalContext.current
    val previewFontFamily = fontFamilyForText(draftText, fontId)

    // Real TextPaint measurement for adaptive width & overflow detection
    val widthFit = remember(
        draftText,
        fontId,
        fontSizePt,
        fontWeightValue,
        isBold,
        isItalic,
        element.originalLetterSpacingPt,
        element.embeddedFontPath,
        availableWidthPt,
    ) {
        val measurePaint = android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textSize = fontSizePt.coerceIn(4f, 144f)
            typeface = FontRegistry.getAndroidTypeface(
                context = context,
                fontId = fontId,
                text = draftText.ifEmpty { " " },
                bold = isBold || fontWeightValue >= 600,
                italic = isItalic,
                embeddedFontPath = element.embeddedFontPath,
            )
            isFakeBoldText = fontWeightValue >= 600
        }
        TypographyEngine.computeAdaptiveFit(
            text = draftText,
            targetWidthPt = availableWidthPt,
            fontSizePt = fontSizePt,
            baseLetterSpacingPt = element.originalLetterSpacingPt,
            measureWidthPt = { spacingPt, scalePct ->
                measurePaint.letterSpacing = (spacingPt / fontSizePt.coerceAtLeast(1f)).coerceIn(-0.15f, 0.5f)
                measurePaint.textScaleX = (scalePct / 100f).coerceIn(0.75f, 1.25f)
                draftText.split('\n').maxOfOrNull { measurePaint.measureText(it) } ?: 0f
            },
        )
    }

    val currentMeasuredWidthPt = remember(draftText, fontId, fontSizePt, letterSpacingPt, horizontalScalePct, isBold, isItalic) {
        val p = android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textSize = fontSizePt.coerceIn(4f, 144f)
            typeface = FontRegistry.getAndroidTypeface(
                context = context,
                fontId = fontId,
                text = draftText.ifEmpty { " " },
                bold = isBold || fontWeightValue >= 600,
                italic = isItalic,
                embeddedFontPath = element.embeddedFontPath,
            )
            letterSpacing = (letterSpacingPt / fontSizePt.coerceAtLeast(1f)).coerceIn(-0.15f, 0.5f)
            textScaleX = (horizontalScalePct / 100f).coerceIn(0.75f, 1.25f)
        }
        draftText.split('\n').maxOfOrNull { p.measureText(it) } ?: 0f
    }

    val qualityReport = remember(
        element,
        draftText,
        fontSizePt,
        fontWeightValue,
        letterSpacingPt,
        horizontalScalePct,
        alignment,
        currentMeasuredWidthPt,
        sameLineNeighbors,
    ) {
        TypographyEngine.computeQualityReport(
            edited = element.copy(
                text = draftText,
                fontSizePt = fontSizePt,
                fontWeightValue = fontWeightValue,
                letterSpacingPt = letterSpacingPt,
                horizontalScalePct = horizontalScalePct,
                alignment = alignment,
            ),
            measuredWidthPt = currentMeasuredWidthPt,
            sameLineNeighbors = sameLineNeighbors,
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp)
                .padding(bottom = 24.dp),
        ) {
            // Header with honest engine mode subtitle
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (element.source == ElementSource.USER_ADDED) {
                            "Edit Inserted Text"
                        } else {
                            "Smart Text Replace"
                        },
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Surface(
                        color = if (element.requiresPatchLayer) {
                            MaterialTheme.colorScheme.tertiaryContainer
                        } else {
                            MaterialTheme.colorScheme.secondaryContainer
                        },
                        shape = RoundedCornerShape(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Layers,
                                contentDescription = null,
                                tint = if (element.requiresPatchLayer) {
                                    MaterialTheme.colorScheme.onTertiaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                },
                                modifier = Modifier.size(13.dp),
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = element.engineSubtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (element.requiresPatchLayer) {
                                    MaterialTheme.colorScheme.onTertiaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                },
                            )
                        }
                    }
                }
                if (element.source != ElementSource.USER_ADDED || element.text.isNotEmpty()) {
                    IconButton(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            onDelete(element)
                        },
                        modifier = Modifier.testTag("replace_sheet_delete_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = "Delete text",
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Editable OutlinedTextField supporting Bengali, English, and Hindi
            OutlinedTextField(
                value = draftText,
                onValueChange = {
                    draftText = it
                    if (showEmptyError && it.isNotBlank()) showEmptyError = false
                },
                label = { Text("Replacement text (English / বাংলা / हिन्दी)") },
                isError = showEmptyError,
                supportingText = if (showEmptyError) {
                    { Text("Enter text to apply, or tap the delete icon to erase this region.") }
                } else {
                    {
                        Text(
                            text = "Original: \"${element.originalText.take(48)}\"",
                            maxLines = 1,
                        )
                    }
                },
                textStyle = TextStyle(
                    fontFamily = previewFontFamily,
                    fontSize = 15.sp,
                ),
                minLines = 2,
                maxLines = 5,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("replace_text_input"),
            )

            Spacer(modifier = Modifier.height(10.dp))

            // Side-by-side Original vs Edited comparison & one-tap Balance button
            if (element.source != ElementSource.USER_ADDED) {
                val origDepth = remember(
                    element.detectedTextColorArgb,
                    element.detectedBgColorArgb,
                    element.detectedFontWeight,
                ) {
                    com.example.core.util.ColorSampler.computeDepthPercent(
                        inkColorArgb = element.detectedTextColorArgb,
                        backgroundColorArgb = element.detectedBgColorArgb,
                        fontWeight = element.detectedFontWeight,
                    )
                }
                val editDepth = com.example.core.util.ColorSampler.computeDepthPercent(
                    inkColorArgb = textColorArgb,
                    backgroundColorArgb = bgColorArgb,
                    fontWeight = fontWeightValue,
                )
                val matchPercent = com.example.core.util.ColorSampler.computeStyleMatchPercent(
                    origSizePt = element.detectedFontSizePt,
                    editSizePt = fontSizePt,
                    origWeight = element.detectedFontWeight,
                    editWeight = fontWeightValue,
                    origInkArgb = element.detectedTextColorArgb,
                    editInkArgb = textColorArgb,
                    origBgArgb = element.detectedBgColorArgb,
                    editBgArgb = bgColorArgb,
                )
                val isBalanced = matchPercent >= 98

                if (element.hasEmbeddedFont || element.fontMatchReason.isNotBlank() || element.isCurrencyOrNumeric) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(6.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        ) {
                            Text(
                                text = if (element.hasEmbeddedFont) {
                                    "Font: ${element.originalFontName.substringAfter('+')} · Embedded"
                                } else {
                                    "Match: ${FontRegistry.displayNameForId(fontId)} (${element.fontMatchReason.ifBlank { "Metric" }})"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                        if (element.isCurrencyOrNumeric || TypographyEngine.isCurrencyOrNumeric(draftText)) {
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
                                shape = RoundedCornerShape(6.dp),
                            ) {
                                Text(
                                    text = if (alignment == TextAlignment.RIGHT) {
                                        "Tabular ₹ / Numeric · Right-aligned"
                                    } else {
                                        "Financial / Numeric"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))

                // Adaptive width overflow warning (never silently distort text!)
                if (widthFit.status != WidthFitStatus.EXACT_FIT && element.source != ElementSource.USER_ADDED) {
                    val isSevere = widthFit.status == WidthFitStatus.OVERFLOW || qualityReport.hasOverlapRisk
                    Surface(
                        color = if (isSevere) {
                            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f)
                        } else {
                            MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.55f)
                        },
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(
                            1.dp,
                            if (isSevere) MaterialTheme.colorScheme.error.copy(alpha = 0.45f)
                            else MaterialTheme.colorScheme.tertiary.copy(alpha = 0.45f),
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("width_overflow_banner"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = when (widthFit.status) {
                                    WidthFitStatus.OVERFLOW ->
                                        String.format(
                                            "Text overflows by %.1f pt. Adjust size or fit.",
                                            widthFit.overflowPt,
                                        )
                                    WidthFitStatus.SCALED_HORIZONTALLY ->
                                        String.format(
                                            "Slightly wide — fits at %.0f%% width & tighter tracking.",
                                            widthFit.horizontalScalePct,
                                        )
                                    else ->
                                        "Slightly wide — fits by tightening letter spacing slightly."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isSevere) MaterialTheme.colorScheme.onErrorContainer
                                else MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    letterSpacingPt = widthFit.letterSpacingPt
                                    horizontalScalePct = widthFit.horizontalScalePct
                                },
                                modifier = Modifier.testTag("auto_fit_width_button"),
                            ) {
                                Text("Auto-Fit")
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }

                StyleComparisonCard(
                    origSizePt = element.detectedFontSizePt,
                    origWeight = element.detectedFontWeight,
                    origDepthPct = origDepth,
                    origInkArgb = element.detectedTextColorArgb,
                    origBgArgb = element.detectedBgColorArgb,
                    editSizePt = fontSizePt,
                    editWeight = fontWeightValue,
                    editDepthPct = editDepth,
                    editInkArgb = textColorArgb,
                    editBgArgb = bgColorArgb,
                    matchPercent = matchPercent,
                    isBalanced = isBalanced,
                    baselineDeltaPt = qualityReport.baselineDeltaPt,
                    scaleXPct = horizontalScalePct,
                    trackingPt = letterSpacingPt,
                    hasOverlapRisk = qualityReport.hasOverlapRisk,
                    onBalanceClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        fontSizePt = element.detectedFontSizePt.coerceIn(7f, 48f)
                        fontWeightValue = element.detectedFontWeight.coerceIn(300, 900)
                        isBold = element.detectedIsBold || element.detectedFontWeight >= 600
                        isItalic = element.detectedIsItalic
                        textColorArgb = element.detectedTextColorArgb
                        bgColorArgb = element.detectedBgColorArgb
                        letterSpacingPt = element.originalLetterSpacingPt
                        horizontalScalePct = 100f
                    },
                )
                Spacer(modifier = Modifier.height(10.dp))
            }

            // Live document-style preview strip rendered with exact same TextPaint stroke-depth engine
            Text(
                text = "Live Preview (exact ink & stroke depth)",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(bgColorArgb))
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                val displayText = draftText.ifBlank { " " }
                val previewDensity = androidx.compose.ui.platform.LocalDensity.current
                val previewHeightDp = remember(displayText, fontSizePt, fontWeightValue) {
                    val lines = displayText.count { it == '\n' } + 1
                    (fontSizePt.coerceIn(10f, 30f) * 1.45f * lines + 8f).dp
                }
                androidx.compose.foundation.Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(previewHeightDp),
                ) {
                    val textSizePx = with(previewDensity) { fontSizePt.coerceIn(9f, 30f).sp.toPx() }
                    val strokeBoost = com.example.core.util.ColorSampler.strokeWidthForWeight(
                        fontWeight = fontWeightValue,
                        textSizePx = textSizePx,
                    )
                    val paint = android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                        color = android.graphics.Color.rgb(
                            android.graphics.Color.red(textColorArgb),
                            android.graphics.Color.green(textColorArgb),
                            android.graphics.Color.blue(textColorArgb),
                        )
                        textSize = textSizePx
                        typeface = FontRegistry.getAndroidTypeface(
                            context = context,
                            fontId = fontId,
                            text = displayText,
                            bold = isBold || fontWeightValue >= 600,
                            italic = isItalic,
                            embeddedFontPath = element.embeddedFontPath,
                        )
                        letterSpacing = (letterSpacingPt / fontSizePt.coerceAtLeast(1f)).coerceIn(-0.15f, 0.5f)
                        textScaleX = (horizontalScalePct / 100f).coerceIn(0.75f, 1.25f)
                        isFakeBoldText = fontWeightValue >= 600
                        if (strokeBoost > 0f) {
                            style = android.graphics.Paint.Style.FILL_AND_STROKE
                            strokeWidth = strokeBoost
                            strokeJoin = android.graphics.Paint.Join.ROUND
                            strokeCap = android.graphics.Paint.Cap.ROUND
                        } else {
                            style = android.graphics.Paint.Style.FILL
                        }
                        isUnderlineText = isUnderline
                    }
                    val align = when (alignment) {
                        TextAlignment.LEFT -> android.text.Layout.Alignment.ALIGN_NORMAL
                        TextAlignment.CENTER -> android.text.Layout.Alignment.ALIGN_CENTER
                        TextAlignment.RIGHT -> android.text.Layout.Alignment.ALIGN_OPPOSITE
                    }
                    val widthPx = size.width.toInt().coerceAtLeast(32)
                    val layout = android.text.StaticLayout.Builder.obtain(
                        displayText,
                        0,
                        displayText.length,
                        paint,
                        widthPx,
                    ).setAlignment(align).setIncludePad(true).build()
                    val offsetY = ((size.height - layout.height) / 2f).coerceAtLeast(0f)
                    drawContext.canvas.nativeCanvas.save()
                    drawContext.canvas.nativeCanvas.translate(0f, offsetY)
                    layout.draw(drawContext.canvas.nativeCanvas)
                    drawContext.canvas.nativeCanvas.restore()
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(modifier = Modifier.height(12.dp))

            // Font size slider with fine 0.5 pt steppers and tabular numeral readout
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Font Size",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        onClick = { fontSizePt = (fontSizePt - 0.5f).coerceAtLeast(7f) },
                        modifier = Modifier.testTag("font_size_minus_button"),
                    ) {
                        Text("−0.5", style = MaterialTheme.typography.labelMedium.tabular())
                    }
                    Text(
                        text = String.format("%.1f pt", fontSizePt),
                        style = MaterialTheme.typography.labelLarge.tabular(),
                        color = MaterialTheme.colorScheme.primary,
                    )
                    TextButton(
                        onClick = { fontSizePt = (fontSizePt + 0.5f).coerceAtMost(48f) },
                        modifier = Modifier.testTag("font_size_plus_button"),
                    ) {
                        Text("+0.5", style = MaterialTheme.typography.labelMedium.tabular())
                    }
                }
            }
            Slider(
                value = fontSizePt,
                onValueChange = { fontSizePt = it },
                valueRange = 7f..48f,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("font_size_slider"),
            )

            // Stroke Weight / Ink Depth slider (fixes thin/light rendering on static TTF fonts)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Stroke Weight / Depth",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "${com.example.core.util.ColorSampler.weightGradeLabel(fontWeightValue)} · $fontWeightValue",
                    style = MaterialTheme.typography.labelLarge.tabular(),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Slider(
                value = fontWeightValue.toFloat(),
                onValueChange = {
                    val snapped = ((it / 50f).toInt() * 50).coerceIn(300, 900)
                    fontWeightValue = snapped
                    isBold = snapped >= 600
                },
                valueRange = 300f..900f,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("font_weight_slider"),
            )

            // Controlled Tracking (character spacing) & Horizontal Scale X controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Letter Spacing",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = String.format("%+.2f pt", letterSpacingPt),
                    style = MaterialTheme.typography.labelMedium.tabular(),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Slider(
                value = letterSpacingPt,
                onValueChange = { letterSpacingPt = it },
                valueRange = -1.2f..2.5f,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("letter_spacing_slider"),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Horizontal Scale",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = String.format("%.0f%%", horizontalScalePct),
                    style = MaterialTheme.typography.labelMedium.tabular(),
                    color = if (horizontalScalePct < 85f) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
            }
            Slider(
                value = horizontalScalePct,
                onValueChange = { horizontalScalePct = it },
                valueRange = 80f..115f,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("horizontal_scale_slider"),
            )

            // Font family selector strip
            Text(
                text = "Font Family",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FontRegistry.availableFonts.forEach { option ->
                    FilterChip(
                        selected = fontId == option.id,
                        onClick = { fontId = option.id },
                        label = {
                            Text(
                                text = option.displayName,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        },
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Style toggles (B/I/U) + Alignment icons + Rotation (for added text)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = isBold,
                        onClick = {
                            isBold = !isBold
                            fontWeightValue = if (isBold) 700 else 400
                        },
                        label = {
                            Icon(
                                imageVector = Icons.Outlined.FormatBold,
                                contentDescription = "Bold",
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        modifier = Modifier.testTag("style_bold_chip"),
                    )
                    FilterChip(
                        selected = isItalic,
                        onClick = { isItalic = !isItalic },
                        label = {
                            Icon(
                                imageVector = Icons.Outlined.FormatItalic,
                                contentDescription = "Italic",
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        modifier = Modifier.testTag("style_italic_chip"),
                    )
                    FilterChip(
                        selected = isUnderline,
                        onClick = { isUnderline = !isUnderline },
                        label = {
                            Icon(
                                imageVector = Icons.Outlined.FormatUnderlined,
                                contentDescription = "Underline",
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        modifier = Modifier.testTag("style_underline_chip"),
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { alignment = TextAlignment.LEFT }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.FormatAlignLeft,
                            contentDescription = "Align left",
                            tint = if (alignment == TextAlignment.LEFT) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    IconButton(onClick = { alignment = TextAlignment.CENTER }) {
                        Icon(
                            imageVector = Icons.Outlined.FormatAlignCenter,
                            contentDescription = "Align center",
                            tint = if (alignment == TextAlignment.CENTER) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    IconButton(onClick = { alignment = TextAlignment.RIGHT }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.FormatAlignRight,
                            contentDescription = "Align right",
                            tint = if (alignment == TextAlignment.RIGHT) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }

            if (element.source == ElementSource.USER_ADDED) {
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Outlined.RotateRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Rotation",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    Text(
                        text = String.format("%.0f°", rotationDeg),
                        style = MaterialTheme.typography.labelMedium.tabular(),
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Slider(
                    value = rotationDeg,
                    onValueChange = { rotationDeg = it },
                    valueRange = -180f..180f,
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Text ink color palette (with auto-sampled core ink color first)
            Text(
                text = "Text Color (${com.example.core.util.ColorSampler.argbToHex(textColorArgb)})",
                style = MaterialTheme.typography.labelMedium.tabular(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(6.dp))
            val inkPalette = remember(element.textColorArgb) {
                (listOf(element.textColorArgb) + DocumentColorSwatches.map { it.toArgb() }).distinctBy { it and 0xFFFFFF }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                inkPalette.forEach { argb ->
                    val selected = (textColorArgb and 0xFFFFFF) == (argb and 0xFFFFFF)
                    ColorSwatchCircle(
                        color = Color(argb),
                        selected = selected,
                        onClick = { textColorArgb = argb },
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Background match color palette (with auto-sampled current swatch first)
            Text(
                text = "Background Match Patch Color",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(6.dp))
            val bgPalette = remember(element.backgroundColorArgb) {
                (listOf(element.backgroundColorArgb) + BgMatchSwatches).distinct()
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                bgPalette.forEach { argb ->
                    val selected = (bgColorArgb and 0xFFFFFF) == (argb and 0xFFFFFF)
                    ColorSwatchCircle(
                        color = Color(argb),
                        selected = selected,
                        onClick = { bgColorArgb = argb },
                    )
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            // Action footer
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("replace_sheet_cancel_button"),
                ) {
                    Text("Cancel")
                }
                Button(
                    onClick = {
                        if (draftText.isBlank()) {
                            showEmptyError = true
                            return@Button
                        }
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        val updated = element.copy(
                            text = draftText,
                            fontFamilyId = FontRegistry.detectScriptFontId(draftText, fontId),
                            fontSizePt = fontSizePt,
                            fontWeightValue = fontWeightValue,
                            isBold = isBold || fontWeightValue >= 600,
                            isItalic = isItalic,
                            isUnderline = isUnderline,
                            alignment = alignment,
                            textColorArgb = textColorArgb,
                            backgroundColorArgb = bgColorArgb,
                            rotationDeg = rotationDeg,
                            letterSpacingPt = letterSpacingPt,
                            horizontalScalePct = horizontalScalePct,
                            isModified = true,
                            isDeleted = false,
                        )
                        onApply(updated)
                    },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("replace_sheet_apply_button"),
                ) {
                    Text("Apply")
                }
            }

            if (element.source != ElementSource.USER_ADDED) {
                Spacer(modifier = Modifier.height(6.dp))
                TextButton(
                    onClick = {
                        draftText = element.originalText
                        fontId = element.fontFamilyId
                        fontSizePt = element.detectedFontSizePt.coerceIn(7f, 48f)
                        fontWeightValue = element.detectedFontWeight.coerceIn(300, 900)
                        isBold = element.detectedIsBold || element.detectedFontWeight >= 600
                        isItalic = element.detectedIsItalic
                        isUnderline = element.isUnderline
                        textColorArgb = element.detectedTextColorArgb
                        bgColorArgb = element.detectedBgColorArgb
                        letterSpacingPt = element.originalLetterSpacingPt
                        horizontalScalePct = 100f
                    },
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                ) {
                    Text("Reset to original text & detected style")
                }
            }
        }
    }
}

@Composable
private fun StyleComparisonCard(
    origSizePt: Float,
    origWeight: Int,
    origDepthPct: Int,
    origInkArgb: Int,
    origBgArgb: Int,
    editSizePt: Float,
    editWeight: Int,
    editDepthPct: Int,
    editInkArgb: Int,
    editBgArgb: Int,
    matchPercent: Int,
    isBalanced: Boolean,
    baselineDeltaPt: Float,
    scaleXPct: Float,
    trackingPt: Float,
    hasOverlapRisk: Boolean,
    onBalanceClick: () -> Unit,
) {
    val sizeMatches = kotlin.math.abs(origSizePt - editSizePt) <= 0.25f
    val weightMatches = origWeight == editWeight
    val depthMatches = kotlin.math.abs(origDepthPct - editDepthPct) <= 2
    val inkMatches = (origInkArgb and 0xFFFFFF) == (editInkArgb and 0xFFFFFF)
    val bgMatches = (origBgArgb and 0xFFFFFF) == (editBgArgb and 0xFFFFFF)

    val badgeContainer = if (isBalanced) {
        MaterialTheme.colorScheme.secondaryContainer
    } else {
        MaterialTheme.colorScheme.tertiaryContainer
    }
    val badgeContent = if (isBalanced) {
        MaterialTheme.colorScheme.onSecondaryContainer
    } else {
        MaterialTheme.colorScheme.onTertiaryContainer
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("style_comparison_card"),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            // Card header: title + Match % pill
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Original vs. Edited",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Surface(
                    color = badgeContainer,
                    shape = RoundedCornerShape(6.dp),
                ) {
                    Text(
                        text = if (isBalanced) "Matched · $matchPercent%" else "Match · $matchPercent%",
                        style = MaterialTheme.typography.labelSmall.tabular(),
                        color = badgeContent,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(modifier = Modifier.height(8.dp))

            // Side-by-side table
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Column 1: Original detected specs
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Text(
                        text = "Original",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    CompareSpecRow(
                        label = "Size",
                        value = String.format("%.1f pt", origSizePt),
                        isHighlightedDiff = false,
                    )
                    CompareSpecRow(
                        label = "Depth",
                        value = "$origDepthPct%",
                        isHighlightedDiff = false,
                    )
                    CompareSpecRow(
                        label = "Grade",
                        value = "${com.example.core.util.ColorSampler.weightGradeLabel(origWeight)} $origWeight",
                        isHighlightedDiff = false,
                    )
                    CompareColorRow(
                        label = "Ink",
                        colorArgb = origInkArgb,
                        isHighlightedDiff = false,
                    )
                    CompareColorRow(
                        label = "Paper",
                        colorArgb = origBgArgb,
                        isHighlightedDiff = false,
                    )
                }

                // Hairline center divider
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .height(104.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant),
                )

                // Column 2: Live edited specs
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Text(
                        text = "Edited",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isBalanced) {
                            MaterialTheme.colorScheme.secondary
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                    )
                    CompareSpecRow(
                        label = "Size",
                        value = String.format("%.1f pt", editSizePt),
                        isHighlightedDiff = !sizeMatches,
                    )
                    CompareSpecRow(
                        label = "Depth",
                        value = "$editDepthPct%",
                        isHighlightedDiff = !depthMatches,
                    )
                    CompareSpecRow(
                        label = "Grade",
                        value = "${com.example.core.util.ColorSampler.weightGradeLabel(editWeight)} $editWeight",
                        isHighlightedDiff = !weightMatches,
                    )
                    CompareColorRow(
                        label = "Ink",
                        colorArgb = editInkArgb,
                        isHighlightedDiff = !inkMatches,
                    )
                    CompareColorRow(
                        label = "Paper",
                        colorArgb = editBgArgb,
                        isHighlightedDiff = !bgMatches,
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = String.format(
                        "Baseline Δ %+.1f pt · Scale %.0f%% · Track %+.2f",
                        baselineDeltaPt,
                        scaleXPct,
                        trackingPt,
                    ),
                    style = MaterialTheme.typography.labelSmall.tabular(),
                    color = if (hasOverlapRisk) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            Spacer(modifier = Modifier.height(10.dp))

            // One-tap Balance / Match button
            if (isBalanced) {
                OutlinedButton(
                    onClick = onBalanceClick,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.5f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("balance_match_button"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Balanced with Original",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                }
            } else {
                Button(
                    onClick = onBalanceClick,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("balance_match_button"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Balance,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Balance & Match Original",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

@Composable
private fun CompareSpecRow(
    label: String,
    value: String,
    isHighlightedDiff: Boolean,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelSmall.tabular(),
            color = if (isHighlightedDiff) {
                MaterialTheme.colorScheme.tertiary
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            maxLines = 1,
        )
    }
}

@Composable
private fun CompareColorRow(
    label: String,
    colorArgb: Int,
    isHighlightedDiff: Boolean,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(Color(colorArgb))
                    .border(0.75.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
            )
            Text(
                text = com.example.core.util.ColorSampler.argbToHex(colorArgb),
                style = MaterialTheme.typography.labelSmall.tabular(),
                color = if (isHighlightedDiff) {
                    MaterialTheme.colorScheme.tertiary
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun ColorSwatchCircle(
    color: Color,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val luminance = 0.299f * color.red + 0.587f * color.green + 0.114f * color.blue
    val checkTint = if (luminance > 0.6f) Color.Black else Color.White

    Box(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .size(34.dp)
            .clip(CircleShape)
            .background(color)
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                shape = CircleShape,
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            Icon(
                imageVector = Icons.Outlined.Check,
                contentDescription = "Selected color",
                tint = checkTint,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}
