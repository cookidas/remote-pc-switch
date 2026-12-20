package com.remotepcswitch.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val AppDarkColors = darkColorScheme(
    primary = Color(0xFF38BDF8),
    onPrimary = Color(0xFF082F49),
    secondary = Color(0xFF22C55E),
    background = Color(0xFF0B1120),
    surface = Color(0xFF111827),
    surfaceVariant = Color(0xFF1E293B),
    onBackground = Color(0xFFF8FAFC),
    onSurface = Color(0xFFF8FAFC),
    onSurfaceVariant = Color(0xFF94A3B8),
    error = Color(0xFFEF4444),
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = AppDarkColors) {
                WolMainScreen()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WolMainScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var config by remember { mutableStateOf(ConfigStore.load(context)) }
    var status by remember { mutableStateOf<DeviceStatus?>(null) }
    var isLoading by remember { mutableStateOf(false) }
    var isSendingCommand by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var showSettingsDialog by remember { mutableStateOf(!config.isConfigured) }
    var showForceOffConfirm by remember { mutableStateOf(false) }

    fun refreshStatus(silent: Boolean = false) {
        if (!config.isConfigured) {
            errorMessage = null
            status = null
            return
        }
        scope.launch {
            if (!silent) isLoading = true
            val res = WolApiClient.fetchStatus(config)
            res.onSuccess { fetched ->
                status = fetched
                errorMessage = null
                WolWidgetProvider.pushStatusToWidgets(context, fetched)
            }.onFailure { err ->
                errorMessage = err.message ?: "상태를 가져오지 못했습니다."
            }
            if (!silent) isLoading = false
        }
    }

    fun triggerCommand(action: String) {
        scope.launch {
            isSendingCommand = true
            val res = WolApiClient.sendCommand(config, action = action)
            res.onSuccess { resp ->
                val msg = when {
                    action == "wake" && resp.pcOnline -> "PC가 이미 켜져 있습니다."
                    action == "wake" && !resp.espOnline -> "켜기 명령을 예약했지만 ESP32가 오프라인입니다."
                    action == "wake" -> "PC 켜기 신호를 전송했습니다. (최대 5초 내 동작)"
                    else -> "강제 종료 신호를 전송했습니다. (전원 버튼 5초 누름)"
                }
                snackbarHostState.showSnackbar(msg)
                // Poll a few times so UI reflects ESP32 ACK / boot state quickly
                repeat(3) {
                    delay(4000)
                    val poll = WolApiClient.fetchStatus(config)
                    poll.onSuccess { fetched ->
                        status = fetched
                        errorMessage = null
                        WolWidgetProvider.pushStatusToWidgets(context, fetched)
                    }
                }
            }.onFailure { err ->
                snackbarHostState.showSnackbar(err.message ?: "명령 전송에 실패했습니다.")
            }
            isSendingCommand = false
        }
    }

    LaunchedEffect(config) {
        if (config.isConfigured) {
            refreshStatus()
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = status?.name ?: "Remote PC Switch",
                        fontWeight = FontWeight.Bold,
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
                actions = {
                    IconButton(onClick = { refreshStatus() }, enabled = !isLoading) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "새로고침")
                    }
                    IconButton(onClick = { showSettingsDialog = true }) {
                        Icon(Icons.Rounded.Settings, contentDescription = "설정")
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 20.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Spacer(modifier = Modifier.height(4.dp))

            // 1. Status Card
            StatusCard(
                isConfigured = config.isConfigured,
                status = status,
                isLoading = isLoading,
                errorMessage = errorMessage,
                onOpenSettings = { showSettingsDialog = true },
            )

            // 2. Primary One-Tap Wake Button
            val pcAlreadyOn = status?.pcOnline == true && status?.espOnline == true
            Button(
                onClick = { triggerCommand("wake") },
                enabled = config.isConfigured && !isSendingCommand && !pcAlreadyOn,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(72.dp),
                shape = RoundedCornerShape(20.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFF0284C7),
                    contentColor = Color.White,
                    disabledContainerColor = Color(0xFF1E293B),
                    disabledContentColor = Color(0xFF64748B),
                ),
            ) {
                if (isSendingCommand) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(24.dp),
                        color = Color.White,
                        strokeWidth = 2.5.dp,
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Text("신호 전송 중...", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                } else {
                    Icon(
                        imageVector = Icons.Rounded.PowerSettingsNew,
                        contentDescription = null,
                        modifier = Modifier.size(28.dp),
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = if (pcAlreadyOn) "PC가 이미 켜져 있습니다" else "PC 켜기",
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            // 3. Hardware GPIO Force-Off (only shown when ESP32 is in GPIO/Hybrid mode)
            val supportsHardwarePower = status?.espMode == "gpio" || status?.espMode == "hybrid"
            if (supportsHardwarePower) {
                OutlinedButton(
                    onClick = { showForceOffConfirm = true },
                    enabled = config.isConfigured && !isSendingCommand && status?.espOnline == true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = Color(0xFFFCA5A5),
                    ),
                ) {
                    Icon(Icons.Rounded.Warning, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("강제 종료 (전원 버튼 5초 누름)", fontWeight = FontWeight.SemiBold)
                }
            }

            // 4. Device Details Card
            if (status != null) {
                DeviceDetailsCard(status = status!!)
            }

            Text(
                text = "팁: 안드로이드 홈 화면을 길게 눌러 'Remote PC Switch 위젯'을 추가하면 앱을 열지 않고 바로 켤 수 있습니다.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp, bottom = 24.dp),
            )
        }
    }

    if (showSettingsDialog) {
        SettingsDialog(
            initialConfig = config,
            onDismiss = { showSettingsDialog = false },
            onSave = { updated ->
                ConfigStore.save(context, updated)
                config = updated
                showSettingsDialog = false
            },
        )
    }

    if (showForceOffConfirm) {
        AlertDialog(
            onDismissRequest = { showForceOffConfirm = false },
            title = { Text("PC를 강제 종료할까요?") },
            text = {
                Text("저장되지 않은 작업이 손실될 수 있습니다. PC가 완전히 멈췄을 때만 사용해 주세요.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showForceOffConfirm = false
                        triggerCommand("force_off")
                    },
                ) {
                    Text("강제 종료 실행", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showForceOffConfirm = false }) {
                    Text("취소")
                }
            },
        )
    }
}

@Composable
private fun StatusCard(
    isConfigured: Boolean,
    status: DeviceStatus?,
    isLoading: Boolean,
    errorMessage: String?,
    onOpenSettings: () -> Unit,
) {
    val (label, subLabel, dotColor) = when {
        !isConfigured -> Triple("설정 필요", "Cloudflare Worker URL과 토큰을 입력해 주세요.", Color(0xFFF59E0B))
        isLoading && status == null -> Triple("상태 확인 중...", "Cloudflare Worker와 통신하고 있습니다.", Color(0xFF38BDF8))
        errorMessage != null -> Triple("연결 오류", errorMessage, Color(0xFFEF4444))
        status == null -> Triple("대기 중", "새로고침을 눌러 상태를 확인하세요.", Color(0xFF94A3B8))
        !status.espOnline -> Triple(
            "ESP32 오프라인",
            "집 안 ESP32 보드가 30초 이상 응답하지 않습니다.",
            Color(0xFFF59E0B),
        )
        status.pcOnline -> Triple("PC 켜짐", "현재 PC 전원이 켜져 있습니다.", Color(0xFF22C55E))
        else -> Triple("PC 꺼짐", "원격으로 PC 전원을 켤 수 있습니다.", Color(0xFF94A3B8))
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(14.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = label,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                text = subLabel,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!isConfigured) {
                TextButton(onClick = onOpenSettings) {
                    Text("지금 설정하기 →")
                }
            }
        }
    }
}

@Composable
private fun DeviceDetailsCard(status: DeviceStatus) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "ESP32 컨트롤러 정보",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold,
            )
            DetailRow("ESP32 상태", if (status.espOnline) "온라인" else "오프라인")
            DetailRow("동작 모드", formatMode(status.espMode))
            status.espRssi?.let { DetailRow("Wi-Fi 신호", "$it dBm") }
            status.espIp?.let { DetailRow("내부 IP", it) }
            if (status.espLastSeenAt > 0L) {
                DetailRow("마지막 응답", formatTimestamp(status.espLastSeenAt))
            }
            if (!status.lastCommandResult.isNullOrBlank()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                DetailRow("최근 명령 결과", formatCommandResult(status.lastCommandResult))
                status.lastCommandAt?.let {
                    DetailRow("최근 명령 시각", formatTimestamp(it))
                }
            }
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun SettingsDialog(
    initialConfig: WolConfig,
    onDismiss: () -> Unit,
    onSave: (WolConfig) -> Unit,
) {
    var workerUrl by remember { mutableStateOf(initialConfig.workerUrl) }
    var appToken by remember { mutableStateOf(initialConfig.appToken) }
    var deviceId by remember { mutableStateOf(initialConfig.deviceId.ifBlank { "main-pc" }) }
    var showToken by remember { mutableStateOf(false) }

    val urlValid = workerUrl.trim().startsWith("https://")
    val tokenValid = appToken.trim().length >= 8

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Cloudflare Worker 연결 설정") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = workerUrl,
                    onValueChange = { workerUrl = it },
                    label = { Text("Worker URL (https://...)") },
                    placeholder = { Text("https://uplus-wol-worker.xxx.workers.dev") },
                    singleLine = true,
                    isError = workerUrl.isNotBlank() && !urlValid,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = appToken,
                    onValueChange = { appToken = it },
                    label = { Text("APP_API_TOKEN") },
                    singleLine = true,
                    isError = appToken.isNotBlank() && !tokenValid,
                    visualTransformation = if (showToken) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        IconButton(onClick = { showToken = !showToken }) {
                            Icon(
                                imageVector = if (showToken) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = "토큰 보기 전환",
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = deviceId,
                    onValueChange = { deviceId = it },
                    label = { Text("Device ID") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = urlValid && tokenValid,
                onClick = {
                    onSave(
                        WolConfig(
                            workerUrl = workerUrl.trim(),
                            appToken = appToken.trim(),
                            deviceId = deviceId.trim().ifEmpty { "main-pc" },
                        ),
                    )
                },
            ) {
                Text("저장")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("취소")
            }
        },
    )
}

private fun formatMode(mode: String?): String = when (mode) {
    "gpio" -> "F_PANEL 하드웨어 (PWR_SW + LED)"
    "wol" -> "네트워크 WOL + Ping"
    "hybrid" -> "혼합 모드 (Hybrid)"
    else -> "미확인"
}

private fun formatCommandResult(result: String): String = when (result) {
    "pulsed_pwr_sw" -> "전원 버튼 입력 완료"
    "forced_off_pwr_sw" -> "강제 종료 완료"
    "skipped_already_on" -> "이미 켜져 있어 무시됨 (안전)"
    "sent_wol" -> "WOL 매직 패킷 전송 완료"
    "expired" -> "시간 만료됨 (ESP32 오프라인)"
    else -> result
}

private fun formatTimestamp(epochMs: Long): String {
    val formatter = SimpleDateFormat("MM/dd HH:mm:ss", Locale.KOREA)
    return formatter.format(Date(epochMs))
}
