package com.mediagrab.app.ui

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun humanBytes(value: Long): String {
    if (value <= 0) return "?"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var v = value.toDouble()
    var i = 0
    while (v >= 1024 && i < units.lastIndex) { v /= 1024; i++ }
    return if (i == 0) "$value B" else String.format(Locale.US, "%.1f %s", v, units[i])
}

fun formatDuration(totalSec: Int): String {
    if (totalSec <= 0) return "duration unknown"
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.US, "%d:%02d", m, s)
}

fun formatDate(millis: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(millis))
