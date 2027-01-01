package com.example.presentation.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.BorderColor
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FindReplace
import androidx.compose.material.icons.outlined.FormatUnderlined
import androidx.compose.material.icons.outlined.NearMe
import androidx.compose.material.icons.outlined.StrikethroughS
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.ZoomIn
import androidx.compose.material.icons.outlined.ZoomOut
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.ui.theme.tabular
import com.example.domain.model.EditorTool
import com.example.domain.model.SelectionGranularity
import kotlin.math.roundToInt

private data class ToolDescriptor(
    val tool: EditorTool,
    val icon: ImageVector,
    val label: String,
    val tag: String,
)

private val toolbarItems = listOf(
    ToolDescriptor(EditorTool.SELECT, Icons.Outlined.NearMe, "Select", "tool_select"),
    ToolDescriptor(EditorTool.EDIT, Icons.Outlined.Edit, "Edit", "tool_edit"),
    ToolDescriptor(EditorTool.REPLACE, Icons.Outlined.FindReplace, "Replace", "tool_replace"),
    ToolDescriptor(EditorTool.DELETE, Icons.Outlined.DeleteOutline, "Delete", "tool_delete"),
    ToolDescriptor(EditorTool.ADD_TEXT, Icons.Outlined.TextFields, "Add Text", "tool_add_text"),
    ToolDescriptor(EditorTool.ADD_IMAGE, Icons.Outlined.AddPhotoAlternate, "Image", "tool_add_image"),
    ToolDescriptor(EditorTool.HIGHLIGHT, Icons.Outlined.BorderColor, "Highlight", "tool_highlight"),
    ToolDescriptor(EditorTool.UNDERLINE, Icons.Outlined.FormatUnderlined, "Underline", "tool_underline"),
    ToolDescriptor(EditorTool.STRIKETHROUGH, Icons.Outlined.StrikethroughS, "Strike", "tool_strikethrough"),
    ToolDescriptor(EditorTool.DRAW, Icons.Outlined.Brush, "Draw", "tool_draw"),
    ToolDescriptor(EditorTool.ERASER, Icons.Outlined.AutoFixHigh, "Eraser", "tool_eraser"),
)

@Composable
fun EditingToolbar(
    activeTool: EditorTool,
    granularity: SelectionGranularity,
    currentPageIndex: Int,
    pageCount: Int,
    zoomScale: Float,
    onSelectTool: (EditorTool) -> Unit,
    onToggleGranularity: () -> Unit,
    onPrevPage: () -> Unit,
    onNextPage: () -> Unit,
    onZoomOut: () -> Unit,
    onZoomIn: () -> Unit,
    onResetZoom: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars),
    ) {
        Column {
            HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)

            // Compact page navigation, granularity toggle, and zoom row with tabular numerals
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                // Page nav
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onPrevPage,
                        enabled = currentPageIndex > 0,
                        modifier = Modifier.testTag("prev_page_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowLeft,
                            contentDescription = stringResource(R.string.cd_prev_page),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Text(
                        text = "${if (pageCount == 0) 0 else currentPageIndex + 1} / $pageCount",
                        style = MaterialTheme.typography.labelMedium.tabular(),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    IconButton(
                        onClick = onNextPage,
                        enabled = currentPageIndex < pageCount - 1,
                        modifier = Modifier.testTag("next_page_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                            contentDescription = stringResource(R.string.cd_next_page),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                // Word / Line selection granularity chip
                Surface(
                    onClick = onToggleGranularity,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.testTag("granularity_toggle_chip"),
                ) {
                    Text(
                        text = "Tap: ${granularity.label}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }

                // Zoom controls
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onZoomOut,
                        enabled = zoomScale > 0.51f,
                        modifier = Modifier.testTag("zoom_out_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ZoomOut,
                            contentDescription = stringResource(R.string.cd_zoom_out),
                            modifier = Modifier.size(19.dp),
                        )
                    }
                    Surface(
                        onClick = onResetZoom,
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier.testTag("zoom_reset_button"),
                    ) {
                        Text(
                            text = "${(zoomScale * 100f).roundToInt()}%",
                            style = MaterialTheme.typography.labelSmall.tabular(),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
                        )
                    }
                    IconButton(
                        onClick = onZoomIn,
                        enabled = zoomScale < 4.49f,
                        modifier = Modifier.testTag("zoom_in_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ZoomIn,
                            contentDescription = stringResource(R.string.cd_zoom_in),
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }
            }

            HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)

            // Horizontally scrollable full tool strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                toolbarItems.forEach { item ->
                    val isSelected = activeTool == item.tool
                    val container = if (isSelected) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerLow
                    }
                    val content = if (isSelected) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    val border = if (isSelected) {
                        BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f))
                    } else {
                        BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                    }

                    Surface(
                        onClick = { onSelectTool(item.tool) },
                        color = container,
                        contentColor = content,
                        shape = RoundedCornerShape(8.dp),
                        border = border,
                        modifier = Modifier.testTag(item.tag),
                    ) {
                        Column(
                            modifier = Modifier
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Icon(
                                imageVector = item.icon,
                                contentDescription = item.label,
                                modifier = Modifier.size(19.dp),
                            )
                            Spacer(modifier = Modifier.width(0.dp))
                            Text(
                                text = item.label,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}
