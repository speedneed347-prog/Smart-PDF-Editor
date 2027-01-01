package com.example.presentation.components

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.core.ui.theme.tabular
import com.example.domain.model.PageClassification
import com.example.domain.model.PageModel

@Composable
fun ThumbnailDrawer(
    pages: List<PageModel>,
    currentPageIndex: Int,
    onLoadThumbnail: suspend (Int) -> Bitmap?,
    onSelectPage: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                itemsIndexed(pages, key = { _, p -> p.pageIndex }) { index, page ->
                    ThumbnailCard(
                        page = page,
                        isSelected = index == currentPageIndex,
                        onLoadThumbnail = onLoadThumbnail,
                        onClick = { onSelectPage(index) },
                    )
                }
            }
            HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

@Composable
private fun ThumbnailCard(
    page: PageModel,
    isSelected: Boolean,
    onLoadThumbnail: suspend (Int) -> Bitmap?,
    onClick: () -> Unit,
) {
    var bitmap by remember(page.pageIndex) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(page.pageIndex) {
        if (bitmap == null) {
            bitmap = onLoadThumbnail(page.pageIndex)
        }
    }

    val isNative = page.classification == PageClassification.NATIVE_TEXT
    val aspect = (page.widthPt / page.heightPt.coerceAtLeast(1f)).coerceIn(0.55f, 1.5f)

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clickable(onClick = onClick)
            .testTag("thumbnail_page_${page.pageIndex}"),
    ) {
        Surface(
            color = Color.White,
            shape = RoundedCornerShape(6.dp),
            border = BorderStroke(
                width = if (isSelected) 2.dp else 1.dp,
                color = if (isSelected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.outlineVariant
                },
            ),
            modifier = Modifier
                .height(88.dp)
                .aspectRatio(aspect),
        ) {
            Box(contentAlignment = Alignment.Center) {
                val bmp = bitmap
                if (bmp != null) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "Page ${page.pageIndex + 1} thumbnail",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    CircularProgressIndicator(
                        strokeWidth = 1.5.dp,
                        modifier = Modifier.size(16.dp),
                    )
                }
                // Tiny classification strip inside thumbnail bottom edge
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(
                            if (isNative) {
                                MaterialTheme.colorScheme.secondary.copy(alpha = 0.85f)
                            } else {
                                MaterialTheme.colorScheme.tertiary.copy(alpha = 0.88f)
                            }
                        )
                        .padding(vertical = 1.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = page.classification.badgeShort,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        maxLines = 1,
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "${page.pageIndex + 1}",
                style = MaterialTheme.typography.labelSmall.tabular(),
                color = if (isSelected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            if (page.wordElements.any { it.isModified || it.isDeleted } || page.addedTextElements.isNotEmpty()) {
                Spacer(modifier = Modifier.width(3.dp))
                Box(
                    modifier = Modifier
                        .size(5.dp)
                        .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(3.dp))
                )
            }
        }
    }
}
