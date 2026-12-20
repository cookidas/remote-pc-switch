package com.remotepcswitch.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.RemoteViews
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class WolWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        val (cachedText, cachedColor) = ConfigStore.loadCachedWidgetState(context)
        for (appWidgetId in appWidgetIds) {
            appWidgetManager.updateAppWidget(
                appWidgetId,
                buildRemoteViews(context, cachedText, cachedColor),
            )
        }
        refreshAllWidgetsAsync(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            ACTION_WAKE -> {
                val pendingResult = goAsync()
                widgetScope.launch {
                    try {
                        handleWakeFromWidget(context)
                    } finally {
                        pendingResult.finish()
                    }
                }
            }

            ACTION_REFRESH -> {
                val pendingResult = goAsync()
                widgetScope.launch {
                    try {
                        updateAllWidgets(context, "확인 중...", COLOR_MUTED)
                        refreshStatusAndRender(context, showToastOnError = true)
                    } finally {
                        pendingResult.finish()
                    }
                }
            }
        }
    }

    private suspend fun handleWakeFromWidget(context: Context) {
        val config = ConfigStore.load(context)
        if (!config.isConfigured) {
            updateAllWidgets(context, "앱에서 먼저 설정 필요", COLOR_WARN)
            showToast(context, "앱을 열어 Worker URL과 토큰을 설정해 주세요.")
            return
        }

        updateAllWidgets(context, "켜기 신호 전송 중...", COLOR_ACCENT)
        val result = WolApiClient.sendCommand(config, action = "wake")
        result.onSuccess { resp ->
            val msg = when {
                resp.pcOnline -> "PC가 이미 켜져 있습니다."
                !resp.espOnline -> "켜기 예약됨 (ESP32 오프라인 상태)"
                else -> "PC 켜기 신호 전송 완료!"
            }
            updateAllWidgets(
                context,
                if (resp.pcOnline) "● PC 켜짐" else "켜기 신호 전송됨...",
                if (resp.pcOnline) COLOR_ONLINE else COLOR_ACCENT,
            )
            showToast(context, msg)

            // Wait briefly for ESP32 poll cycle, then refresh status
            delay(6000)
            refreshStatusAndRender(context, showToastOnError = false)
        }.onFailure { err ->
            updateAllWidgets(context, "전송 실패", COLOR_ERROR)
            showToast(context, err.message ?: "전송 실패")
        }
    }

    private suspend fun refreshStatusAndRender(context: Context, showToastOnError: Boolean) {
        val config = ConfigStore.load(context)
        if (!config.isConfigured) {
            updateAllWidgets(context, "앱에서 설정 필요", COLOR_WARN)
            return
        }

        val result = WolApiClient.fetchStatus(config)
        result.onSuccess { status ->
            val (text, color) = formatWidgetStatus(status)
            ConfigStore.saveCachedWidgetState(context, text, color)
            updateAllWidgets(context, text, color)
        }.onFailure { err ->
            updateAllWidgets(context, "연결 오류", COLOR_ERROR)
            if (showToastOnError) {
                showToast(context, err.message ?: "상태 확인 실패")
            }
        }
    }

    private fun refreshAllWidgetsAsync(context: Context) {
        val pendingResult = goAsync()
        widgetScope.launch {
            try {
                refreshStatusAndRender(context, showToastOnError = false)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_WAKE = "com.remotepcswitch.app.ACTION_WAKE"
        const val ACTION_REFRESH = "com.remotepcswitch.app.ACTION_REFRESH"

        private const val COLOR_ONLINE = 0xFF22C55E.toInt()
        private const val COLOR_OFFLINE = 0xFF94A3B8.toInt()
        private const val COLOR_WARN = 0xFFF59E0B.toInt()
        private const val COLOR_ERROR = 0xFFEF4444.toInt()
        private const val COLOR_ACCENT = 0xFF38BDF8.toInt()
        private const val COLOR_MUTED = 0xFFCBD5E1.toInt()

        private val widgetScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        fun formatWidgetStatus(status: DeviceStatus): Pair<String, Int> {
            return when {
                !status.espOnline -> "● ESP32 오프라인" to COLOR_WARN
                status.pcOnline -> "● PC 켜짐" to COLOR_ONLINE
                else -> "● PC 꺼짐" to COLOR_OFFLINE
            }
        }

        fun pushStatusToWidgets(context: Context, status: DeviceStatus) {
            val (text, color) = formatWidgetStatus(status)
            ConfigStore.saveCachedWidgetState(context, text, color)
            updateAllWidgets(context, text, color)
        }

        fun updateAllWidgets(context: Context, statusText: String, statusColor: Int) {
            val manager = AppWidgetManager.getInstance(context)
            val component = ComponentName(context, WolWidgetProvider::class.java)
            val ids = manager.getAppWidgetIds(component)
            if (ids.isEmpty()) return
            val views = buildRemoteViews(context, statusText, statusColor)
            for (id in ids) {
                manager.updateAppWidget(id, views)
            }
        }

        private fun buildRemoteViews(
            context: Context,
            statusText: String,
            statusColor: Int,
        ): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_wol)
            views.setTextViewText(R.id.widget_status_text, statusText)
            views.setTextColor(R.id.widget_status_text, statusColor)

            val openAppIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val openAppPending = PendingIntent.getActivity(
                context,
                100,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            views.setOnClickPendingIntent(R.id.widget_root, openAppPending)

            val wakeIntent = Intent(context, WolWidgetProvider::class.java).apply {
                action = ACTION_WAKE
            }
            val wakePending = PendingIntent.getBroadcast(
                context,
                101,
                wakeIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            views.setOnClickPendingIntent(R.id.widget_btn_wake, wakePending)

            val refreshIntent = Intent(context, WolWidgetProvider::class.java).apply {
                action = ACTION_REFRESH
            }
            val refreshPending = PendingIntent.getBroadcast(
                context,
                102,
                refreshIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            views.setOnClickPendingIntent(R.id.widget_btn_refresh, refreshPending)

            return views
        }

        private fun showToast(context: Context, message: String) {
            Handler(Looper.getMainLooper()).post {
                Toast.makeText(context.applicationContext, message, Toast.LENGTH_SHORT).show()
            }
        }
    }
}
