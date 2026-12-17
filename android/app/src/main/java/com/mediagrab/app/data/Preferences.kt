package com.mediagrab.app.data

import android.content.Context

/** Tiny SharedPreferences wrapper for user toggles (no DataStore ceremony needed at this size). */
object MediaGrabPrefs {
    private const val FILE = "mediagrab_prefs"
    private const val KEY_AUTO_SAVE_LOGIN = "auto_save_login"

    fun autoSaveLogin(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_SAVE_LOGIN, true)

    fun setAutoSaveLogin(context: Context, value: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_AUTO_SAVE_LOGIN, value).apply()
    }

    private const val KEY_DISMISSED_UPDATE = "dismissed_update_version"

    fun dismissedUpdateVersion(context: Context): String =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getString(KEY_DISMISSED_UPDATE, "") ?: ""

    fun setDismissedUpdateVersion(context: Context, version: String) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putString(KEY_DISMISSED_UPDATE, version).apply()
    }
}
