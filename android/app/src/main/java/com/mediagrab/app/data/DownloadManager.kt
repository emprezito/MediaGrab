package com.mediagrab.app.data

import android.content.Context
import com.mediagrab.app.service.DownloadService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

enum class DownloadState { QUEUED, DOWNLOADING, DONE, FAILED, CANCELLED }

data class DownloadItem(
    val id: Long,
    val url: String,
    val title: String,
    val thumbnail: String? = null,
    val modeLabel: String,
    val state: DownloadState = DownloadState.QUEUED,
    val progress: Float? = null, // 0..1, null = indeterminate/unknown
    val status: String = "Queued",
    val error: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
)

private data class Pending(
    val itemId: Long,
    val url: String,
    val mode: DownloadMode,
    val playlist: Boolean,
    val formatSelector: String?,
    val referer: String?,
)

/**
 * Process-wide download queue. Owns the engine lifecycle so downloads survive
 * activity recreation; DownloadService (foreground) keeps the process alive
 * while the queue is non-empty. One download runs at a time (phone-friendly).
 */
object DownloadManager {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val readyDeferred = CompletableDeferred<Unit>()
    private val idSeq = AtomicLong(1)

    private var appContext: Context? = null
    private val lock = Any()
    private val pending = ArrayDeque<Pending>()
    private var processing = false
    @Volatile private var currentId: Long? = null
    private val cancelledIds = mutableSetOf<Long>()

    private val _items = MutableStateFlow<List<DownloadItem>>(emptyList())
    val items: StateFlow<List<DownloadItem>> = _items.asStateFlow()

    private val _engineReady = MutableStateFlow(false)
    val engineReady: StateFlow<Boolean> = _engineReady.asStateFlow()

    private val _engineVersion = MutableStateFlow("?")
    val engineVersion: StateFlow<String> = _engineVersion.asStateFlow()

    private val _engineStatus = MutableStateFlow("Initialising yt-dlp engine...")
    val engineStatus: StateFlow<String> = _engineStatus.asStateFlow()

    private val _updating = MutableStateFlow(false)
    val updating: StateFlow<Boolean> = _updating.asStateFlow()

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    fun log(message: String) {
        _logs.value = (_logs.value + message).takeLast(200)
    }

    fun init(context: Context) {
        val ctx = context.applicationContext
        if (appContext != null) return
        appContext = ctx
        scope.launch {
            try {
                DownloadRepository.init(ctx)
                _engineVersion.value = DownloadRepository.version(ctx)
                _engineReady.value = true
                _engineStatus.value = "Ready. yt-dlp ${_engineVersion.value}"
                log("Engine ready (yt-dlp ${_engineVersion.value})")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _engineStatus.value = "Engine init failed: ${e.message}"
                log("Init failed: ${e.message}")
            } finally {
                if (!readyDeferred.isCompleted) readyDeferred.complete(Unit)
            }
        }
    }

    suspend fun fetchInfo(url: String, referer: String? = null): MediaInfo {
        val ctx = appContext ?: throw IllegalStateException("DownloadManager not initialised")
        readyDeferred.await()
        return DownloadRepository.fetchInfo(ctx, url, referer)
    }

    fun updateEngine() {
        val ctx = appContext ?: return
        if (_updating.value) return
        _updating.value = true
        _engineStatus.value = "Updating yt-dlp..."
        scope.launch {
            try {
                val msg = DownloadRepository.updateEngine(ctx)
                _engineVersion.value = DownloadRepository.version(ctx)
                _engineStatus.value = msg
                log(msg)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _engineStatus.value = "Update failed: ${e.message}"
                log("Update failed: ${e.message}")
            } finally {
                _updating.value = false
            }
        }
    }

    fun enqueue(
        url: String,
        title: String?,
        thumbnail: String?,
        mode: DownloadMode,
        playlist: Boolean,
        formatLabel: String?,
        formatSelector: String?,
        referer: String? = null,
    ): Long {
        val ctx = appContext ?: throw IllegalStateException("DownloadManager not initialised")
        val id = idSeq.getAndIncrement()
        val displayTitle = title?.takeIf { it.isNotBlank() } ?: url
        val item = DownloadItem(
            id = id,
            url = url,
            title = displayTitle,
            thumbnail = thumbnail,
            modeLabel = formatLabel ?: mode.label,
        )
        synchronized(lock) {
            _items.value = _items.value + item
            pending.addLast(Pending(id, url, mode, playlist, formatSelector, referer))
        }
        log("Queued: $url [${item.modeLabel}]")
        try { DownloadService.start(ctx) } catch (e: Exception) { log("Could not start download service: ${e.message}") }
        processNext()
        return id
    }

    fun cancelCurrent() {
        val id = currentId ?: return
        synchronized(lock) { cancelledIds.add(id) }
        updateItem(id) { it.copy(status = "Cancelling...") }
        DownloadRepository.cancel()
        log("Cancelling download $id...")
    }

    fun remove(id: Long) {
        synchronized(lock) {
            pending.removeAll { it.itemId == id }
            _items.value = _items.value.filterNot { it.id == id }
        }
    }

    fun clearFinished() {
        synchronized(lock) {
            _items.value = _items.value.filter {
                it.state == DownloadState.QUEUED || it.state == DownloadState.DOWNLOADING
            }
        }
    }

    fun currentItem(): DownloadItem? = _items.value.firstOrNull { it.id == currentId }

    private fun updateItem(id: Long, transform: (DownloadItem) -> DownloadItem) {
        synchronized(lock) {
            _items.value = _items.value.map { if (it.id == id) transform(it) else it }
        }
    }

    private fun processNext() {
        synchronized(lock) {
            if (processing) return
            processing = true
        }
        scope.launch {
            try {
                readyDeferred.await()
                while (true) {
                    val next = synchronized(lock) {
                        if (pending.isEmpty()) null else pending.removeFirst()
                    } ?: break
                    currentId = next.itemId
                    updateItem(next.itemId) {
                        it.copy(state = DownloadState.DOWNLOADING, status = "Starting...", progress = null)
                    }
                    val ctx = appContext ?: break
                    try {
                        val out = DownloadRepository.download(
                            ctx, next.url, next.mode, next.playlist, next.formatSelector,
                            referer = next.referer,
                        ) { progress, line ->
                            updateItem(next.itemId) {
                                it.copy(
                                    progress = progress?.let { p -> (p / 100f).coerceIn(0f, 1f) },
                                    status = line.take(140).ifBlank { it.status },
                                )
                            }
                            if (line.length in 1..299) log(line)
                        }
                        val wasCancelled = synchronized(lock) { cancelledIds.remove(next.itemId) }
                        if (wasCancelled) {
                            updateItem(next.itemId) { it.copy(state = DownloadState.CANCELLED, status = "Cancelled", progress = null) }
                        } else {
                            updateItem(next.itemId) {
                                it.copy(state = DownloadState.DONE, status = "Finished", progress = 1f)
                            }
                            if (out.isNotBlank()) log(out.takeLast(1000))
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        val wasCancelled = synchronized(lock) { cancelledIds.remove(next.itemId) }
                        if (wasCancelled) {
                            updateItem(next.itemId) { it.copy(state = DownloadState.CANCELLED, status = "Cancelled", progress = null) }
                        } else {
                            updateItem(next.itemId) {
                                it.copy(
                                    state = DownloadState.FAILED,
                                    status = "Failed",
                                    error = e.message ?: e.toString(),
                                    progress = null,
                                )
                            }
                            log("ERROR: ${e.message}")
                        }
                    } finally {
                        currentId = null
                    }
                }
            } finally {
                synchronized(lock) { processing = false }
                val ctx = appContext
                if (ctx != null) {
                    val more = synchronized(lock) { pending.isNotEmpty() }
                    if (!more) DownloadService.stop(ctx)
                }
            }
        }
    }
}
