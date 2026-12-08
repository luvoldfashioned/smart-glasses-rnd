package com.example.smartglassescompanion

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRouting
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.WebSocket
import org.json.JSONObject

class MainActivity : ComponentActivity() {
    private var recorder: MediaRecorder? = null
    private var player: MediaPlayer? = null
    private var streamJob: Job? = null
    private var liveJob: Job? = null

    private fun formatDevice(device: AudioDeviceInfo?): String {
        if (device == null) return "장치 미확인"
        val typeName = when (device.type) {
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> "내장 마이크"
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "내장 스피커"
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "블루투스 통화(SCO)"
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "블루투스 미디어(A2DP)"
            AudioDeviceInfo.TYPE_BLE_HEADSET -> "BLE 헤드셋"
            else -> "TYPE_${device.type}"
        }
        return "${device.productName} ($typeName)"
    }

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
                    onRoute("재생 장치: ${formatDevice(router.routedDevice)}")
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
                    onRoute("재생 장치: ${formatDevice(device)}")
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
        disableBluetoothMic()
    }

    private suspend fun enableBluetoothMic(w610Only: Boolean = false): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        val audioManager = getSystemService(AudioManager::class.java)
        val btMic = audioManager.availableCommunicationDevices.firstOrNull {
            if (w610Only) it.isW610Audio() else {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
            }
        } ?: return false
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        val selected = audioManager.setCommunicationDevice(btMic)
        if (selected) delay(500)
        return selected
    }

    private fun disableBluetoothMic() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val audioManager = getSystemService(AudioManager::class.java)
        audioManager.clearCommunicationDevice()
        audioManager.mode = AudioManager.MODE_NORMAL
    }

    @SuppressLint("MissingPermission")
    private suspend fun streamPcm(
        onRoute: (String) -> Unit,
        onProgress: (Long) -> Unit,
        manageBluetooth: Boolean = true,
        onChunk: ((AudioRecord, ByteArray, Int) -> Boolean)? = null,
    ) = withContext(Dispatchers.IO) {
        if (manageBluetooth) enableBluetoothMic()
        val sampleRate = 16_000
        val chunkBytes = 1280
        val minBuffer = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val audioRecord = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBuffer, chunkBytes * 4)
        )
        val buffer = ByteArray(chunkBytes)
        var totalBytes = 0L
        try {
            check(audioRecord.state == AudioRecord.STATE_INITIALIZED) { "AudioRecord 초기화 실패" }
            audioRecord.addOnRoutingChangedListener(
                AudioRouting.OnRoutingChangedListener { router ->
                    onRoute("실시간 수음 장치: ${formatDevice(router.routedDevice)}")
                },
                Handler(Looper.getMainLooper())
            )
            audioRecord.startRecording()
            runOnUiThread { onRoute("실시간 수음 장치: ${formatDevice(audioRecord.routedDevice)}") }
            while (currentCoroutineContext().isActive) {
                val readCount = audioRecord.read(buffer, 0, buffer.size)
                if (onChunk != null) {
                    check(readCount >= 0) { "W610에서 음성을 읽지 못했습니다" }
                    if (readCount > 0 && !onChunk(audioRecord, buffer, readCount)) break
                }
                if (readCount > 0) {
                    totalBytes += readCount
                    runOnUiThread { onProgress(totalBytes) }
                }
            }
        } finally {
            runCatching { audioRecord.stop() }
            audioRecord.release()
            if (manageBluetooth) disableBluetoothMic()
        }
    }

    private suspend fun runVoiceTurn(
        finishQuestion: CompletableDeferred<Unit>,
        onStatus: (String) -> Unit,
        onRoute: (String) -> Unit,
        onTranscript: (String) -> Unit = {},
    ): String = withLiveConnection { socket, messages ->
        runVoiceTurnInSession(socket, messages, finishQuestion, onStatus, onRoute, onTranscript)
    }

    private suspend fun runVoiceSession(
        onTurnReady: (CompletableDeferred<Unit>) -> Unit,
        onStatus: (String) -> Unit,
        onRoute: (String) -> Unit,
        onTranscript: (String) -> Unit = {},
    ): String = withLiveConnection { socket, messages ->
        try {
            val outputDevice = acquireW610CommunicationDevice()
            var turn = 1
            while (currentCoroutineContext().isActive) {
                while (messages.tryReceive().isSuccess) Unit
                val finishTurn = CompletableDeferred<Unit>()
                runOnUiThread { onTurnReady(finishTurn) }
                runVoiceTurnInSession(
                    socket = socket,
                    messages = messages,
                    finishQuestion = finishTurn,
                    onStatus = { status -> onStatus("${turn}턴 · $status") },
                    onRoute = onRoute,
                    onTranscript = onTranscript,
                    existingOutputDevice = outputDevice,
                    autoFinishQuestion = true,
                )
                turn += 1
            }
            "연속 대화 종료 · 마이크 해제"
        } finally {
            disableBluetoothMic()
        }
    }

    private suspend fun acquireW610CommunicationDevice(): AudioDeviceInfo {
        check(enableBluetoothMic(w610Only = true)) { "W610을 연결한 뒤 다시 시도하세요" }
        val audioManager = getSystemService(AudioManager::class.java)
        // 장치 지정이 성공해도 Android가 통화 경로를 확정하기까지 시간이 걸릴 수 있다.
        return withTimeoutOrNull(3_000) {
            var device = audioManager.communicationDevice
            while (!device.isW610Audio()) {
                delay(50)
                device = audioManager.communicationDevice
            }
            device
        } ?: error("W610 통화 경로 전환 시간이 초과됐습니다. 안경 연결을 확인해 주세요.")
    }

    private suspend fun runVoiceTurnInSession(
        socket: WebSocket,
        messages: ReceiveChannel<JSONObject>,
        finishQuestion: CompletableDeferred<Unit>,
        onStatus: (String) -> Unit,
        onRoute: (String) -> Unit,
        onTranscript: (String) -> Unit = {},
        existingOutputDevice: AudioDeviceInfo? = null,
        autoFinishQuestion: Boolean = false,
    ): String = coroutineScope {
        val manageBluetooth = existingOutputDevice == null
        try {
            val outputDevice = existingOutputDevice ?: acquireW610CommunicationDevice()
            val pendingReply = async { receiveLiveReply(messages) }
            val routeDeadline = SystemClock.elapsedRealtime() + 1_000
            var routeReady = false
            var sentBytes = 0
            var peak = 0
            var consecutiveSpeechMs = 0
            var silenceMs = 0
            var heardSpeech = false
            val preRoll = ArrayDeque<ByteArray>()
            // 녹음을 끝낸 뒤에도 답변 재생이 끝날 때까지 안경 통화 경로를 유지한다.
            withTimeoutOrNull(15_000) {
                streamPcm(onRoute = {}, onProgress = {}, manageBluetooth = false) { recorder, buffer, size ->
                    if (finishQuestion.isCompleted) return@streamPcm false
                    val input = recorder.routedDevice
                    if (!input.isW610Audio()) {
                        // 경로 전환 중에는 폰 마이크에서 읽힌 버퍼를 버린다.
                        check(!routeReady && SystemClock.elapsedRealtime() < routeDeadline) { "녹음 장치가 W610으로 확인되지 않았습니다" }
                        return@streamPcm true
                    }
                    if (!routeReady) {
                        routeReady = true
                        runOnUiThread {
                            onRoute("녹음 장치: ${formatDevice(input)}")
                            onStatus("말씀하세요")
                        }
                    }
                    val framePeak = pcmPeak(buffer, size)
                    peak = maxOf(peak, framePeak)
                    if (autoFinishQuestion && !heardSpeech) {
                        if (preRoll.size == 25) preRoll.removeFirst()
                        preRoll.addLast(buffer.copyOf(size))
                        consecutiveSpeechMs = if (pcmHasSustainedLevel(buffer, size)) {
                            consecutiveSpeechMs + size / 32
                        } else {
                            0
                        }
                        if (consecutiveSpeechMs < 80) return@streamPcm true
                        heardSpeech = true
                        for (frame in preRoll) {
                            check(socket.sendQuestionAudio(frame, frame.size)) { "질문 음성을 보내지 못했습니다" }
                            sentBytes += frame.size
                        }
                        preRoll.clear()
                    } else {
                        check(socket.sendQuestionAudio(buffer, size)) { "질문 음성을 보내지 못했습니다" }
                        sentBytes += size
                        if (autoFinishQuestion) {
                            silenceMs = if (pcmHasSustainedLevel(buffer, size)) 0 else silenceMs + size / 32
                        }
                    }
                    silenceMs < 2_000
                }
            }
            val speechEndAt = SystemClock.elapsedRealtime()
            check(!autoFinishQuestion || heardSpeech || finishQuestion.isCompleted) {
                "말소리를 감지하지 못했습니다. 안경 마이크를 확인하고 다시 시작해 주세요."
            }
            if (autoFinishQuestion && finishQuestion.isCompleted && !heardSpeech) {
                for (frame in preRoll) {
                    check(socket.sendQuestionAudio(frame, frame.size)) { "질문 음성을 보내지 못했습니다" }
                    sentBytes += frame.size
                }
            }
            check(sentBytes > 0) { "질문 음성을 보내지 못했습니다" }
            socket.finishQuestionAudio(addTrailingSilence = !autoFinishQuestion)
            val finishSentAt = SystemClock.elapsedRealtime()
            runOnUiThread {
                onStatus("답변 기다리는 중...")
                onRoute("W610 입력 ${sentBytes / 32}ms · 최대 신호 $peak/32768")
            }
            val reply = withTimeoutOrNull(20_000) { pendingReply.await() }
                ?: error("Gemini 음성 답변 대기 시간이 초과됐습니다")
            val replyReadyAt = SystemClock.elapsedRealtime()
            val transcript = buildString {
                if (reply.userText.isNotEmpty()) append("나: ${reply.userText}")
                if (reply.assistantText.isNotEmpty()) {
                    if (isNotEmpty()) append("\n")
                    append("말벗: ${reply.assistantText}")
                }
            }
            runOnUiThread {
                if (transcript.isNotEmpty()) onTranscript(transcript)
                onStatus("답변 재생 중...")
            }
            playLiveReply(reply.audio, outputDevice) { route ->
                val playStartAt = SystemClock.elapsedRealtime()
                val finishMs = finishSentAt - speechEndAt
                val replyMs = replyReadyAt - finishSentAt
                val playPrepMs = playStartAt - replyReadyAt
                val afterDetectMs = playStartAt - speechEndAt
                Log.i(
                    "SsudamLive",
                    "latency silence=${silenceMs}ms finish=${finishMs}ms reply=${replyMs}ms playPrep=${playPrepMs}ms afterDetect=${afterDetectMs}ms"
                )
                runOnUiThread {
                    onRoute("녹음·재생: ${formatDevice(route)} · 지연 무음${silenceMs}+전송${finishMs}+응답${replyMs}+준비${playPrepMs}ms")
                }
            }
            "한 턴 완료 · 마이크 해제"
        } finally {
            if (manageBluetooth) disableBluetoothMic()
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
                    onRoute("녹음 장치: ${formatDevice(router.routedDevice)}")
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
                    onRoute("녹음 장치: ${formatDevice(device)}")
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
            var isSessionActive by remember { mutableStateOf(false) }
            var isListeningTouch by remember { mutableStateOf(false) }
            var touchCount by remember { mutableStateOf(0) }
            var touchStatus by remember { mutableStateOf("") }
            val scope = rememberCoroutineScope()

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

            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)
            ) {
                Text(status)
                Text(routeInfo)
                Button(
                    enabled = !isRecording && !isPlaying && !isStreaming && !isSessionActive && finishQuestion == null,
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
                    enabled = !isRecording && !isPlaying && !isStreaming && !isSessionActive && finishQuestion == null,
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
                    enabled = !isRecording && !isPlaying && !isSessionActive && finishQuestion == null,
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
                                        onRoute = { routeInfo = it },
                                        onProgress = { total -> status = "실시간 수음 중 (${total} bytes)" }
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
                if (BuildConfig.DEBUG) {
                    Button(enabled = !isCheckingLive && !isSessionActive && finishQuestion == null, onClick = {
                        isCheckingLive = true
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
                            enabled = !isCheckingLive && !isRecording && !isPlaying && !isStreaming &&
                                ((!isSessionActive && finishQuestion == null) || liveStatus.endsWith("말씀하세요")),
                            onClick = {
                                val active = finishQuestion
                                if (active != null) {
                                    active.complete(Unit)
                                    liveStatus = "질문 보내는 중..."
                                } else if (checkSelfPermission(microphone) != PackageManager.PERMISSION_GRANTED) {
                                    requestMicrophone.launch(microphone)
                                } else {
                                    val finished = CompletableDeferred<Unit>()
                                    finishQuestion = finished
                                    liveStatus = "Gemini Live 연결 중..."
                                    liveJob = scope.launch {
                                        try {
                                            liveStatus = runVoiceTurn(
                                                finished,
                                                { liveStatus = it },
                                                { routeInfo = it },
                                                { transcriptStatus = it },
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
                            Text(if (!isSessionActive && finishQuestion == null) "질문 시작" else "질문 보내기")
                        }
                        Button(
                            enabled = isSessionActive || (!isCheckingLive && !isRecording && !isPlaying && !isStreaming && finishQuestion == null),
                            onClick = {
                                if (isSessionActive) {
                                    liveJob?.cancel()
                                    liveJob = null
                                } else if (checkSelfPermission(microphone) != PackageManager.PERMISSION_GRANTED) {
                                    requestMicrophone.launch(microphone)
                                } else {
                                    isSessionActive = true
                                    transcriptStatus = ""
                                    liveStatus = "연속 대화 연결 중..."
                                    liveJob = scope.launch {
                                        try {
                                            liveStatus = runVoiceSession(
                                                onTurnReady = { finishQuestion = it },
                                                onStatus = { liveStatus = it },
                                                onRoute = { routeInfo = it },
                                                onTranscript = { line ->
                                                    transcriptStatus = if (transcriptStatus.isEmpty()) line else "$transcriptStatus\n\n$line"
                                                },
                                            )
                                        } catch (e: CancellationException) {
                                            liveStatus = "연속 대화 종료 · 마이크 해제"
                                            throw e
                                        } catch (e: IllegalStateException) {
                                            liveStatus = e.message ?: "연속 대화 실패"
                                        } catch (_: Exception) {
                                            liveStatus = "연속 대화 실패"
                                        } finally {
                                            finishQuestion = null
                                            isSessionActive = false
                                        }
                                    }
                                }
                            },
                        ) {
                            Text(if (isSessionActive) "연속 대화 종료" else "연속 대화 시작")
                        }
                    }
                    if (liveStatus.isNotEmpty()) Text(liveStatus)
                    if (transcriptStatus.isNotEmpty()) {
                        Text(
                            text = transcriptStatus,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 180.dp)
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 16.dp),
                        )
                    }
                    Button(onClick = {
                        isListeningTouch = !isListeningTouch
                        touchStatus = if (isListeningTouch) "안경 오른쪽 다리를 2회 탭 해보세요" else "안경 터치 감지 종료"
                    }) {
                        Text(if (isListeningTouch) "안경 터치 감지 끄기" else "안경 터치 감지 켜기")
                    }
                    if (touchStatus.isNotEmpty()) Text(touchStatus)
                }
            }
        }
    }
}
