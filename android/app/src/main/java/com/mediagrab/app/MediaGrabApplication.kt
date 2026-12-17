package com.mediagrab.app

import android.app.Application
import android.os.Environment
import com.mediagrab.app.data.DownloadManager
import java.io.File
import java.util.Date

/**
 * Process entry point. Installs a crash recorder FIRST (so even activity
 * class-loading failures are captured), then starts engine init on a
 * background coroutine via DownloadManager.
 *
 * Crash reports land in:
 *  - filesDir/crash-log.txt            (private)
 *  - Download/MediaGrab/crash-log.txt  (visible in Files app - send this one)
 */
class MediaGrabApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try { writeCrash(thread, error) } catch (_: Throwable) { }
            if (previous != null) {
                previous.uncaughtException(thread, error)
            } else {
                android.os.Process.killProcess(android.os.Process.myPid())
                kotlin.system.exitProcess(10)
            }
        }
        DownloadManager.init(this)
    }

    private fun writeCrash(thread: Thread, error: Throwable) {
        val text = buildString {
            append("MediaGrab crash report\n")
            append("Time: ${Date()}\n")
            append("Thread: ${thread.name}\n\n")
            append(error.stackTraceToString())
        }
        try { File(filesDir, "crash-log.txt").writeText(text) } catch (_: Throwable) { }
        try {
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "MediaGrab"
            ).apply { mkdirs() }
            File(dir, "crash-log.txt").writeText(text)
        } catch (_: Throwable) { }
    }
}
