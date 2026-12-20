package com.remotepcswitch.app

import android.content.Context

data class WolConfig(
    val workerUrl: String,
    val appToken: String,
    val deviceId: String,
) {
    val normalizedUrl: String
        get() = workerUrl.trim().trimEnd('/')

    val isConfigured: Boolean
        get() = normalizedUrl.startsWith("https://") && appToken.trim().length >= 8
}

object ConfigStore {
    private const val PREF_NAME = "remote_pc_switch_prefs"
    private const val KEY_WORKER_URL = "worker_url"
    private const val KEY_APP_TOKEN = "app_token"
    private const val KEY_DEVICE_ID = "device_id"
    private const val KEY_CACHED_STATUS = "cached_status_text"
    private const val KEY_CACHED_STATUS_COLOR = "cached_status_color"

    fun load(context: Context): WolConfig {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return WolConfig(
            workerUrl = prefs.getString(KEY_WORKER_URL, "") ?: "",
            appToken = prefs.getString(KEY_APP_TOKEN, "") ?: "",
            deviceId = prefs.getString(KEY_DEVICE_ID, "main-pc") ?: "main-pc",
        )
    }

    fun save(context: Context, config: WolConfig) {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_WORKER_URL, config.normalizedUrl)
            .putString(KEY_APP_TOKEN, config.appToken.trim())
            .putString(KEY_DEVICE_ID, config.deviceId.trim().ifEmpty { "main-pc" })
            .apply()
    }

    fun saveCachedWidgetState(context: Context, statusText: String, colorInt: Int) {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_CACHED_STATUS, statusText)
            .putInt(KEY_CACHED_STATUS_COLOR, colorInt)
            .apply()
    }

    fun loadCachedWidgetState(context: Context): Pair<String, Int> {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val text = prefs.getString(KEY_CACHED_STATUS, "상태 확인 전") ?: "상태 확인 전"
        val color = prefs.getInt(KEY_CACHED_STATUS_COLOR, 0xFF94A3B8.toInt())
        return text to color
    }
}
