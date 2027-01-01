package com.example.data.repo

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.db.DocumentDao
import com.example.data.db.EditHistoryEntity
import com.example.data.db.RecentDocEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.io.File

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "editor_prefs")

class DocumentRepository(
    private val context: Context,
    private val documentDao: DocumentDao,
) {
    private val darkModeKey = booleanPreferencesKey("dark_mode_override")
    private val useDarkModeKey = booleanPreferencesKey("use_dark_mode")

    val recentDocuments: Flow<List<RecentDocEntity>> = documentDao.observeRecentDocuments()

    /** Null means follow system theme; true/false forces dark/light mode. */
    val darkModePreference: Flow<Boolean?> = context.settingsDataStore.data.map { prefs ->
        if (prefs[darkModeKey] == true) prefs[useDarkModeKey] else null
    }

    suspend fun setDarkMode(darkMode: Boolean) {
        context.settingsDataStore.edit { prefs ->
            prefs[darkModeKey] = true
            prefs[useDarkModeKey] = darkMode
        }
    }

    suspend fun getDocumentById(id: Long): RecentDocEntity? = documentDao.getDocumentById(id)

    suspend fun upsertDocument(doc: RecentDocEntity): Long {
        val existing = if (doc.sourceUri.isNotBlank()) {
            documentDao.getDocumentBySourceUri(doc.sourceUri)
        } else {
            null
        }
        return if (existing != null) {
            val merged = doc.copy(id = existing.id, lastOpenedAt = System.currentTimeMillis())
            documentDao.updateDocument(merged)
            existing.id
        } else {
            documentDao.insertDocument(doc)
        }
    }

    suspend fun touchDocument(id: Long, pageIndex: Int) {
        documentDao.touchDocument(id, System.currentTimeMillis(), pageIndex)
    }

    suspend fun updateEditStats(id: Long, editCount: Int, pageIndex: Int) {
        documentDao.updateEditStats(id, editCount, System.currentTimeMillis(), pageIndex)
    }

    suspend fun removeRecentDocument(doc: RecentDocEntity) {
        documentDao.clearHistoryForDocument(doc.id)
        documentDao.deleteDocumentById(doc.id)
        runCatching {
            val cacheFile = File(doc.cachePath)
            if (cacheFile.exists() && cacheFile.absolutePath.startsWith(context.cacheDir.absolutePath)) {
                cacheFile.delete()
            }
        }
    }

    fun observeEditHistory(documentId: Long): Flow<List<EditHistoryEntity>> =
        documentDao.observeHistoryForDocument(documentId)

    suspend fun logEdit(
        documentId: Long,
        pageIndex: Int,
        actionType: String,
        summary: String,
        engineMode: String,
    ) {
        if (documentId <= 0L) return
        documentDao.insertEditHistory(
            EditHistoryEntity(
                documentId = documentId,
                pageIndex = pageIndex,
                actionType = actionType,
                summary = summary.take(120),
                engineMode = engineMode,
            )
        )
    }
}
