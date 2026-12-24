package com.example.smartglassescompanion

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.AudioRouting
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.net.Uri
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private var recorder: MediaRecorder? = null
    private var player: MediaPlayer? = null
    private var streamJob: Job? = null
    private var liveJob: Job? = null

    private fun playRecording(
        outputFile: File,
        onRoute: (String) -> Unit,
        onDone: (String) -> Unit
    ) {
        if (!outputFile.exists() || outputFile.length() == 0L) {
            onDone("재생할 녹음 파일이 없어요")
            return
        }
        player?.release()
        val mediaPlayer = MediaPlayer()
        player = mediaPlayer
        try {
            mediaPlayer.setDataSource(outputFile.absolutePath)
            mediaPlayer.addOnRoutingChangedListener(
                AudioRouting.OnRoutingChangedListener { router ->
                    onRoute("재생 장치: ${formatAudioDevice(router.routedDevice)}")
                },
                Handler(Looper.getMainLooper())
            )
            mediaPlayer.setOnCompletionListener {
                it.release()
                if (player === it) player = null
                onDone("재생 완료")
            }
            mediaPlayer.prepare()
            mediaPlayer.start()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val device = mediaPlayer.routedDevice
                if (device != null) {
                    onRoute("재생 장치: ${formatAudioDevice(device)}")
                }
            }
        } catch (e: Exception) {
            mediaPlayer.release()
            if (player === mediaPlayer) player = null
            onDone("재생 실패: ${e.message}")
        }
    }

    override fun onStop() {
        super.onStop()
        liveJob?.cancel()
        streamJob?.cancel()
        streamJob = null
        player?.release()
        player = null
        if (!CompanionVoiceService.uiState.value.active && !CompanionVoiceService.bleState.value.standbyActive) {
            disableBluetoothMic()
        }
    }

    private suspend fun recordTenSeconds(outputFile: File, onRoute: (String) -> Unit): Long {
        enableBluetoothMic()
        val mediaRecorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(this)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
        recorder = mediaRecorder
        return try {
            mediaRecorder.addOnRoutingChangedListener(
                AudioRouting.OnRoutingChangedListener { router ->
                    onRoute("녹음 장치: ${formatAudioDevice(router.routedDevice)}")
                },
                Handler(Looper.getMainLooper())
            )
            mediaRecorder.apply {
                setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setOutputFile(outputFile.absolutePath)
                prepare()
                start()
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val device = mediaRecorder.routedDevice
                if (device != null) {
                    onRoute("녹음 장치: ${formatAudioDevice(device)}")
                }
            }
            delay(10_000)
            mediaRecorder.stop()
            outputFile.length()
        } finally {
            mediaRecorder.release()
            if (recorder === mediaRecorder) recorder = null
            disableBluetoothMic()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT,
            ),
            navigationBarStyle = SystemBarStyle.light(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT,
            ),
        )
        volumeControlStream = AudioManager.STREAM_VOICE_CALL
        setContent {
            val loggedIn by AppAccount.signedIn.collectAsState()
            if (accountLoginEnabled && !loggedIn) {
                LaunchedEffect(Unit) {
                    stopService(Intent(this@MainActivity, CompanionVoiceService::class.java))
                }
                AccountLoginScreen()
                return@setContent
            }
            val guideSettings = remember { getSharedPreferences("ssudam_onboarding", MODE_PRIVATE) }
            var guideCompleted by remember { mutableStateOf(guideSettings.getBoolean("first_run_complete", false)) }
            if (!guideCompleted) {
                FirstRunGuide {
                    guideSettings.edit().putBoolean("first_run_complete", true).apply()
                    guideCompleted = true
                }
                return@setContent
            }
            val microphone = Manifest.permission.RECORD_AUDIO
            var status by rememberSaveable { mutableStateOf("말벗 대기 중") }
            var routeInfo by rememberSaveable { mutableStateOf("장치 정보 없음") }
            var isRecording by rememberSaveable { mutableStateOf(false) }
            var isPlaying by rememberSaveable { mutableStateOf(false) }
            var isStreaming by rememberSaveable { mutableStateOf(false) }
            var isCheckingLive by remember { mutableStateOf(false) }
            var liveStatus by remember { mutableStateOf("") }
            var transcriptStatus by remember { mutableStateOf("") }
            var finishQuestion by remember { mutableStateOf<CompletableDeferred<Unit>?>(null) }
            var showServiceState by remember { mutableStateOf(false) }
            var showHistory by rememberSaveable { mutableStateOf(false) }
            var showDevTools by rememberSaveable { mutableStateOf(false) }
            var transportMode by rememberSaveable { mutableStateOf(VoiceTransportMode.BLE) }
            var hasBluetoothPermission by remember {
                mutableStateOf(
                    Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                        checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
                )
            }
            var isListeningTouch by remember { mutableStateOf(false) }
            var touchCount by remember { mutableStateOf(0) }
            var touchStatus by remember { mutableStateOf("") }
            val sessionState by CompanionVoiceService.uiState.collectAsState()
            val bleState by CompanionVoiceService.bleState.collectAsState()
            val scope = rememberCoroutineScope()
            LaunchedEffect(transportMode) {
                volumeControlStream = if (transportMode == VoiceTransportMode.BLE) {
                    AudioManager.STREAM_MUSIC
                } else {
                    AudioManager.STREAM_VOICE_CALL
                }
            }
            val useServiceDisplay = sessionState.active || (showServiceState && sessionState.status.isNotEmpty())
            val displayRoute = if (useServiceDisplay && sessionState.route.isNotEmpty()) sessionState.route else routeInfo
            val displayLiveStatus = if (useServiceDisplay) sessionState.status else liveStatus
            val displayTranscript = if (useServiceDisplay) {
                listOf(sessionState.transcript, sessionState.liveTranscript)
                    .filter { it.isNotEmpty() }
                    .joinToString("\n\n")
            } else {
                transcriptStatus
            }
            val displayLiveSpeech = if (useServiceDisplay) sessionState.liveAssistantSpeech else ""

            DisposableEffect(isListeningTouch) {
                if (!isListeningTouch) return@DisposableEffect onDispose {}
                val observer = GlassesTouchObserver(this@MainActivity) { label ->
                    runOnUiThread {
                        touchCount += 1
                        touchStatus = "$label (#$touchCount)"
                    }
                }
                observer.start()
                onDispose { observer.release() }
            }
            val outputFile = File(cacheDir, "test_record.m4a")
            var observeBle by remember { mutableStateOf(false) }
            var bleStatusOverride by remember { mutableStateOf("") }
            var observeButtonOnly by remember { mutableStateOf(false) }
            val bleObserver = if (bleState.observerAvailable) CompanionVoiceService.sharedBleObserver else null
            val isGlassesReady = bleState.ready
            val bleStatus = bleStatusOverride.ifEmpty { bleState.status }
            var connectionWaitingTooLong by remember { mutableStateOf(false) }
            var connectionAttempt by remember { mutableIntStateOf(0) }
            val attemptingGlassesConnection =
                !isGlassesReady && (bleStatus.contains("연결 중") || bleStatus.contains("탐색 중"))
            LaunchedEffect(attemptingGlassesConnection, connectionAttempt) {
                connectionWaitingTooLong = false
                if (attemptingGlassesConnection) {
                    delay(12_000L)
                    connectionWaitingTooLong = true
                }
            }
            val captureNextBleSample = CompanionVoiceService.captureNextBleSample
            var bleDecodeRunning by remember { mutableStateOf(false) }
            var saveNextBleLiveInput by remember { mutableStateOf(false) }
            var streamBleLiveInput by remember { mutableStateOf(true) }
            var scoProbeRunning by remember { mutableStateOf(false) }
            var scoProbeStatus by remember { mutableStateOf("") }
            var bleLiveJob by remember { mutableStateOf<Job?>(null) }
            val startBleLiveTest: (Int) -> Unit = startTest@{ turnCount ->
                val observer = bleObserver ?: return@startTest
                val saveInput = saveNextBleLiveInput
                val streamInput = streamBleLiveInput
                saveNextBleLiveInput = false
                showServiceState = false
                transcriptStatus = ""
                isCheckingLive = true
                bleStatusOverride = "Gemini Live 연결 중"
                bleLiveJob = scope.launch {
                    try {
                        bleStatusOverride = runBleLiveTest(
                            observer = observer,
                            turnCount = turnCount,
                            saveInput = saveInput,
                            streamInput = streamInput,
                            onStatus = { message -> runOnUiThread { bleStatusOverride = message } },
                            onTranscript = { turn, reply ->
                                runOnUiThread {
                                    val entry = "${turn}턴\n나: ${reply.userText}\n말벗: ${reply.assistantText}"
                                    transcriptStatus = listOf(transcriptStatus, entry)
                                        .filter { it.isNotEmpty() }.joinToString("\n\n")
                                }
                            },
                        )
                    } catch (_: CancellationException) {
                        bleStatusOverride = "뒤 버튼으로 BLE 대화를 중단했어요"
                    } catch (error: IllegalStateException) {
                        bleStatusOverride = error.message ?: "BLE 말벗 시험 실패"
                    } finally {
                        bleLiveJob = null
                        isCheckingLive = false
                    }
                }
            }
            val playSpeakerTest = { requestMicrophone: Boolean ->
                val observer = bleObserver
                isPlaying = true
                scope.launch {
                    try {
                        playW610MediaTest { route ->
                            android.util.Log.i("W610Ble", "Speaker test: A2DP route active (type=${route.type})")
                        }
                        bleStatusOverride = "W610 미디어 시험음 재생 완료"
                        android.util.Log.i("W610Ble", "Speaker test: playback completed")
                        if (requestMicrophone && observer != null &&
                            observer === bleObserver && observeButtonOnly
                        ) {
                            observer.requestMicrophoneStream()
                        }
                    } catch (error: IllegalStateException) {
                        bleStatusOverride = error.message ?: "W610 미디어 재생 실패"
                    } finally {
                        isPlaying = false
                    }
                }
            }
            LaunchedEffect(scoProbeRunning, showDevTools, observeBle) {
                if (!scoProbeRunning) return@LaunchedEffect
                if (!showDevTools || !observeBle) {
                    scoProbeRunning = false
                    return@LaunchedEffect
                }
                try {
                    scoProbeStatus = "1/3 · SCO 꺼짐 · 뒤 버튼 한 번"
                    android.util.Log.i("W610Ble", "SCO probe: before")
                    delay(8_000)
                    acquireW610CommunicationDevice()
                    scoProbeStatus = "2/3 · SCO 켜짐 · 뒤 버튼 한 번"
                    android.util.Log.i("W610Ble", "SCO probe: connected")
                    delay(8_000)
                    disableBluetoothMic()
                    delay(1_000)
                    scoProbeStatus = "3/3 · SCO 해제 요청 후 · 뒤 버튼 한 번"
                    android.util.Log.i("W610Ble", "SCO probe: release requested")
                    delay(8_000)
                    scoProbeStatus = "SCO 비교 종료"
                } catch (error: IllegalStateException) {
                    scoProbeStatus = error.message ?: "SCO 비교 실패"
                } finally {
                    disableBluetoothMic()
                    scoProbeRunning = false
                }
            }
            val requestBluetoothConnect = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { granted ->
                if (granted) hasBluetoothPermission = true
                observeBle = granted
                if (!granted) bleStatusOverride = "블루투스 권한을 허용해 주세요"
            }
            val startBleStandbyService = {
                val intent = Intent(this@MainActivity, CompanionVoiceService::class.java)
                    .setAction(CompanionVoiceService.ACTION_START_STANDBY)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(intent)
                } else {
                    startService(intent)
                }
            }
            val startVoiceService = { playStartChime: Boolean ->
                CompanionVoiceService.markStarting()
                val intent = Intent(this@MainActivity, CompanionVoiceService::class.java)
                    .setAction(CompanionVoiceService.ACTION_START)
                    .putExtra(CompanionVoiceService.EXTRA_PLAY_START_CHIME, playStartChime)
                    .putExtra(CompanionVoiceService.EXTRA_TRANSPORT_MODE, transportMode.name)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(intent)
                } else {
                    startService(intent)
                }
            }
            val bleStandbyActive =
                (transportMode == VoiceTransportMode.BLE && hasBluetoothPermission) ||
                    (showDevTools && observeBle)
            LaunchedEffect(bleStandbyActive) {
                if (bleStandbyActive) {
                    startBleStandbyService()
                } else if (CompanionVoiceService.bleState.value.standbyActive) {
                    startService(
                        Intent(this@MainActivity, CompanionVoiceService::class.java)
                            .setAction(CompanionVoiceService.ACTION_STOP_STANDBY)
                    )
                }
            }
            LaunchedEffect(scoProbeRunning, observeButtonOnly, isPlaying) {
                CompanionVoiceService.suppressAutoStart = scoProbeRunning || observeButtonOnly || isPlaying
            }
            LaunchedEffect(sessionState.active, sessionState.transcript) {
                if (sessionState.active || sessionState.transcript.isNotEmpty()) {
                    showServiceState = true
                }
            }
            DisposableEffect(Unit) {
                val handler = {
                    val activeJob = bleLiveJob
                    if (activeJob?.isActive == true) {
                        android.util.Log.i("W610Ble", "BLE Live stopped by rear button")
                        activeJob.cancel()
                        CompanionVoiceService.sharedBleObserver?.stopMicrophoneStream()
                        true
                    } else {
                        false
                    }
                }
                CompanionVoiceService.onDevRearButtonPress = handler
                onDispose {
                    if (CompanionVoiceService.onDevRearButtonPress === handler) {
                        CompanionVoiceService.onDevRearButtonPress = null
                    }
                    CompanionVoiceService.suppressAutoStart = false
                }
            }

            val requestMicrophone = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { granted ->
                status = if (granted) "마이크 사용 허용됨" else "마이크 사용이 거부됐어요"
            }
            var showPermissionGuide by remember { mutableStateOf(
                checkSelfPermission(microphone) != PackageManager.PERMISSION_GRANTED ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !hasBluetoothPermission)
            ) }
            var showGlassesGuide by remember { mutableStateOf(false) }
            DisposableEffect(Unit) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) {
                        hasBluetoothPermission = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
                    }
                }
                lifecycle.addObserver(observer)
                onDispose { lifecycle.removeObserver(observer) }
            }
            val requestSetupPermissions = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestMultiplePermissions()
            ) {
                hasBluetoothPermission = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                    checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
                if (checkSelfPermission(microphone) != PackageManager.PERMISSION_GRANTED ||
                    !hasBluetoothPermission) {
                    showGlassesGuide = true
                }
            }
            if (showPermissionGuide) {
                AlertDialog(
                    onDismissRequest = { showPermissionGuide = false },
                    title = { Text("쓰담 사용 준비") },
                    text = { Text("안경 연결을 위해 주변 기기 권한이, 대화를 위해 마이크 권한이 필요해요. 다음 화면에서 허용해 주세요.") },
                    confirmButton = {
                        TextButton(onClick = {
                            showPermissionGuide = false
                            val permissions = mutableListOf(microphone)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                permissions.add(Manifest.permission.BLUETOOTH_CONNECT)
                            }
                            requestSetupPermissions.launch(permissions.toTypedArray())
                        }) { Text("권한 허용하기") }
                    },
                    dismissButton = { TextButton(onClick = { showPermissionGuide = false }) { Text("나중에") } },
                )
            }
            if (showGlassesGuide) {
                AlertDialog(
                    onDismissRequest = { showGlassesGuide = false },
                    title = { Text("안경 연결하기") },
                    text = { Text("1. 안경 전원이 켜져 있는지 확인해 주세요.\n2. 휴대전화 블루투스 설정에서 W610을 연결해 주세요.\n3. 쓰담으로 돌아와 안경 미연결을 눌러 다시 연결해 주세요.\n\n권한이 거부되었다면 앱 설정에서 주변 기기와 마이크를 허용해 주세요.") },
                    confirmButton = {
                        TextButton(onClick = {
                            showGlassesGuide = false
                            startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                        }) { Text("블루투스 설정") }
                    },
                    dismissButton = {
                        Row {
                            TextButton(onClick = {
                                showGlassesGuide = false
                                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.fromParts("package", packageName, null)))
                            }) { Text("앱 권한 설정") }
                            TextButton(onClick = { showGlassesGuide = false }) { Text("닫기") }
                        }
                    },
                )
            }
            val requestNotifications = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) {
                startVoiceService(true)
            }
            val requestBluetoothForSession = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { granted ->
                if (!granted) {
                    status = "블루투스 권한을 허용해 주세요"
                } else {
                    hasBluetoothPermission = true
                    if (
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                    ) {
                        requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        startVoiceService(true)
                    }
                }
            }

            val canToggleSession = !scoProbeRunning && !sessionState.starting && !sessionState.stopping &&
                (sessionState.active || (!isCheckingLive && !isRecording && !isPlaying && !isStreaming && finishQuestion == null))
            val onToggleVoiceSession: () -> Unit = {
                if (sessionState.active) {
                    startService(
                        Intent(this@MainActivity, CompanionVoiceService::class.java)
                            .setAction(CompanionVoiceService.ACTION_STOP)
                    )
                } else if (checkSelfPermission(microphone) != PackageManager.PERMISSION_GRANTED) {
                    requestMicrophone.launch(microphone)
                } else if (
                    transportMode == VoiceTransportMode.BLE &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
                ) {
                    showServiceState = true
                    requestBluetoothForSession.launch(Manifest.permission.BLUETOOTH_CONNECT)
                } else {
                    showServiceState = true
                    if (
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                    ) {
                        requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        startVoiceService(true)
                    }
                }
            }

            var tapBounceTrigger by remember { mutableIntStateOf(0) }
            var sheetDetent by remember { mutableStateOf(TranscriptSheetDetent.HALF) }
            var windowEnvironment by remember { mutableStateOf(WindowEnvironment()) }
            var windowPreviewOverride by remember { mutableStateOf<WindowEnvironment?>(null) }
            LaunchedEffect(Unit) {
                while (true) {
                    fetchWindowWeather(this@MainActivity)?.let { windowEnvironment = it }
                    kotlinx.coroutines.delay(600_000L)
                }
            }
            LaunchedEffect(displayTranscript.isNotEmpty()) {
                if (displayTranscript.isNotEmpty()) sheetDetent = TranscriptSheetDetent.HALF
            }
            LaunchedEffect(showDevTools) {
                if (showDevTools && sheetDetent == TranscriptSheetDetent.PEEK) {
                    sheetDetent = TranscriptSheetDetent.HALF
                }
            }
            val sproutMood = resolveSproutMood(
                active = sessionState.active,
                starting = sessionState.starting,
                stopping = sessionState.stopping,
                statusText = displayLiveStatus,
            )

            var lastBackPressAt by remember { mutableLongStateOf(0L) }
            BackHandler(enabled = !showHistory) {
                if (showDevTools) {
                    showDevTools = false
                    return@BackHandler
                }
                val now = SystemClock.elapsedRealtime()
                if (now - lastBackPressAt <= 2_000L) {
                    finish()
                } else {
                    lastBackPressAt = now
                    Toast.makeText(
                        this@MainActivity,
                        if (bleState.standbyActive) {
                            "한 번 더 누르면 화면을 닫아요 (안경 대기는 유지돼요)"
                        } else {
                            "한 번 더 누르면 앱이 종료돼요"
                        },
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }

            SsudamTheme {
                AnimatedContent(
                    targetState = showHistory,
                    label = "rootScreen",
                    transitionSpec = {
                        if (targetState) {
                            (slideInHorizontally(tween(240)) { it / 5 } + fadeIn(tween(220))) togetherWith
                                fadeOut(tween(160))
                        } else {
                            fadeIn(tween(200)) togetherWith
                                (slideOutHorizontally(tween(220)) { it / 5 } + fadeOut(tween(180)))
                        }
                    },
                ) { dashboardOpen ->
                if (dashboardOpen) {
                    Surface(modifier = Modifier.fillMaxSize(), color = SsudamColors.PaperBg) {
                        CaregiverDashboardScreen(
                            onClose = { showHistory = false },
                            onSignOut = if (accountLoginEnabled && !sessionState.active) {
                                {
                                    showHistory = false
                                    stopService(Intent(this@MainActivity, CompanionVoiceService::class.java))
                                    AppAccount.signOut()
                                }
                            } else null,
                        )
                    }
                } else {
                    val hasSheet = displayTranscript.isNotEmpty() || showDevTools
                    val activeDetent = if (hasSheet) sheetDetent else null
                    val stageLayout = resolveStageLayout(activeDetent)
                    val sheetFloatSpec = spring<Float>(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                    )
                    val animatedTableRatio by animateFloatAsState(
                        targetValue = stageLayout.tableTopRatio,
                        animationSpec = sheetFloatSpec,
                        label = "layoutTableRatio",
                    )
                    val animatedSproutScale by animateFloatAsState(
                        targetValue = stageLayout.sproutScale,
                        animationSpec = sheetFloatSpec,
                        label = "layoutSproutScale",
                    )
                    val animatedBubbleAlpha by animateFloatAsState(
                        targetValue = stageLayout.bubbleAlpha,
                        animationSpec = sheetFloatSpec,
                        label = "layoutBubbleAlpha",
                    )
                    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                        val uDp = minOf(maxWidth, maxHeight * STAGE_UNIT_HEIGHT_CAP)
                        val tableTopDp = maxHeight * animatedTableRatio
                        val leafTopDp = tableTopDp + uDp * POT_BOTTOM_OFFSET_FACTOR -
                            uDp * SPROUT_HEIGHT_FACTOR * animatedSproutScale
                        val targetFeedHeight = when (sheetDetent) {
                            TranscriptSheetDetent.PEEK -> 0.dp
                            TranscriptSheetDetent.HALF -> (maxHeight * 0.27f).coerceIn(160.dp, 240.dp)
                            TranscriptSheetDetent.FULL -> (maxHeight * 0.54f).coerceIn(320.dp, 500.dp)
                        }
                        val animatedFeedHeight by animateDpAsState(
                            targetValue = targetFeedHeight,
                            animationSpec = spring(
                                dampingRatio = Spring.DampingRatioNoBouncy,
                                stiffness = Spring.StiffnessMediumLow,
                            ),
                            label = "sheetFeedHeight",
                        )

                        SsudamSproutBackdrop(
                            mood = sproutMood,
                            sheetDetent = activeDetent,
                            tapBounceTrigger = tapBounceTrigger,
                            environment = windowPreviewOverride ?: windowEnvironment,
                        )
                        if (activeDetent != TranscriptSheetDetent.FULL) {
                            val potTapInteraction = remember { MutableInteractionSource() }
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .padding(top = (tableTopDp - uDp * 0.45f).coerceAtLeast(150.dp))
                                    .size(width = uDp * 0.42f, height = uDp * 0.54f)
                                    .clickable(
                                        interactionSource = potTapInteraction,
                                        indication = null,
                                        enabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && canToggleSession,
                                    ) {
                                        tapBounceTrigger += 1
                                        onToggleVoiceSession()
                                    },
                            )
                        }
                        if (animatedBubbleAlpha > 0.02f) {
                            SsudamSpeechBubble(
                                mood = sproutMood,
                                statusHint = displayLiveStatus.ifEmpty { status },
                                liveSpeech = displayLiveSpeech,
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(
                                        top = 98.dp,
                                        bottom = (maxHeight - leafTopDp + 12.dp).coerceAtLeast(120.dp),
                                        start = 24.dp,
                                        end = 24.dp,
                                    )
                                    .graphicsLayer { alpha = animatedBubbleAlpha },
                            )
                        }
                        val isGlassesConnecting =
                            attemptingGlassesConnection && !connectionWaitingTooLong
                        Column(
                            modifier = Modifier.fillMaxSize(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .statusBarsPadding()
                                    .padding(horizontal = 20.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                SsudamWordmark(
                                    modifier = if (BuildConfig.DEBUG) {
                                        Modifier.pointerInput(Unit) {
                                            detectTapGestures(
                                                onLongPress = {
                                                    showDevTools = !showDevTools
                                                    Toast.makeText(
                                                        this@MainActivity,
                                                        if (showDevTools) "개발자 점검 도구 열림" else "개발자 점검 도구 닫힘",
                                                        Toast.LENGTH_SHORT,
                                                    ).show()
                                                },
                                            )
                                        }
                                    } else {
                                        Modifier
                                    },
                                )
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    val isGlassesDisconnected =
                                        !sessionState.active && !isGlassesReady && !isGlassesConnecting
                                    val badgeDotColor = when {
                                        sessionState.active -> SsudamColors.Terracotta
                                        isGlassesReady -> SsudamColors.StatusConnected
                                        isGlassesConnecting -> SsudamColors.StatusPending
                                        else -> SsudamColors.StatusDisconnected
                                    }
                                    val badgeContainerColor = when {
                                        sessionState.active -> Color(0xF5FBF1EE)
                                        isGlassesReady -> Color(0xF0E8F5EE)
                                        isGlassesConnecting -> Color(0xF5FCF6E8)
                                        isGlassesDisconnected -> Color(0xF7FFFFFF)
                                        else -> Color(0xF0EEEDE8)
                                    }
                                    val badgeTextColor = when {
                                        sessionState.active -> SsudamColors.TerracottaDark
                                        isGlassesReady -> SsudamColors.SagePrimary
                                        isGlassesConnecting -> Color(0xFF7A5610)
                                        else -> SsudamColors.TextSecondary
                                    }
                                    val badgeText = when {
                                        sessionState.active -> "대화 중"
                                        isGlassesReady -> "안경 연결됨"
                                        isGlassesConnecting -> "연결 중"
                                        else -> "안경 미연결"
                                    }
                                    val canReconnectGlasses = !sessionState.active && !isGlassesReady && !isGlassesConnecting
                                    Surface(
                                        shape = RoundedCornerShape(50),
                                        color = badgeContainerColor,
                                        border = if (isGlassesDisconnected) BorderStroke(1.dp, Color(0xFFD0D5D1)) else null,
                                        shadowElevation = if (isGlassesDisconnected) 2.dp else 1.dp,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(50))
                                            .clickable(enabled = canReconnectGlasses) {
                                                hasBluetoothPermission = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                                                    checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
                                                if (!hasBluetoothPermission) {
                                                    showPermissionGuide = true
                                                } else {
                                                    connectionAttempt++
                                                    if (bleState.observerAvailable) {
                                                        CompanionVoiceService.reconnectBle()
                                                    } else {
                                                        startBleStandbyService()
                                                    }
                                                    showGlassesGuide = true
                                                }
                                            },
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(8.dp)
                                                    .clip(CircleShape)
                                                    .background(badgeDotColor)
                                            )
                                            Text(
                                                text = badgeText,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = badgeTextColor,
                                            )
                                            if (isGlassesDisconnected) {
                                                ReconnectArrowIcon(tint = badgeTextColor)
                                            }
                                        }
                                    }
                                    val historyEnabled = !sessionState.active && !sessionState.starting && !sessionState.stopping
                                    Surface(
                                        shape = SsudamShapes.SecondaryButton,
                                        color = if (historyEnabled) Color(0xF7FFFFFF) else Color(0x99FFFFFF),
                                        border = BorderStroke(1.dp, Color(0xFFE4E1D7)),
                                        modifier = Modifier
                                            .clip(SsudamShapes.SecondaryButton)
                                            .clickable(enabled = historyEnabled) {
                                                showHistory = true
                                            },
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            NotebookOutlineIcon(
                                                tint = if (historyEnabled) SsudamColors.SagePrimary else SsudamColors.TextMuted,
                                                size = 15.dp,
                                            )
                                            Text(
                                                text = "보호자",
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (historyEnabled) SsudamColors.TextPrimary else SsudamColors.TextMuted,
                                            )
                                        }
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.weight(1f))
                            val primaryCta: @Composable () -> Unit = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                    Button(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(if (hasSheet) 56.dp else 60.dp),
                                        shape = SsudamShapes.PrimaryButton,
                                        enabled = canToggleSession,
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = if (sessionState.active) {
                                                SsudamColors.Terracotta
                                            } else {
                                                SsudamColors.SagePrimary
                                            },
                                            contentColor = Color.White,
                                        ),
                                        onClick = {
                                            tapBounceTrigger += 1
                                            onToggleVoiceSession()
                                        },
                                    ) {
                                        Text(
                                            text = when {
                                                sessionState.starting -> "연결 중…"
                                                sessionState.stopping -> "대화 종료 중…"
                                                sessionState.active -> "대화 종료"
                                                else -> "대화 시작"
                                            },
                                            fontSize = 21.sp,
                                            fontWeight = FontWeight.Bold,
                                        )
                                    }
                                }
                            }
                            AnimatedContent(
                                targetState = hasSheet,
                                label = "bottomArea",
                                transitionSpec = {
                                    if (targetState) {
                                        (slideInVertically(tween(260)) { it / 3 } + fadeIn(tween(220))) togetherWith
                                            fadeOut(tween(140))
                                    } else {
                                        fadeIn(tween(200)) togetherWith
                                            (slideOutVertically(tween(200)) { it / 3 } + fadeOut(tween(150)))
                                    }
                                },
                            ) { sheetVisible ->
                            if (sheetVisible) {
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                                    color = SsudamColors.PaperBg,
                                    border = BorderStroke(1.dp, Color(0xFFE5DFD3)),
                                    shadowElevation = 2.dp,
                                ) {
                                    val isPeek = sheetDetent == TranscriptSheetDetent.PEEK
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .navigationBarsPadding()
                                            .padding(horizontal = 20.dp, vertical = if (isPeek) 10.dp else 12.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(if (isPeek) 8.dp else 10.dp),
                                    ) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .pointerInput(sheetDetent) {
                                                    var totalDrag = 0f
                                                    detectVerticalDragGestures(
                                                        onDragStart = { totalDrag = 0f },
                                                        onVerticalDrag = { _, dragAmount -> totalDrag += dragAmount },
                                                        onDragEnd = {
                                                            if (totalDrag < -36f) {
                                                                sheetDetent = when (sheetDetent) {
                                                                    TranscriptSheetDetent.PEEK -> TranscriptSheetDetent.HALF
                                                                    TranscriptSheetDetent.HALF -> TranscriptSheetDetent.FULL
                                                                    TranscriptSheetDetent.FULL -> TranscriptSheetDetent.FULL
                                                                }
                                                            } else if (totalDrag > 36f) {
                                                                sheetDetent = when (sheetDetent) {
                                                                    TranscriptSheetDetent.FULL -> TranscriptSheetDetent.HALF
                                                                    TranscriptSheetDetent.HALF -> TranscriptSheetDetent.PEEK
                                                                    TranscriptSheetDetent.PEEK -> TranscriptSheetDetent.PEEK
                                                                }
                                                            }
                                                        },
                                                    )
                                                },
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .width(36.dp)
                                                    .height(4.dp)
                                                    .clip(RoundedCornerShape(50))
                                                    .background(Color(0xFFD5CFC3))
                                            )
                                            @Composable
                                            fun DetentChip(label: String, target: TranscriptSheetDetent) {
                                                Surface(
                                                    shape = RoundedCornerShape(50),
                                                    color = SsudamColors.WallWarm,
                                                    modifier = Modifier
                                                        .clip(RoundedCornerShape(50))
                                                        .clickable { sheetDetent = target },
                                                ) {
                                                    Text(
                                                        text = label,
                                                        fontSize = 12.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = SsudamColors.TextSecondary,
                                                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
                                                    )
                                                }
                                            }
                                            if (isPeek) {
                                                val latest = latestTranscriptLine(displayTranscript)
                                                val previewText = when {
                                                    latest == null -> "오늘의 이야기"
                                                    latest.first == ChatSpeaker.USER -> "나 · ${latest.second}"
                                                    else -> latest.second
                                                }
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .clickable { sheetDetent = TranscriptSheetDetent.HALF },
                                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Row(
                                                        modifier = Modifier.weight(1f),
                                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                    ) {
                                                        SsudamAvatarBadge(size = 28.dp)
                                                        Text(
                                                            text = previewText,
                                                            fontSize = 14.sp,
                                                            fontWeight = FontWeight.Medium,
                                                            color = SsudamColors.TextPrimary,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis,
                                                        )
                                                    }
                                                    DetentChip("펼치기", TranscriptSheetDetent.HALF)
                                                }
                                            } else {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Row(
                                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                    ) {
                                                        SsudamAvatarBadge(size = 28.dp)
                                                        Column {
                                                            Text(
                                                                text = "오늘의 이야기",
                                                                fontSize = 15.sp,
                                                                fontWeight = FontWeight.ExtraBold,
                                                                color = SsudamColors.TextPrimary,
                                                            )
                                                            if (sessionState.active || sheetDetent == TranscriptSheetDetent.FULL) {
                                                                Text(
                                                                    text = moodSummaryLabel(
                                                                        mood = sproutMood,
                                                                        statusHint = displayLiveStatus.ifEmpty { status },
                                                                    ),
                                                                    fontSize = 12.sp,
                                                                    fontWeight = FontWeight.Medium,
                                                                    color = SsudamColors.SagePrimary,
                                                                )
                                                            }
                                                        }
                                                    }
                                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                        when (sheetDetent) {
                                                            TranscriptSheetDetent.HALF -> {
                                                                DetentChip("접기", TranscriptSheetDetent.PEEK)
                                                                DetentChip("크게", TranscriptSheetDetent.FULL)
                                                            }
                                                            TranscriptSheetDetent.FULL -> {
                                                                DetentChip("절반", TranscriptSheetDetent.HALF)
                                                                DetentChip("접기", TranscriptSheetDetent.PEEK)
                                                            }
                                                            TranscriptSheetDetent.PEEK -> Unit
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                        if (displayTranscript.isNotEmpty() && animatedFeedHeight >= 20.dp) {
                                            LiveTranscriptFeed(
                                                transcript = displayTranscript,
                                                feedHeight = animatedFeedHeight,
                                                isStreaming = useServiceDisplay && sessionState.liveTranscript.isNotEmpty(),
                                            )
                                        }
                                        primaryCta()
                                        if (BuildConfig.DEBUG) {
                                            TextButton(onClick = { showDevTools = !showDevTools }) {
                                                Text(
                                                    text = if (showDevTools) "개발자 점검 도구 접기 ▴" else "개발자 점검 도구 ▾",
                                                    fontSize = 13.sp,
                                                    color = SsudamColors.TextSecondary,
                                                )
                                            }
                                            if (showDevTools) {
                                                Surface(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    shape = RoundedCornerShape(18.dp),
                                                    color = SsudamColors.CardSurface,
                                                    border = BorderStroke(1.dp, SsudamColors.CardBorder),
                                                ) {
                                                    Column(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .heightIn(max = 240.dp)
                                                            .verticalScroll(rememberScrollState())
                                                            .padding(16.dp),
                                                        horizontalAlignment = Alignment.CenterHorizontally,
                                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                                    ) {
                                            Text(displayRoute, fontSize = 14.sp)
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .horizontalScroll(rememberScrollState()),
                                                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                val previewOptions = listOf(
                                                    "실제" to null,
                                                    "맑음" to WindowEnvironment(WindowWeatherCondition.SUNNY, WindowTimeOfDay.DAY),
                                                    "흐림" to WindowEnvironment(WindowWeatherCondition.CLOUDY, WindowTimeOfDay.DAY),
                                                    "비" to WindowEnvironment(WindowWeatherCondition.RAIN, WindowTimeOfDay.DAY),
                                                    "눈" to WindowEnvironment(WindowWeatherCondition.SNOW, WindowTimeOfDay.DAY),
                                                    "노을" to WindowEnvironment(WindowWeatherCondition.SUNNY, WindowTimeOfDay.SUNSET),
                                                    "밤" to WindowEnvironment(WindowWeatherCondition.SUNNY, WindowTimeOfDay.NIGHT),
                                                )
                                                previewOptions.forEach { (label, env) ->
                                                    val active = windowPreviewOverride == env
                                                    Surface(
                                                        shape = RoundedCornerShape(50),
                                                        color = if (active) SsudamColors.SagePrimary else SsudamColors.WallWarm,
                                                        modifier = Modifier
                                                            .clip(RoundedCornerShape(50))
                                                            .clickable { windowPreviewOverride = env },
                                                    ) {
                                                        Text(
                                                            text = label,
                                                            fontSize = 12.sp,
                                                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                                            color = if (active) Color.White else SsudamColors.TextSecondary,
                                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                                        )
                                                    }
                                                }
                                            }
                                            OutlinedButton(
                                                enabled = !sessionState.active && !sessionState.starting && !sessionState.stopping,
                                                onClick = {
                                                    transportMode = if (transportMode == VoiceTransportMode.BLE) {
                                                        VoiceTransportMode.SCO
                                                    } else {
                                                        VoiceTransportMode.BLE
                                                    }
                                                },
                                            ) {
                                                Text(
                                                    if (transportMode == VoiceTransportMode.BLE) {
                                                        "대화 오디오 경로 · BLE (탭해 SCO 전환)"
                                                    } else {
                                                        "대화 오디오 경로 · SCO (탭해 BLE 전환)"
                                                    }
                                                )
                                            }
                                            Button(
                                                enabled = !isRecording && !isPlaying && !isStreaming && !sessionState.active && finishQuestion == null,
                                                onClick = {
                                                    if (checkSelfPermission(microphone) == PackageManager.PERMISSION_GRANTED) {
                                                        scope.launch {
                                                            isRecording = true
                                                            status = "10초 녹음 중..."
                                                            status = try {
                                                                val sizeBytes = recordTenSeconds(outputFile) { routeInfo = it }
                                                                "녹음 완료 (${sizeBytes} bytes)"
                                                            } catch (e: Exception) {
                                                                "녹음 실패: ${e.message}"
                                                            } finally {
                                                                isRecording = false
                                                            }
                                                        }
                                                    } else {
                                                        requestMicrophone.launch(microphone)
                                                    }
                                                }
                                            ) {
                                                Text(if (isRecording) "녹음 중..." else "10초 녹음 시작")
                                            }
                                            Button(
                                                enabled = !isRecording && !isPlaying && !isStreaming && !sessionState.active && finishQuestion == null,
                                                onClick = {
                                                    isPlaying = true
                                                    status = "재생 중..."
                                                    playRecording(
                                                        outputFile = outputFile,
                                                        onRoute = { routeInfo = it },
                                                        onDone = { result ->
                                                            isPlaying = false
                                                            status = result
                                                        }
                                                    )
                                                }
                                            ) {
                                                Text(if (isPlaying) "재생 중..." else "녹음 재생")
                                            }
                                            Button(
                                                enabled = !isRecording && !isPlaying && !sessionState.active && finishQuestion == null,
                                                onClick = {
                                                    if (isStreaming) {
                                                        streamJob?.cancel()
                                                        streamJob = null
                                                        isStreaming = false
                                                        status = "실시간 수음 종료"
                                                    } else if (checkSelfPermission(microphone) == PackageManager.PERMISSION_GRANTED) {
                                                        isStreaming = true
                                                        status = "실시간 수음 시작..."
                                                        streamJob = scope.launch {
                                                            try {
                                                                streamPcm(
                                                                    onRoute = { runOnUiThread { routeInfo = it } },
                                                                    onProgress = { total -> runOnUiThread { status = "실시간 수음 중 (${total} bytes)" } }
                                                                )
                                                            } catch (e: Exception) {
                                                                if (isStreaming) status = "실시간 수음 실패: ${e.message}"
                                                            } finally {
                                                                isStreaming = false
                                                            }
                                                        }
                                                    } else {
                                                        requestMicrophone.launch(microphone)
                                                    }
                                                }
                                            ) {
                                                Text(if (isStreaming) "실시간 수음 종료" else "실시간 수음 시작")
                                            }
                                            Button(enabled = !isCheckingLive && !sessionState.active && finishQuestion == null, onClick = {
                                                isCheckingLive = true
                                                showServiceState = false
                                                liveStatus = "Gemini Live 연결 확인 중..."
                                                scope.launch {
                                                    try {
                                                        liveStatus = checkLiveConnection()
                                                    } finally {
                                                        isCheckingLive = false
                                                    }
                                                }
                                            }) {
                                                Text("연결 테스트")
                                            }
                                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                                Button(
                                                    enabled = !sessionState.starting && !sessionState.stopping &&
                                                        !isCheckingLive && !isRecording && !isPlaying && !isStreaming &&
                                                        ((!sessionState.active && finishQuestion == null) || displayLiveStatus.endsWith("말씀하세요")),
                                                    onClick = {
                                                        if (sessionState.active) {
                                                            CompanionVoiceService.finishCurrentTurn()
                                                            return@Button
                                                        }
                                                        val active = finishQuestion
                                                        if (active != null) {
                                                            active.complete(Unit)
                                                            liveStatus = "질문 보내는 중..."
                                                        } else if (checkSelfPermission(microphone) != PackageManager.PERMISSION_GRANTED) {
                                                            requestMicrophone.launch(microphone)
                                                        } else {
                                                            showServiceState = false
                                                            val finished = CompletableDeferred<Unit>()
                                                            finishQuestion = finished
                                                            liveStatus = "Gemini Live 연결 중..."
                                                            liveJob = scope.launch {
                                                                try {
                                                                    liveStatus = runVoiceTurn(
                                                                        finished,
                                                                        { runOnUiThread { liveStatus = it } },
                                                                        { runOnUiThread { routeInfo = it } },
                                                                        { runOnUiThread { transcriptStatus = it } },
                                                                    )
                                                                } catch (e: CancellationException) {
                                                                    liveStatus = "질문 테스트 종료"
                                                                    throw e
                                                                } catch (e: IllegalStateException) {
                                                                    liveStatus = e.message ?: "질문 테스트 실패"
                                                                } catch (_: Exception) {
                                                                    liveStatus = "질문 테스트 실패"
                                                                } finally {
                                                                    finishQuestion = null
                                                                }
                                                            }
                                                        }
                                                    },
                                                ) {
                                                    Text(if (!sessionState.active && finishQuestion == null) "질문 시작" else "질문 보내기")
                                                }
                                            }
                                            Button(onClick = {
                                                isListeningTouch = !isListeningTouch
                                                touchStatus = if (isListeningTouch) "안경 오른쪽 다리를 2회 탭 해보세요" else "안경 터치 감지 종료"
                                            }) {
                                                Text(if (isListeningTouch) "안경 터치 감지 끄기" else "안경 터치 감지 켜기")
                                            }
                                            if (touchStatus.isNotEmpty()) Text(touchStatus, fontSize = 14.sp)
                                            Button(onClick = {
                                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                                                    checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
                                                ) {
                                                    requestBluetoothConnect.launch(Manifest.permission.BLUETOOTH_CONNECT)
                                                } else {
                                                    observeBle = !observeBle
                                                    if (!observeBle) bleStatusOverride = ""
                                                }
                                            }) {
                                                Text(if (observeBle) "BLE 관찰 끄기" else "BLE 관찰 켜기")
                                            }
                                            if (bleStatus.isNotEmpty()) Text(bleStatus, fontSize = 14.sp)
                                            TextButton(
                                                enabled = bleObserver != null && !scoProbeRunning && !sessionState.active,
                                                onClick = {
                                                    observeButtonOnly = !observeButtonOnly
                                                    android.util.Log.i("W610Ble", "Button observation only: $observeButtonOnly")
                                                },
                                            ) {
                                                Text(if (observeButtonOnly) "신호만 관찰 끄기" else "신호만 관찰 켜기")
                                            }
                                            TextButton(
                                                enabled = observeBle && observeButtonOnly &&
                                                    !scoProbeRunning && !sessionState.active,
                                                onClick = {
                                                    captureNextBleSample.set(true)
                                                    bleStatusOverride = "다음 순정 수음 한 번을 캡처합니다"
                                                },
                                            ) {
                                                Text("다음 BLE 음성 한 번 캡처")
                                            }
                                            TextButton(
                                                enabled = bleObserver != null && observeButtonOnly &&
                                                    !scoProbeRunning && !sessionState.active,
                                                onClick = { bleObserver?.requestMicrophoneStream() },
                                            ) {
                                                Text("BLE 수음 요청")
                                            }
                                            TextButton(
                                                enabled = bleObserver != null && observeButtonOnly &&
                                                    !scoProbeRunning && !sessionState.active,
                                                onClick = { bleObserver?.finishSampleCapture() },
                                            ) {
                                                Text("BLE 캡처 마침")
                                            }
                                            TextButton(
                                                enabled = bleObserver != null && !bleDecodeRunning && !isCheckingLive,
                                                onClick = {
                                                    val observer = bleObserver ?: return@TextButton
                                                    scope.launch {
                                                        bleDecodeRunning = true
                                                        bleStatusOverride = "저장된 소리 조각을 차례로 처리 중..."
                                                        try {
                                                            bleStatusOverride = withContext(Dispatchers.IO) {
                                                                observer.replayCachedSampleRealtime()
                                                            }
                                                        } catch (error: IOException) {
                                                            bleStatusOverride = "Opus 샘플 읽기 실패: ${error.message}"
                                                        } catch (error: IllegalArgumentException) {
                                                            bleStatusOverride = "Opus 설정 실패: ${error.message}"
                                                        } catch (error: IllegalStateException) {
                                                            bleStatusOverride = "Opus 디코딩 실패: ${error.message}"
                                                        } finally {
                                                            bleDecodeRunning = false
                                                        }
                                                    }
                                                },
                                            ) {
                                                Text("저장 샘플 순차 디코딩")
                                            }
                                            val speakerTestReady = !scoProbeRunning && !sessionState.active &&
                                                !isRecording && !isPlaying && !isStreaming &&
                                                !isCheckingLive && finishQuestion == null
                                            TextButton(
                                                enabled = speakerTestReady,
                                                onClick = { playSpeakerTest(false) },
                                            ) {
                                                Text("W610 스피커 시험음")
                                            }
                                            TextButton(
                                                enabled = speakerTestReady && bleObserver != null && observeButtonOnly,
                                                onClick = { playSpeakerTest(true) },
                                            ) {
                                                Text("시험음 재생 후 BLE 수음")
                                            }
                                            TextButton(
                                                enabled = !isCheckingLive && observeButtonOnly,
                                                onClick = { saveNextBleLiveInput = !saveNextBleLiveInput },
                                            ) {
                                                Text(if (saveNextBleLiveInput) "한 턴 입력 저장 끄기" else "한 턴 입력 저장 켜기")
                                            }
                                            TextButton(
                                                enabled = !isCheckingLive,
                                                onClick = { streamBleLiveInput = !streamBleLiveInput },
                                            ) {
                                                Text(if (streamBleLiveInput) "BLE 전송 · 실시간" else "BLE 전송 · 일괄")
                                            }
                                            TextButton(
                                                enabled = speakerTestReady && bleObserver != null &&
                                                    observeButtonOnly && !bleDecodeRunning,
                                                onClick = { startBleLiveTest(1) },
                                            ) {
                                                Text("BLE 말벗 한 턴 시험")
                                            }
                                            TextButton(
                                                enabled = speakerTestReady && bleObserver != null &&
                                                    observeButtonOnly && !bleDecodeRunning,
                                                onClick = { startBleLiveTest(2) },
                                            ) {
                                                Text("BLE 말벗 두 턴 시험")
                                            }
                                            Button(
                                                enabled = observeBle && !scoProbeRunning && !sessionState.active &&
                                                    !isRecording && !isPlaying && !isStreaming && !isCheckingLive &&
                                                    finishQuestion == null,
                                                onClick = { scoProbeRunning = true },
                                            ) {
                                                Text("SCO 상태 비교 시작")
                                            }
                                            if (scoProbeStatus.isNotEmpty()) Text(scoProbeStatus, fontSize = 14.sp)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            } else {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .navigationBarsPadding()
                                        .padding(horizontal = 20.dp, vertical = 18.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    val idleBottomHint = when {
                                        isGlassesReady -> "안경 뒤 버튼을 눌러도 대화가 시작돼요"
                                        isGlassesConnecting -> "안경과 연결하는 중이에요..."
                                        connectionWaitingTooLong -> "안경이 응답하지 않아요. 전원과 블루투스를 확인해 주세요."
                                        bleStatus.contains("연결 끊김") -> "안경 연결이 끊겼어요. 전원과 블루투스를 확인해 주세요."
                                        else -> "안경을 켠 뒤 위 '안경 미연결'을 눌러 다시 연결해 주세요"
                                    }
                                    Text(
                                        text = idleBottomHint,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = Color(0xFF6B5B47),
                                    )
                                    primaryCta()
                                    if (BuildConfig.DEBUG && showDevTools) {
                                        TextButton(onClick = { showDevTools = false }) {
                                            Text(
                                                text = "개발자 점검 도구 접기 ▴",
                                                fontSize = 12.sp,
                                                color = SsudamColors.TextSecondary,
                                            )
                                        }
                                    }
                                }
                            }
                            }
                        }
                    }
                }
                }
            }
        }
    }
}
