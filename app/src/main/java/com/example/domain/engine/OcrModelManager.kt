package com.example.domain.engine

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.example.core.util.SafFileHelper
import com.google.android.gms.common.moduleinstall.InstallStatusListener
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest
import com.google.android.gms.common.moduleinstall.ModuleInstallStatusUpdate
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

sealed interface OcrModelStatus {
    data object Checking : OcrModelStatus
    data object NotInstalled : OcrModelStatus
    data class Downloading(val progressPercent: Int? = null) : OcrModelStatus
    data object Ready : OcrModelStatus
    data class Error(val message: String) : OcrModelStatus
}

data class OcrModelsState(
    val english: OcrModelStatus = OcrModelStatus.Checking,
    val hindi: OcrModelStatus = OcrModelStatus.Checking,
    val bengali: OcrModelStatus = OcrModelStatus.Checking,
) {
    val isAnyDownloading: Boolean
        get() = english is OcrModelStatus.Downloading ||
            hindi is OcrModelStatus.Downloading ||
            bengali is OcrModelStatus.Downloading

    val isAllReady: Boolean
        get() = english is OcrModelStatus.Ready &&
            hindi is OcrModelStatus.Ready &&
            bengali is OcrModelStatus.Ready

    val hasAnyError: Boolean
        get() = english is OcrModelStatus.Error ||
            hindi is OcrModelStatus.Error ||
            bengali is OcrModelStatus.Error

    val combinedProgress: Float?
        get() {
            val active = listOf(english, hindi, bengali).filterIsInstance<OcrModelStatus.Downloading>()
            if (active.isEmpty()) return null
            val percents = active.mapNotNull { it.progressPercent }
            return if (percents.isEmpty()) null else (percents.average().toFloat() / 100f).coerceIn(0f, 1f)
        }
}

/**
 * Automatically checks and downloads unbundled OCR engine models from their official
 * sources after app installation so the APK stays lightweight while OCR works offline
 * once fetched:
 * - English / Latin: Google Play Services ML Kit (`ocr` module)
 * - Hindi / Devanagari: Google Play Services ML Kit (`ocr_devanagari` module)
 * - Bengali: Official Tesseract `tessdata_fast` (`ben.traineddata`, ~836 KB)
 *
 * Only non-executable data/model files and Play Services modules are downloaded
 * (never dynamic `.dex`/`.jar`/`.so` code).
 */
class OcrModelManager(private val context: Context) {

    companion object {
        private const val OFFICIAL_BEN_TRAINEDDATA_URL =
            "https://github.com/tesseract-ocr/tessdata_fast/raw/main/ben.traineddata"
        private const val MIN_VALID_TRAINEDDATA_BYTES = 50_000L
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 30_000
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val benDownloadInFlight = AtomicBoolean(false)
    private val enDownloadInFlight = AtomicBoolean(false)
    private val hiDownloadInFlight = AtomicBoolean(false)

    private val _state = MutableStateFlow(OcrModelsState())
    val state: StateFlow<OcrModelsState> = _state.asStateFlow()

    fun isBengaliInstalled(): Boolean {
        val file = SafFileHelper.bengaliTrainedDataFile(context)
        return file.exists() && file.length() > 1024L
    }

    fun markBengaliInstalled() {
        _state.update { it.copy(bengali = OcrModelStatus.Ready) }
    }

    /**
     * Called automatically on app startup. Checks availability of all 3 OCR models
     * and starts downloading any missing ones in the background when connected.
     */
    fun autoStartIfNeeded() {
        scope.launch {
            refreshAndAutoDownload(autoDownload = true)
        }
    }

    fun retryAllMissing() {
        scope.launch {
            refreshAndAutoDownload(autoDownload = true)
        }
    }

    fun refreshStatusOnly() {
        scope.launch {
            refreshAndAutoDownload(autoDownload = false)
        }
    }

    fun downloadBengaliModel() {
        scope.launch {
            ensureBengaliDownloaded()
        }
    }

    private suspend fun refreshAndAutoDownload(autoDownload: Boolean) {
        val online = isNetworkAvailable()

        // 1. Bengali Tesseract traineddata (official tessdata_fast)
        if (isBengaliInstalled()) {
            _state.update { it.copy(bengali = OcrModelStatus.Ready) }
        } else if (autoDownload && online) {
            scope.launch { ensureBengaliDownloaded() }
        } else if (!benDownloadInFlight.get()) {
            _state.update {
                it.copy(
                    bengali = if (autoDownload && !online) {
                        OcrModelStatus.Error("Waiting for internet connection")
                    } else {
                        OcrModelStatus.NotInstalled
                    }
                )
            }
        }

        // 2. English ML Kit (Google Play Services unbundled module)
        scope.launch {
            checkAndMaybeInstallMlKit(
                isDevanagari = false,
                autoDownload = autoDownload,
                online = online,
            )
        }

        // 3. Hindi / Devanagari ML Kit (Google Play Services unbundled module)
        scope.launch {
            checkAndMaybeInstallMlKit(
                isDevanagari = true,
                autoDownload = autoDownload,
                online = online,
            )
        }
    }

    private suspend fun ensureBengaliDownloaded() {
        if (isBengaliInstalled()) {
            _state.update { it.copy(bengali = OcrModelStatus.Ready) }
            return
        }
        if (!isNetworkAvailable()) {
            _state.update { it.copy(bengali = OcrModelStatus.Error("No internet connection")) }
            return
        }
        if (!benDownloadInFlight.compareAndSet(false, true)) return

        _state.update { it.copy(bengali = OcrModelStatus.Downloading(progressPercent = null)) }
        val result = downloadFileFromOfficialSource(
            urlString = OFFICIAL_BEN_TRAINEDDATA_URL,
            targetFile = SafFileHelper.bengaliTrainedDataFile(context),
            tempFile = File(SafFileHelper.tessdataDir(context), "ben.traineddata.tmp"),
            onProgress = { pct ->
                _state.update { it.copy(bengali = OcrModelStatus.Downloading(progressPercent = pct)) }
            },
        )
        benDownloadInFlight.set(false)

        result.onSuccess {
            _state.update { it.copy(bengali = OcrModelStatus.Ready) }
        }.onFailure { err ->
            _state.update {
                it.copy(
                    bengali = OcrModelStatus.Error(
                        err.localizedMessage ?: "Download failed"
                    )
                )
            }
        }
    }

    private suspend fun checkAndMaybeInstallMlKit(
        isDevanagari: Boolean,
        autoDownload: Boolean,
        online: Boolean,
    ) {
        val guard = if (isDevanagari) hiDownloadInFlight else enDownloadInFlight
        fun updateStatus(status: OcrModelStatus) {
            _state.update {
                if (isDevanagari) it.copy(hindi = status) else it.copy(english = status)
            }
        }

        val recognizer: TextRecognizer = try {
            if (isDevanagari) {
                TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build())
            } else {
                TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            }
        } catch (e: Exception) {
            updateStatus(OcrModelStatus.Error(e.localizedMessage ?: "Play Services unavailable"))
            return
        }

        try {
            val moduleInstallClient = ModuleInstall.getClient(context)
            val availability = moduleInstallClient.areModulesAvailable(recognizer).await()
            if (availability.areModulesAvailable()) {
                runCatching { recognizer.close() }
                updateStatus(OcrModelStatus.Ready)
                return
            }

            if (!autoDownload) {
                runCatching { recognizer.close() }
                if (!guard.get()) updateStatus(OcrModelStatus.NotInstalled)
                return
            }

            if (!online) {
                runCatching { recognizer.close() }
                updateStatus(OcrModelStatus.Error("Waiting for internet connection"))
                return
            }

            if (!guard.compareAndSet(false, true)) {
                runCatching { recognizer.close() }
                return
            }
            updateStatus(OcrModelStatus.Downloading(progressPercent = null))

            val listener = object : InstallStatusListener {
                override fun onInstallStatusUpdated(update: ModuleInstallStatusUpdate) {
                    val progress = update.progressInfo?.let { info ->
                        if (info.totalBytesToDownload > 0L) {
                            ((info.bytesDownloaded * 100L) / info.totalBytesToDownload)
                                .toInt()
                                .coerceIn(0, 100)
                        } else {
                            null
                        }
                    }
                    when (update.installState) {
                        ModuleInstallStatusUpdate.InstallState.STATE_COMPLETED -> {
                            updateStatus(OcrModelStatus.Ready)
                            guard.set(false)
                            runCatching { moduleInstallClient.unregisterListener(this) }
                            runCatching { recognizer.close() }
                        }
                        ModuleInstallStatusUpdate.InstallState.STATE_FAILED,
                        ModuleInstallStatusUpdate.InstallState.STATE_CANCELED -> {
                            updateStatus(OcrModelStatus.Error("Model download interrupted"))
                            guard.set(false)
                            runCatching { moduleInstallClient.unregisterListener(this) }
                            runCatching { recognizer.close() }
                        }
                        ModuleInstallStatusUpdate.InstallState.STATE_DOWNLOADING,
                        ModuleInstallStatusUpdate.InstallState.STATE_INSTALLING,
                        ModuleInstallStatusUpdate.InstallState.STATE_PENDING -> {
                            updateStatus(OcrModelStatus.Downloading(progressPercent = progress))
                        }
                        else -> Unit
                    }
                }
            }

            val request = ModuleInstallRequest.newBuilder()
                .addApi(recognizer)
                .setListener(listener)
                .build()

            val response = moduleInstallClient.installModules(request).await()
            if (response.areModulesAlreadyInstalled()) {
                updateStatus(OcrModelStatus.Ready)
                guard.set(false)
                runCatching { moduleInstallClient.unregisterListener(listener) }
                runCatching { recognizer.close() }
            }
            // Otherwise the listener updates progress & closes recognizer on completion/failure.
        } catch (e: Exception) {
            guard.set(false)
            runCatching { recognizer.close() }
            updateStatus(
                OcrModelStatus.Error(
                    e.localizedMessage ?: "Google Play Services required"
                )
            )
        }
    }

    private suspend fun downloadFileFromOfficialSource(
        urlString: String,
        targetFile: File,
        tempFile: File,
        onProgress: (Int?) -> Unit,
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            if (tempFile.exists()) tempFile.delete()

            var currentUrl = urlString
            var connection: HttpURLConnection? = null
            var redirectCount = 0

            try {
                while (redirectCount < 5) {
                    val url = URL(currentUrl)
                    require(url.protocol.equals("https", ignoreCase = true)) {
                        "Only HTTPS official sources are allowed."
                    }
                    val conn = (url.openConnection() as HttpURLConnection).apply {
                        instanceFollowRedirects = true
                        connectTimeout = CONNECT_TIMEOUT_MS
                        readTimeout = READ_TIMEOUT_MS
                        requestMethod = "GET"
                        setRequestProperty("User-Agent", "SmartPdfEditor-Android/1.0")
                    }
                    val code = conn.responseCode
                    if (code in 300..399) {
                        val location = conn.getHeaderField("Location")
                        conn.disconnect()
                        if (location.isNullOrBlank()) {
                            error("Invalid redirect from official model source.")
                        }
                        currentUrl = URL(url, location).toString()
                        redirectCount++
                        continue
                    }
                    connection = conn
                    break
                }

                val activeConn = connection ?: error("Too many redirects while downloading OCR model.")
                val status = activeConn.responseCode
                if (status != HttpURLConnection.HTTP_OK) {
                    error("Server returned HTTP $status")
                }

                val contentType = activeConn.contentType.orEmpty().lowercase()
                if (contentType.contains("text/html")) {
                    error("Unexpected HTML response instead of traineddata file.")
                }

                val totalBytes = activeConn.contentLengthLong
                var downloadedBytes = 0L
                var lastPercent = -1

                BufferedInputStream(activeConn.inputStream, 32 * 1024).use { input ->
                    FileOutputStream(tempFile).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            downloadedBytes += read
                            if (totalBytes > 0L) {
                                val pct = ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
                                if (pct != lastPercent) {
                                    lastPercent = pct
                                    onProgress(pct)
                                }
                            }
                        }
                        output.flush()
                    }
                }

                if (tempFile.length() < MIN_VALID_TRAINEDDATA_BYTES) {
                    tempFile.delete()
                    error("Downloaded ben.traineddata file appears incomplete.")
                }

                // Atomic swap into final tessdata location
                if (targetFile.exists()) targetFile.delete()
                if (!tempFile.renameTo(targetFile)) {
                    tempFile.copyTo(targetFile, overwrite = true)
                    tempFile.delete()
                }
                targetFile
            } finally {
                connection?.disconnect()
            }
        }
    }

    private fun isNetworkAvailable(): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            false
        }
    }
}
