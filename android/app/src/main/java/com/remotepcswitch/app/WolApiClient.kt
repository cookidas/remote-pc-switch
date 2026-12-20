package com.remotepcswitch.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class DeviceStatus(
    val deviceId: String,
    val name: String,
    val pcOnline: Boolean,
    val espOnline: Boolean,
    val espMode: String?,
    val espRssi: Int?,
    val espIp: String?,
    val espLastSeenAt: Long,
    val pcLastCheckedAt: Long,
    val pendingAction: String?,
    val lastCommandAt: Long?,
    val lastCommandAction: String?,
    val lastCommandResult: String?,
    val serverTime: Long,
)

data class CommandResponse(
    val commandId: String,
    val action: String,
    val espOnline: Boolean,
    val pcOnline: Boolean,
)

object WolApiClient {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(8, TimeUnit.SECONDS)
        .build()

    suspend fun fetchStatus(config: WolConfig): Result<DeviceStatus> = withContext(Dispatchers.IO) {
        if (!config.isConfigured) {
            return@withContext Result.failure(IllegalStateException("설정에서 Worker URL과 API 토큰을 먼저 입력해 주세요."))
        }

        val baseUrl = config.normalizedUrl.toHttpUrlOrNull()
            ?: return@withContext Result.failure(IllegalArgumentException("올바른 HTTPS URL이 아닙니다."))

        val url = baseUrl.newBuilder()
            .addPathSegments("api/status")
            .addQueryParameter("deviceId", config.deviceId)
            .build()

        val request = Request.Builder()
            .url(url)
            .get()
            .header("Authorization", "Bearer ${config.appToken.trim()}")
            .build()

        try {
            client.newCall(request).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@withContext Result.failure(IOException(formatHttpError(response.code, rawBody)))
                }
                val json = JSONObject(rawBody)
                val pendingObj = json.optJSONObject("pendingCommand")
                Result.success(
                    DeviceStatus(
                        deviceId = json.optString("deviceId", config.deviceId),
                        name = json.optString("name", "My PC"),
                        pcOnline = json.optBoolean("pcOnline", false),
                        espOnline = json.optBoolean("espOnline", false),
                        espMode = json.optString("espMode").takeIf { it.isNotBlank() && it != "null" },
                        espRssi = if (json.isNull("espRssi")) null else json.optInt("espRssi"),
                        espIp = json.optString("espIp").takeIf { it.isNotBlank() && it != "null" },
                        espLastSeenAt = json.optLong("espLastSeenAt", 0L),
                        pcLastCheckedAt = json.optLong("pcLastCheckedAt", 0L),
                        pendingAction = pendingObj?.optString("action")?.takeIf { it.isNotBlank() },
                        lastCommandAt = if (json.isNull("lastCommandAt")) null else json.optLong("lastCommandAt"),
                        lastCommandAction = json.optString("lastCommandAction").takeIf { it.isNotBlank() && it != "null" },
                        lastCommandResult = json.optString("lastCommandResult").takeIf { it.isNotBlank() && it != "null" },
                        serverTime = json.optLong("serverTime", System.currentTimeMillis()),
                    ),
                )
            }
        } catch (e: Exception) {
            Result.failure(IOException("네트워크 오류: ${e.message ?: "연결 실패"}", e))
        }
    }

    suspend fun sendCommand(config: WolConfig, action: String = "wake"): Result<CommandResponse> =
        withContext(Dispatchers.IO) {
            if (!config.isConfigured) {
                return@withContext Result.failure(IllegalStateException("설정에서 Worker URL과 API 토큰을 먼저 입력해 주세요."))
            }

            val baseUrl = config.normalizedUrl.toHttpUrlOrNull()
                ?: return@withContext Result.failure(IllegalArgumentException("올바른 HTTPS URL이 아닙니다."))

            val path = if (action == "wake") "api/wake" else "api/command"
            val url = baseUrl.newBuilder()
                .addPathSegments(path)
                .build()

            val payload = JSONObject().apply {
                put("deviceId", config.deviceId)
                put("action", action)
            }

            val request = Request.Builder()
                .url(url)
                .post(payload.toString().toRequestBody(jsonMediaType))
                .header("Authorization", "Bearer ${config.appToken.trim()}")
                .build()

            try {
                client.newCall(request).execute().use { response ->
                    val rawBody = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        return@withContext Result.failure(IOException(formatHttpError(response.code, rawBody)))
                    }
                    val json = JSONObject(rawBody)
                    Result.success(
                        CommandResponse(
                            commandId = json.optString("commandId", ""),
                            action = json.optString("action", action),
                            espOnline = json.optBoolean("espOnline", false),
                            pcOnline = json.optBoolean("pcOnline", false),
                        ),
                    )
                }
            } catch (e: Exception) {
                Result.failure(IOException("네트워크 오류: ${e.message ?: "요청 실패"}", e))
            }
        }

    private fun formatHttpError(code: Int, rawBody: String): String {
        return when (code) {
            401 -> "인증 실패 (401): APP_API_TOKEN을 확인해 주세요."
            404 -> "API 경로를 찾을 수 없습니다 (404): Worker URL을 확인해 주세요."
            else -> "서버 오류 ($code): ${rawBody.take(120)}"
        }
    }
}
