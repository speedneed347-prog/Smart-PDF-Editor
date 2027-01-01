package com.example.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "recent_documents")
data class RecentDocEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val displayName: String,
    val sourceUri: String,
    val cachePath: String,
    val mimeType: String,
    val fileExtension: String,
    val pageCount: Int,
    val nativePagesCount: Int,
    val scannedPagesCount: Int,
    val fileSizeBytes: Long,
    val isPasswordProtected: Boolean,
    val lastOpenedAt: Long = System.currentTimeMillis(),
    val lastEditedAt: Long = System.currentTimeMillis(),
    val editCount: Int = 0,
    val lastPageIndex: Int = 0,
)

@Entity(tableName = "edit_history")
data class EditHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val documentId: Long,
    val pageIndex: Int,
    val actionType: String,
    val summary: String,
    val engineMode: String,
    val timestamp: Long = System.currentTimeMillis(),
)
