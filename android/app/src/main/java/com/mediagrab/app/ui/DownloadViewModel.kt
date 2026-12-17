package com.mediagrab.app.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mediagrab.app.Accounts
import com.mediagrab.app.data.DownloadManager
import com.mediagrab.app.data.DownloadMode
import com.mediagrab.app.data.DownloadRepository
import com.mediagrab.app.data.MediaGrabPrefs
import com.mediagrab.app.data.MediaInfo
import com.mediagrab.app.data.UpdateChecker
import com.mediagrab.app.data.UpdateInfo
import com.mediagrab.app.data.UpdateDownloader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * UI-facing state holder. Survives rotation/recreation (unlike the old
 * activity-bound coroutine + direct widget access). All engine work is
 * delegated to DownloadManager/DownloadRepository.
 */
class DownloadViewModel(app: Application) : AndroidViewModel(app) {

    init {
        DownloadManager.init(app)
        // NOTE: do NOT call checkForUpdate() here - this init block runs before
        // the StateFlow properties below are initialized (init-order NPE, v2.2.0 crash).
        // The startup update check lives in the second init block further down.
    }

    val items = DownloadManager.items
    val engineReady = DownloadManager.engineReady
    val engineVersion = DownloadManager.engineVersion
    val engineStatus = DownloadManager.engineStatus
    val updating = DownloadManager.updating
    val logs = DownloadManager.logs

    private val _preview = MutableStateFlow<MediaInfo?>(null)
    val preview: StateFlow<MediaInfo?> = _preview.asStateFlow()

    private val _previewLoading = MutableStateFlow(false)
    val previewLoading: StateFlow<Boolean> = _previewLoading.asStateFlow()

    private val _previewError = MutableStateFlow<String?>(null)
    val previewError: StateFlow<String?> = _previewError.asStateFlow()

    private val _previewFormats = MutableStateFlow<List<Pair<String, String>>>(emptyList())
    val previewFormats: StateFlow<List<Pair<String, String>>> = _previewFormats.asStateFlow()

    fun preview(url: String, referer: String? = null) {
        val clean = url.trim().let { if (it.contains("://")) it else "https://$it" }
        _previewLoading.value = true
        _previewError.value = null
        viewModelScope.launch {
            try {
                val info = DownloadManager.fetchInfo(clean, referer?.trim()?.takeIf { it.isNotEmpty() })
                _preview.value = info
                _previewFormats.value = DownloadRepository.curatedSelectors(info)
                DownloadManager.log("Preview: ${info.title}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _previewError.value = e.message ?: e.toString()
                _preview.value = null
                _previewFormats.value = emptyList()
                DownloadManager.log("Preview failed: ${e.message}")
            } finally {
                _previewLoading.value = false
            }
        }
    }

    fun clearPreviewError() { _previewError.value = null }

    // --- app update popup state ---
    private val _updateInfo = MutableStateFlow<UpdateInfo?>(null)
    val updateInfo: StateFlow<UpdateInfo?> = _updateInfo.asStateFlow()

    private val _updateChecking = MutableStateFlow(false)
    val updateChecking: StateFlow<Boolean> = _updateChecking.asStateFlow()

    private val _updateStatus = MutableStateFlow<String?>(null)
    val updateStatus: StateFlow<String?> = _updateStatus.asStateFlow()

    init {
        // Runs AFTER all properties above are initialized (textual order) - safe to touch StateFlows.
        checkForUpdate(manual = false) // quiet popup on launch when a newer release exists
    }

    fun checkForUpdate(manual: Boolean) {
        if (_updateChecking.value) return
        _updateChecking.value = true
        _updateStatus.value = "Checking for updates…"
        viewModelScope.launch {
            try {
                val info = UpdateChecker.check(getApplication())
                val dismissed = MediaGrabPrefs.dismissedUpdateVersion(getApplication())
                when {
                    info == null -> {
                        _updateStatus.value = "You're up to date."
                        _updateInfo.value = null
                    }
                    !manual && info.versionName == dismissed -> {
                        _updateStatus.value = "You're up to date."
                        _updateInfo.value = null
                    }
                    else -> {
                        _updateInfo.value = info
                        _updateStatus.value = "Version ${info.versionName} is available."
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Offline / no repo configured yet: stay silent (manual checks explain themselves).
                _updateStatus.value = "Couldn't check for updates right now."
                DownloadManager.log("Update check failed: ${e.message}")
            } finally {
                _updateChecking.value = false
            }
        }
    }

    fun dismissUpdate(version: String) {
        MediaGrabPrefs.setDismissedUpdateVersion(getApplication(), version)
        _updateInfo.value = null
    }

    // --- in-app APK download (no browser/GitHub redirect) ---
    private val _updateDownloading = MutableStateFlow(false)
    val updateDownloading: StateFlow<Boolean> = _updateDownloading.asStateFlow()

    private val _updateDlProgress = MutableStateFlow<Float?>(null)
    val updateDlProgress: StateFlow<Float?> = _updateDlProgress.asStateFlow()

    private val _updateDownloadedVersion = MutableStateFlow<String?>(null)
    val updateDownloadedVersion: StateFlow<String?> = _updateDownloadedVersion.asStateFlow()

    private var updateJob: Job? = null

    fun downloadUpdate() {
        val info = _updateInfo.value ?: return
        if (_updateDownloading.value) return
        updateJob = viewModelScope.launch {
            _updateDownloading.value = true
            _updateDlProgress.value = 0f
            try {
                UpdateDownloader.downloadApk(getApplication(), info.downloadUrl, info.versionName) { p ->
                    _updateDlProgress.value = p
                }
                _updateDownloadedVersion.value = info.versionName
                _updateStatus.value = "Update downloaded — tap Install to finish."
                DownloadManager.log("Update ${info.versionName} downloaded inside app.")
            } catch (e: CancellationException) {
                _updateStatus.value = "Update download cancelled."
                throw e
            } catch (e: Throwable) {
                _updateStatus.value = "Update download failed: ${e.message}"
                DownloadManager.log("Update download failed: ${e.message}")
            } finally {
                _updateDownloading.value = false
            }
        }
    }

    fun cancelUpdateDownload() {
        updateJob?.cancel()
    }

    fun downloadedApk(): java.io.File? {
        val v = _updateDownloadedVersion.value ?: return null
        return java.io.File(UpdateDownloader.updateDir(getApplication()), "MediaGrab-$v.apk")
            .takeIf { it.isFile }
    }

    fun enqueue(
        url: String,
        mode: DownloadMode,
        playlist: Boolean,
        titleOverride: String?,
        thumbnailOverride: String?,
        formatLabel: String?,
        formatSelector: String?,
        referer: String? = null,
    ) {
        val clean = url.trim().let { if (it.contains("://")) it else "https://$it" }
        DownloadManager.enqueue(clean, titleOverride, thumbnailOverride, mode, playlist, formatLabel, formatSelector,
            referer?.trim()?.takeIf { it.isNotEmpty() })
    }

    fun cancelCurrent() = DownloadManager.cancelCurrent()
    fun removeItem(id: Long) = DownloadManager.remove(id)
    fun clearFinished() = DownloadManager.clearFinished()
    fun updateEngine() = DownloadManager.updateEngine()

    suspend fun importCookiesBlocking(uri: Uri): Int = withContext(Dispatchers.IO) {
        val ctx = getApplication<Application>()
        ctx.contentResolver.openInputStream(uri)?.use { input ->
            Accounts.importGenericCookies(ctx, input)
        } ?: 0
    }

    fun downloadDirPath(): String = DownloadRepository.downloadDir(getApplication()).absolutePath
}
