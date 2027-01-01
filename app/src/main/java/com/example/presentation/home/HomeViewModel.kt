package com.example.presentation.home

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.core.util.SafFileHelper
import com.example.data.db.RecentDocEntity
import com.example.data.repo.DocumentRepository
import com.example.domain.engine.OcrEngine
import com.example.domain.engine.OcrModelManager
import com.example.domain.engine.OcrModelsState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class HomeViewModel(
    private val appContext: Context,
    private val repository: DocumentRepository,
    private val ocrEngine: OcrEngine,
    private val ocrModelManager: OcrModelManager,
) : ViewModel() {

    val recentDocuments: StateFlow<List<RecentDocEntity>> = repository.recentDocuments
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList(),
        )

    val darkModePreference: StateFlow<Boolean?> = repository.darkModePreference
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = null,
        )

    val ocrModelsState: StateFlow<OcrModelsState> = ocrModelManager.state

    private val _isBengaliModelInstalled = MutableStateFlow(ocrEngine.isBengaliModelInstalled())
    val isBengaliModelInstalled: StateFlow<Boolean> = _isBengaliModelInstalled.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    fun refreshOcrModelStatus() {
        _isBengaliModelInstalled.value = ocrEngine.isBengaliModelInstalled()
        ocrModelManager.autoStartIfNeeded()
    }

    fun retryOcrModelDownloads() {
        ocrModelManager.retryAllMissing()
    }

    fun toggleDarkMode(currentlyDark: Boolean) {
        viewModelScope.launch {
            repository.setDarkMode(!currentlyDark)
        }
    }

    fun removeRecent(doc: RecentDocEntity) {
        viewModelScope.launch {
            repository.removeRecentDocument(doc)
        }
    }

    fun importBengaliTrainedData(uri: Uri) {
        viewModelScope.launch {
            SafFileHelper.importBengaliTrainedData(appContext, uri)
                .onSuccess {
                    _isBengaliModelInstalled.value = true
                    ocrModelManager.markBengaliInstalled()
                    _statusMessage.value = "Bengali OCR model (ben.traineddata) installed for offline use."
                }
                .onFailure { err ->
                    _statusMessage.value = err.localizedMessage ?: "Could not import ben.traineddata."
                }
        }
    }

    fun clearStatusMessage() {
        _statusMessage.value = null
    }

    class Factory(
        private val appContext: Context,
        private val repository: DocumentRepository,
        private val ocrEngine: OcrEngine,
        private val ocrModelManager: OcrModelManager,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return HomeViewModel(appContext, repository, ocrEngine, ocrModelManager) as T
        }
    }
}
