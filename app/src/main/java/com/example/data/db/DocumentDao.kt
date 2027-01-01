package com.example.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface DocumentDao {

    @Query("SELECT * FROM recent_documents ORDER BY lastOpenedAt DESC LIMIT 30")
    fun observeRecentDocuments(): Flow<List<RecentDocEntity>>

    @Query("SELECT * FROM recent_documents WHERE id = :id LIMIT 1")
    suspend fun getDocumentById(id: Long): RecentDocEntity?

    @Query("SELECT * FROM recent_documents WHERE sourceUri = :sourceUri LIMIT 1")
    suspend fun getDocumentBySourceUri(sourceUri: String): RecentDocEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDocument(doc: RecentDocEntity): Long

    @Update
    suspend fun updateDocument(doc: RecentDocEntity)

    @Query("DELETE FROM recent_documents WHERE id = :id")
    suspend fun deleteDocumentById(id: Long)

    @Query(
        "UPDATE recent_documents SET lastOpenedAt = :timestamp, lastPageIndex = :pageIndex WHERE id = :id"
    )
    suspend fun touchDocument(id: Long, timestamp: Long, pageIndex: Int)

    @Query(
        "UPDATE recent_documents SET editCount = :editCount, lastEditedAt = :timestamp, lastPageIndex = :pageIndex WHERE id = :id"
    )
    suspend fun updateEditStats(id: Long, editCount: Int, timestamp: Long, pageIndex: Int)

    @Query("SELECT * FROM edit_history WHERE documentId = :documentId ORDER BY timestamp DESC LIMIT 50")
    fun observeHistoryForDocument(documentId: Long): Flow<List<EditHistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEditHistory(entry: EditHistoryEntity)

    @Query("DELETE FROM edit_history WHERE documentId = :documentId")
    suspend fun clearHistoryForDocument(documentId: Long)
}
