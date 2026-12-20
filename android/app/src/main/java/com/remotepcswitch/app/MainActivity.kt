package com.remotepcswitch.app

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Job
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

private const val FORCE_OFF_HOLD_MS = 2000L
private const val AUTO_REFRESH_DURATION_MS = 180_000L
private const val AUTO_REFRESH_INTERVAL_MS = 5_000L

private fun triggerHaptic(context: Context, heavy: Boolean) {
    val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val manager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
        manager?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }
    if (vibrator?.hasVibrator() != true) return

    val effect = if (heavy) {
        VibrationEffect.createOneShot(140L, 255)
    } else {
        VibrationEffect.createOneShot(45L, 180)
    }
    vibrator.vibrate(effect)
}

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
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var config by remember { mutableStateOf(ConfigStore.load(context)) }
    var status by remember { mutableStateOf<DeviceStatus?>(null) }
    var isLoading by remember { mutableStateOf(false) }
    var isSendingCommand by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var showSettingsDialog by remember { mutableStateOf(!config.isConfigured) }
    var isResumed by remember { mutableStateOf(true) }
    var autoRefreshUntilMs by remember { mutableLongStateOf(0L) }
    var autoRefreshRemainingSec by remember { mutableIntStateOf(0) }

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
            isSendingCommand = false
            res.onSuccess { resp ->
                autoRefreshUntilMs = System.currentTimeMillis() + AUTO_REFRESH_DURATION_MS
                val msg = when {
                    action == "wake" && resp.pcOnline -> "PC가 이미 켜져 있습니다."
                    action == "wake" && !resp.espOnline -> "켜기 명령을 예약했지만 ESP32가 오프라인입니다."
                    action == "wake" -> "PC 켜기 신호를 전송했습니다. (3분간 5초마다 자동 새로고침)"
                    action == "shutdown" -> "PC 정상 종료 신호를 전송했습니다. (3분간 5초마다 자동 새로고침)"
                    else -> "PC 강제 종료 신호를 전송했습니다. (3분간 5초마다 자동 새로고침)"
                }
                snackbarHostState.showSnackbar(msg)
            }.onFailure { err ->
                snackbarHostState.showSnackbar(err.message ?: "명령 전송에 실패했습니다.")
            }
        }
    }

    // Refresh once whenever the app opens or returns to the foreground
    DisposableEffect(lifecycleOwner, config) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    isResumed = true
                    if (config.isConfigured) {
                        refreshStatus()
                    }
                }
                Lifecycle.Event.ON_PAUSE -> {
                    isResumed = false
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // Auto-refresh every 5 seconds for 3 minutes after pressing wake/shutdown/force_off
    LaunchedEffect(config, isResumed, autoRefreshUntilMs) {
        if (!config.isConfigured || !isResumed || autoRefreshUntilMs <= 0L) {
            autoRefreshRemainingSec = 0
            return@LaunchedEffect
        }
        var nextFetchAt = System.currentTimeMillis() + AUTO_REFRESH_INTERVAL_MS
        while (true) {
            val now = System.currentTimeMillis()
            val remainingMs = autoRefreshUntilMs - now
            if (remainingMs <= 0L) {
                autoRefreshRemainingSec = 0
                break
            }
            autoRefreshRemainingSec = ((remainingMs + 999L) / 1000L).toInt()
            if (now >= nextFetchAt) {
                nextFetchAt = now + AUTO_REFRESH_INTERVAL_MS
                val poll = WolApiClient.fetchStatus(config)
                poll.onSuccess { fetched ->
                    status = fetched
                    errorMessage = null
                    WolWidgetProvider.pushStatusToWidgets(context, fetched)
                }
            }
            delay(1000L)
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
                autoRefreshRemainingSec = autoRefreshRemainingSec,
                onOpenSettings = { showSettingsDialog = true },
            )

            // 2. Context-Aware Primary Power Control
            val espOnline = status?.espOnline == true
            val pcOnline = status?.pcOnline == true && espOnline
            val supportsHardwarePowerOff =
                status?.espMode == "gpio" || status?.espMode == "gpio_wake"

            if (pcOnline && supportsHardwarePowerOff) {
                HoldToPowerOffButton(
                    enabled = config.isConfigured && !isSendingCommand,
                    isSending = isSendingCommand,
                    onShutdown = { triggerCommand("shutdown") },
                    onForceOff = { triggerCommand("force_off") },
                )
            } else {
                Button(
                    onClick = {
                        triggerHaptic(context, heavy = false)
                        triggerCommand("wake")
                    },
                    enabled = config.isConfigured && !isSendingCommand && !pcOnline,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(76.dp),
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
                            text = if (pcOnline) "PC가 켜져 있습니다" else "PC 켜기",
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }

                if (pcOnline && !supportsHardwarePowerOff) {
                    Text(
                        text = "현재 WOL 모드입니다. 포토커플러(GPIO 모드)로 전환하면 이 버튼이 'PC 끄기'로 활성화됩니다.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // 3. Device Details Card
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
}

@Composable
private fun HoldToPowerOffButton(
    enabled: Boolean,
    isSending: Boolean,
    onShutdown: () -> Unit,
    onForceOff: () -> Unit,
) {
    val context = LocalContext.current
    val pressScope = rememberCoroutineScope()
    val currentOnShutdown by rememberUpdatedState(onShutdown)
    val currentOnForceOff by rememberUpdatedState(onForceOff)

    var isPressing by remember { mutableStateOf(false) }
    var isDraggedOut by remember { mutableStateOf(false) }
    var isForceOffArmed by remember { mutableStateOf(false) }
    var holdProgress by remember { mutableFloatStateOf(0f) }

    val baseBg = when {
        !enabled -> Color(0xFF1E293B)
        isDraggedOut -> Color(0xFF334155)
        isForceOffArmed -> Color(0xFFDC2626)
        else -> Color(0xFF9A3412)
    }
    val borderColor = when {
        !enabled -> Color(0xFF334155)
        isDraggedOut -> Color(0xFF64748B)
        isForceOffArmed -> Color(0xFFFCA5A5)
        isPressing -> Color(0xFFFB923C)
        else -> Color(0xFFEA580C)
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(84.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(baseBg)
                .border(1.5.dp, borderColor, RoundedCornerShape(20.dp))
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()

                        isPressing = true
                        isDraggedOut = false
                        isForceOffArmed = false
                        holdProgress = 0f

                        // 1st haptic feedback: press recognized (normal shutdown armed)
                        triggerHaptic(context, heavy = false)

                        val startTime = System.currentTimeMillis()
                        val holdTimerJob: Job = pressScope.launch {
                            while (true) {
                                val elapsed = System.currentTimeMillis() - startTime
                                val progress = (elapsed.toFloat() / FORCE_OFF_HOLD_MS).coerceIn(0f, 1f)
                                holdProgress = progress
                                if (elapsed >= FORCE_OFF_HOLD_MS) {
                                    if (!isDraggedOut) {
                                        isForceOffArmed = true
                                        // 2nd haptic feedback: force-off threshold reached
                                        triggerHaptic(context, heavy = true)
                                    }
                                    break
                                }
                                delay(16L)
                            }
                        }

                        var cancelled = true
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id }
                                    ?: event.changes.firstOrNull()
                                if (change == null) {
                                    cancelled = true
                                    break
                                }

                                val margin = 32f
                                val outOfBounds = change.position.x < -margin ||
                                    change.position.x > size.width + margin ||
                                    change.position.y < -margin ||
                                    change.position.y > size.height + margin
                                isDraggedOut = outOfBounds

                                if (!change.pressed) {
                                    change.consume()
                                    cancelled = outOfBounds
                                    break
                                }
                            }
                        } finally {
                            holdTimerJob.cancel()
                            val armedForceOff = isForceOffArmed
                            isPressing = false
                            isDraggedOut = false
                            isForceOffArmed = false
                            holdProgress = 0f

                            if (!cancelled) {
                                if (armedForceOff) {
                                    currentOnForceOff()
                                } else {
                                    currentOnShutdown()
                                }
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            // Smooth red fill bar while holding down toward force-off
            if (isPressing && !isDraggedOut && holdProgress > 0f && !isForceOffArmed) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .fillMaxHeight()
                        .fillMaxWidth(holdProgress)
                        .background(Color(0xFFDC2626).copy(alpha = 0.78f)),
                )
            }

            if (isSending) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(24.dp),
                        color = Color.White,
                        strokeWidth = 2.5.dp,
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = "종료 신호 전송 중...",
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            } else {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier.padding(horizontal = 16.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = if (isForceOffArmed) Icons.Rounded.Warning else Icons.Rounded.PowerSettingsNew,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(26.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = when {
                                isDraggedOut -> "놓으면 취소됩니다"
                                isForceOffArmed -> "손을 떼면 강제 종료!"
                                isPressing -> "계속 누르면 강제 종료..."
                                else -> "PC 끄기"
                            },
                            color = Color.White,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = when {
                            isDraggedOut -> "버튼 영역 밖으로 벗어났습니다"
                            isForceOffArmed -> "취소하려면 손가락을 버튼 밖으로 미세요"
                            isPressing -> "지금 놓으면 정상 종료 (1초)"
                            else -> "짧게 누르기: 정상 종료 · 2초 꾹 누르기: 강제 종료"
                        },
                        color = Color.White.copy(alpha = 0.85f),
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusCard(
    isConfigured: Boolean,
    status: DeviceStatus?,
    isLoading: Boolean,
    errorMessage: String?,
    autoRefreshRemainingSec: Int,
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
            if (autoRefreshRemainingSec > 0) {
                val mins = autoRefreshRemainingSec / 60
                val secs = autoRefreshRemainingSec % 60
                Text(
                    text = "자동 새로고침 중 · 5초 간격 (${mins}분 ${secs}초 남음)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Medium,
                )
            }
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
                    placeholder = { Text("https://remote-pc-switch.xxx.workers.dev") },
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
    "gpio" -> "F_PANEL 하드웨어 (켜기·끄기 + LED)"
    "gpio_wake" -> "GPIO 스위치 + 네트워크 상태"
    "wol_led" -> "네트워크 WOL + LED 감지"
    "wol" -> "네트워크 WOL + Ping"
    "hybrid" -> "혼합 모드 (Hybrid)"
    else -> "미확인"
}

private fun formatCommandResult(result: String): String = when (result) {
    "pulsed_pwr_sw" -> "전원 켜기 입력 완료"
    "shutdown_pwr_sw" -> "정상 종료 입력 완료 (1초)"
    "forced_off_pwr_sw" -> "강제 종료 입력 완료 (5.5초)"
    "skipped_already_on" -> "이미 켜져 있어 무시됨 (안전)"
    "skipped_already_off" -> "이미 꺼져 있어 무시됨 (안전)"
    "sent_wol" -> "WOL 매직 패킷 전송 완료"
    "unsupported_in_wol_mode" -> "WOL 모드에서는 원격 끄기 미지원"
    "expired" -> "시간 만료됨 (ESP32 오프라인)"
    else -> result
}

private fun formatTimestamp(epochMs: Long): String {
    val formatter = SimpleDateFormat("MM/dd HH:mm:ss", Locale.KOREA)
    return formatter.format(Date(epochMs))
}
