package com.example

import android.app.Application
import com.example.data.db.AppDatabase
import com.example.data.repo.DocumentRepository
import com.example.domain.engine.DocxEngine
import com.example.domain.engine.ImageToPdfEngine
import com.example.domain.engine.OcrEngine
import com.example.domain.engine.OcrModelManager
import com.example.domain.engine.PdfContentEngine

class AppContainer(application: Application) {
    val database: AppDatabase by lazy { AppDatabase.getInstance(application) }
    val repository: DocumentRepository by lazy {
        DocumentRepository(application, database.documentDao())
    }
    val pdfEngine: PdfContentEngine by lazy { PdfContentEngine(application) }
    val ocrEngine: OcrEngine by lazy { OcrEngine(application) }
    val ocrModelManager: OcrModelManager by lazy { OcrModelManager(application) }
    val docxEngine: DocxEngine by lazy { DocxEngine(application) }
    val imageToPdfEngine: ImageToPdfEngine by lazy { ImageToPdfEngine(application) }
}

class SmartPdfApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // Automatically download lightweight OCR models from official sources on app launch
        container.ocrModelManager.autoStartIfNeeded()
    }
}
