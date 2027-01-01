package com.example.domain.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.os.Build
import com.example.core.util.SafFileHelper
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max

/**
 * Converts imported JPG, JPEG, PNG, and TIFF images into a clean,
 * properly proportioned working PDF so they flow through the exact same
 * OCR, patch layer, annotation, and export pipeline as scanned PDFs.
 */
class ImageToPdfEngine(private val context: Context) {

    suspend fun convertImageToWorkingPdf(imageFile: File, extension: String): Result<File> =
        withContext(Dispatchers.IO) {
            runCatching {
                val bitmap = decodeImageSafely(imageFile, maxDimensionPx = 2200)
                    ?: error("Unable to decode image format (.$extension). Check if the file is corrupted.")
                try {
                    val outFile = SafFileHelper.createWorkingCopyFile(context, "img")
                    val doc = PDDocument()
                    try {
                        // Match A4 width (595pt) or preserve landscape aspect cleanly
                        val isLandscape = bitmap.width > bitmap.height
                        val targetLong = PDRectangle.A4.height
                        val targetShort = PDRectangle.A4.width
                        val pageW: Float
                        val pageH: Float
                        if (isLandscape) {
                            pageW = targetLong
                            pageH = (pageW * bitmap.height.toFloat() / bitmap.width.toFloat())
                                .coerceIn(200f, targetLong)
                        } else {
                            pageW = targetShort
                            pageH = (pageW * bitmap.height.toFloat() / bitmap.width.toFloat())
                                .coerceIn(200f, targetLong * 1.4f)
                        }

                        val page = PDPage(PDRectangle(pageW, pageH))
                        doc.addPage(page)
                        val xImg = if (extension.lowercase() == "png") {
                            LosslessFactory.createFromImage(doc, bitmap)
                        } else {
                            JPEGFactory.createFromImage(doc, bitmap, 0.90f)
                        }
                        PDPageContentStream(doc, page).use { cs ->
                            cs.drawImage(xImg, 0f, 0f, pageW, pageH)
                        }
                        doc.save(outFile)
                    } finally {
                        doc.close()
                    }
                    outFile
                } finally {
                    bitmap.recycle()
                }
            }
        }

    fun decodeImageSafely(file: File, maxDimensionPx: Int): Bitmap? {
        val decoded = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching {
                val source = ImageDecoder.createSource(file)
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    val maxSide = max(info.size.width, info.size.height)
                    if (maxSide > maxDimensionPx) {
                        val ratio = maxDimensionPx.toFloat() / maxSide.toFloat()
                        decoder.setTargetSize(
                            (info.size.width * ratio).toInt().coerceAtLeast(1),
                            (info.size.height * ratio).toInt().coerceAtLeast(1),
                        )
                    }
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.isMutableRequired = false
                }
            }.getOrNull()
        } else {
            null
        } ?: decodeWithBitmapFactory(file, maxDimensionPx) ?: return null

        return applyExifOrientation(file, decoded)
    }

    private fun decodeWithBitmapFactory(file: File, maxDimensionPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sampleSize = 1
        while (max(bounds.outWidth, bounds.outHeight) / sampleSize > maxDimensionPx) {
            sampleSize *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeFile(file.absolutePath, opts)
    }

    private fun applyExifOrientation(file: File, bitmap: Bitmap): Bitmap {
        val orientation = runCatching {
            ExifInterface(file.absolutePath)
                .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val degrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        if (degrees == 0f) return bitmap
        val matrix = Matrix().apply { postRotate(degrees) }
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (rotated != bitmap) bitmap.recycle()
        return rotated
    }
}
