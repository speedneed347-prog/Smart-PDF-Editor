package com.example.core.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/**
 * Storage Access Framework helper that enforces non-destructive editing:
 * original user documents are never modified directly. Every import is copied
 * into an isolated internal workspace directory inside cacheDir, and exports
 * always write out through a user-chosen SAF destination URI.
 */
object SafFileHelper {

    data class ImportedDocumentCopy(
        val cacheFile: File,
        val displayName: String,
        val mimeType: String,
        val extension: String,
        val fileSizeBytes: Long,
        val sourceUriString: String,
    )

    private const val WORKSPACE_DIR_NAME = "editor_workspace"
    private const val TESSDATA_RELATIVE_DIR = "tesseract/tessdata"

    fun workspaceDir(context: Context): File =
        File(context.cacheDir, WORKSPACE_DIR_NAME).apply { mkdirs() }

    fun tessdataDir(context: Context): File =
        File(context.filesDir, TESSDATA_RELATIVE_DIR).apply { mkdirs() }

    fun bengaliTrainedDataFile(context: Context): File =
        File(tessdataDir(context), "ben.traineddata")

    fun tryTakePersistableReadPermission(context: Context, uri: Uri) {
        try {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(uri, flags)
        } catch (_: SecurityException) {
            // Some temporary provider URIs (e.g., ACTION_VIEW intents) do not grant persistable permissions.
        }
    }

    fun queryDisplayName(context: Context, uri: Uri): String {
        if (uri.scheme == "content") {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = cursor.getString(idx)
                        if (!name.isNullOrBlank()) return name
                    }
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { null } ?: "document_${System.currentTimeMillis()}"
    }

    fun detectMimeType(context: Context, uri: Uri, displayName: String): String {
        val resolverMime = context.contentResolver.getType(uri)
        if (!resolverMime.isNullOrBlank() && resolverMime != "application/octet-stream") {
            return resolverMime
        }
        val ext = displayName.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "pdf" -> "application/pdf"
            "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "txt" -> "text/plain"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "tif", "tiff" -> "image/tiff"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        }
    }

    suspend fun copyUriToWorkspace(context: Context, uri: Uri): Result<ImportedDocumentCopy> =
        withContext(Dispatchers.IO) {
            runCatching {
                tryTakePersistableReadPermission(context, uri)
                val displayName = queryDisplayName(context, uri)
                val mimeType = detectMimeType(context, uri, displayName)
                val ext = resolveExtension(displayName, mimeType)
                val safeFileName = "${UUID.randomUUID()}.$ext"
                val destFile = File(workspaceDir(context), safeFileName)

                val input = context.contentResolver.openInputStream(uri)
                    ?: error("Unable to open selected document stream.")
                input.use { src ->
                    FileOutputStream(destFile).use { dst ->
                        src.copyTo(dst, bufferSize = 32 * 1024)
                    }
                }
                if (destFile.length() == 0L) {
                    destFile.delete()
                    error("The selected file is empty.")
                }

                ImportedDocumentCopy(
                    cacheFile = destFile,
                    displayName = displayName,
                    mimeType = mimeType,
                    extension = ext,
                    fileSizeBytes = destFile.length(),
                    sourceUriString = uri.toString(),
                )
            }
        }

    suspend fun copyFileToDestinationUri(
        context: Context,
        sourceFile: File,
        destinationUri: Uri,
    ): Result<Long> = withContext(Dispatchers.IO) {
        runCatching {
            val output = context.contentResolver.openOutputStream(destinationUri, "w")
                ?: error("Unable to open destination file for writing.")
            output.use { dst ->
                sourceFile.inputStream().use { src ->
                    src.copyTo(dst, bufferSize = 32 * 1024)
                }
                dst.flush()
            }
            sourceFile.length()
        }
    }

    suspend fun importBengaliTrainedData(context: Context, uri: Uri): Result<File> =
        withContext(Dispatchers.IO) {
            runCatching {
                val target = bengaliTrainedDataFile(context)
                val temp = File(tessdataDir(context), "ben.traineddata.tmp")
                val input = context.contentResolver.openInputStream(uri)
                    ?: error("Unable to read traineddata file.")
                input.use { src ->
                    FileOutputStream(temp).use { dst ->
                        src.copyTo(dst, bufferSize = 32 * 1024)
                    }
                }
                if (temp.length() < 1024L) {
                    temp.delete()
                    error("Selected file is too small to be a valid Tesseract traineddata model.")
                }
                if (target.exists()) target.delete()
                if (!temp.renameTo(target)) {
                    temp.copyTo(target, overwrite = true)
                    temp.delete()
                }
                target
            }
        }

    fun createWorkingCopyFile(context: Context, prefix: String, extension: String = "pdf"): File =
        File(workspaceDir(context), "${prefix}_${UUID.randomUUID()}.$extension")

    fun suggestExportFileName(originalName: String): String {
        val base = originalName.substringBeforeLast('.', originalName)
            .replace(Regex("[^a-zA-Z0-9_\\-\\u0980-\\u09FF\\u0900-\\u097F ]"), "_")
            .trim()
            .ifBlank { "Document" }
        return "${base}_edited.pdf"
    }

    fun formatFileSize(bytes: Long): String {
        return when {
            bytes < 1024L -> "$bytes B"
            bytes < 1024L * 1024L -> String.format("%.1f KB", bytes / 1024.0)
            else -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
        }
    }

    private fun resolveExtension(displayName: String, mimeType: String): String {
        val ext = displayName.substringAfterLast('.', "").lowercase()
        if (ext in setOf("pdf", "docx", "txt", "jpg", "jpeg", "png", "tif", "tiff")) {
            return ext
        }
        return when (mimeType) {
            "application/pdf" -> "pdf"
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> "docx"
            "text/plain" -> "txt"
            "image/jpeg" -> "jpg"
            "image/png" -> "png"
            "image/tiff" -> "tiff"
            else -> "bin"
        }
    }
}
