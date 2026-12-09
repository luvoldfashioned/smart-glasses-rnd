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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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
            var isListeningTouch by remember { mutableStateOf(false) }
            var touchCount by remember { mutableStateOf(0) }
            var touchStatus by remember { mutableStateOf("") }
            val sessionState by CompanionVoiceService.uiState.collectAsState()
            val scope = rememberCoroutineScope()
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
            val requestMicrophone = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { granted ->
                status = if (granted) "마이크 사용 허용됨" else "마이크 사용이 거부됐어요"
            }
            val startVoiceService = {
                CompanionVoiceService.markStarting()
                val intent = Intent(this@MainActivity, CompanionVoiceService::class.java)
                    .setAction(CompanionVoiceService.ACTION_START)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(intent)
                } else {
                    startService(intent)
                }
            }
            val requestNotifications = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) {
                startVoiceService()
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
                                    enabled = !sessionState.starting && !sessionState.stopping &&
                                        (sessionState.active || (!isCheckingLive && !isRecording && !isPlaying && !isStreaming && finishQuestion == null)),
                                    onClick = {
                                        if (sessionState.active) {
                                            startService(
                                                Intent(this@MainActivity, CompanionVoiceService::class.java)
                                                    .setAction(CompanionVoiceService.ACTION_STOP)
                                            )
                                        } else if (checkSelfPermission(microphone) != PackageManager.PERMISSION_GRANTED) {
                                            requestMicrophone.launch(microphone)
                                        } else {
                                            showServiceState = true
                                            if (
                                                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                                            ) {
                                                requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                                            } else {
                                                startVoiceService()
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
