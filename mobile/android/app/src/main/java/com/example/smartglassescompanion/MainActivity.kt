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
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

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
        if (!CompanionVoiceService.uiState.value.active) {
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
        volumeControlStream = AudioManager.STREAM_VOICE_CALL
        setContent {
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
            val displayTranscript = if (useServiceDisplay) sessionState.transcript else transcriptStatus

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
            var bleStatus by remember { mutableStateOf("") }
            var observeButtonOnly by remember { mutableStateOf(false) }
            var bleObserver by remember { mutableStateOf<W610BleObserver?>(null) }
            val captureNextBleSample = remember { AtomicBoolean(false) }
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
                bleStatus = "Gemini Live 연결 중"
                bleLiveJob = scope.launch {
                    try {
                        bleStatus = runBleLiveTest(
                            observer = observer,
                            turnCount = turnCount,
                            saveInput = saveInput,
                            streamInput = streamInput,
                            onStatus = { message -> runOnUiThread { bleStatus = message } },
                            onTranscript = { turn, reply ->
                                runOnUiThread {
                                    val entry = "${turn}턴\n나: ${reply.userText}\n말벗: ${reply.assistantText}"
                                    transcriptStatus = listOf(transcriptStatus, entry)
                                        .filter { it.isNotEmpty() }.joinToString("\n\n")
                                }
                            },
                        )
                    } catch (_: CancellationException) {
                        bleStatus = "뒤 버튼으로 BLE 대화를 중단했어요"
                    } catch (error: IllegalStateException) {
                        bleStatus = error.message ?: "BLE 말벗 시험 실패"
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
                        bleStatus = "W610 미디어 시험음 재생 완료"
                        android.util.Log.i("W610Ble", "Speaker test: playback completed")
                        if (requestMicrophone && observer != null &&
                            observer === bleObserver && observeButtonOnly
                        ) {
                            observer.requestMicrophoneStream()
                        }
                    } catch (error: IllegalStateException) {
                        bleStatus = error.message ?: "W610 미디어 재생 실패"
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
                if (!granted) bleStatus = "블루투스 권한을 허용해 주세요"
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
            DisposableEffect(bleStandbyActive) {
                if (!bleStandbyActive) return@DisposableEffect onDispose {}
                val observer = W610BleObserver(
                    context = this@MainActivity,
                    onEvent = { message -> runOnUiThread { bleStatus = message } },
                    captureNextSample = captureNextBleSample,
                    onRearButtonPress = {
                        runOnUiThread {
                            if (bleLiveJob?.isActive == true) {
                                android.util.Log.i("W610Ble", "BLE Live stopped by rear button")
                                bleLiveJob?.cancel()
                                bleObserver?.stopMicrophoneStream()
                                return@runOnUiThread
                            }
                            val state = CompanionVoiceService.uiState.value
                            val focused = hasWindowFocus()
                            android.util.Log.i("W610Ble", "Voice state: focused=$focused active=${state.active} starting=${state.starting} stopping=${state.stopping}")
                            if ((!state.active && !focused) || scoProbeRunning || observeButtonOnly || isPlaying) return@runOnUiThread
                            if (state.starting || state.stopping) return@runOnUiThread
                            if (state.active) {
                                android.util.Log.i("W610Ble", "Voice stop requested")
                                startService(
                                    Intent(this@MainActivity, CompanionVoiceService::class.java)
                                        .setAction(CompanionVoiceService.ACTION_STOP)
                                )
                            } else if (checkSelfPermission(microphone) == PackageManager.PERMISSION_GRANTED) {
                                if (transportMode == VoiceTransportMode.BLE) {
                                    bleObserver?.stopMicrophoneStream()
                                }
                                showServiceState = true
                                startVoiceService(false)
                            }
                        }
                    },
                )
                bleObserver = observer
                CompanionVoiceService.sharedBleObserver = observer
                observer.start()
                onDispose {
                    if (CompanionVoiceService.sharedBleObserver === observer) {
                        CompanionVoiceService.sharedBleObserver = null
                    }
                    bleObserver = null
                    captureNextBleSample.set(false)
                    observer.release()
                }
            }

            val requestMicrophone = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { granted ->
                status = if (granted) "마이크 사용 허용됨" else "마이크 사용이 거부됐어요"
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

            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    if (showHistory) {
                        SessionHistoryScreen(onClose = { showHistory = false })
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .safeDrawingPadding()
                                .verticalScroll(rememberScrollState())
                                .padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            Text(
                                text = "쓰담 말벗",
                                fontSize = 28.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = displayLiveStatus.ifEmpty { status },
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(20.dp),
                                )
                            }
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                Button(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(68.dp),
                                    enabled = !scoProbeRunning && !sessionState.starting && !sessionState.stopping &&
                                        (sessionState.active || (!isCheckingLive && !isRecording && !isPlaying && !isStreaming && finishQuestion == null)),
                                    onClick = {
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
                                    },
                                ) {
                                    Text(
                                        text = when {
                                            sessionState.starting -> "연결 중…"
                                            sessionState.stopping -> "대화 종료 중…"
                                            sessionState.active -> "대화 종료"
                                            else -> "대화 시작"
                                        },
                                        fontSize = 22.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                            OutlinedButton(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(56.dp),
                                enabled = !sessionState.active && !sessionState.starting && !sessionState.stopping,
                                onClick = { showHistory = true },
                            ) {
                                Text("지난 대화 다시 보기", fontSize = 18.sp)
                            }
                            if (displayTranscript.isNotEmpty()) {
                                OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                                    Text(
                                        text = displayTranscript,
                                        fontSize = 18.sp,
                                        lineHeight = 26.sp,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(max = 260.dp)
                                            .verticalScroll(rememberScrollState())
                                            .padding(16.dp),
                                    )
                                }
                            }
                            if (BuildConfig.DEBUG) {
                                TextButton(onClick = { showDevTools = !showDevTools }) {
                                    Text(
                                        text = if (showDevTools) "개발자 점검 도구 접기" else "개발자 점검 도구 펼치기",
                                        fontSize = 14.sp,
                                    )
                                }
                                if (showDevTools) {
                                    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(16.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            Text(displayRoute, fontSize = 14.sp)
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
                                                    if (!observeBle) bleStatus = ""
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
                                                    bleStatus = "다음 순정 수음 한 번을 캡처합니다"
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
                                                        bleStatus = "저장된 소리 조각을 차례로 처리 중..."
                                                        try {
                                                            bleStatus = withContext(Dispatchers.IO) {
                                                                observer.replayCachedSampleRealtime()
                                                            }
                                                        } catch (error: IOException) {
                                                            bleStatus = "Opus 샘플 읽기 실패: ${error.message}"
                                                        } catch (error: IllegalArgumentException) {
                                                            bleStatus = "Opus 설정 실패: ${error.message}"
                                                        } catch (error: IllegalStateException) {
                                                            bleStatus = "Opus 디코딩 실패: ${error.message}"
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
                }
            }
        }
    }
}
