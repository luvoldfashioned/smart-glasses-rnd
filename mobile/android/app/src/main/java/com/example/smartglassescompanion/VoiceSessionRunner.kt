package com.example.smartglassescompanion

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRouting
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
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
import java.util.concurrent.atomic.AtomicInteger

private data class PendingTurnSave(
    val sessionId: String,
    val turnIndex: Int,
    val userText: String,
    val assistantText: String,
)

internal fun formatAudioDevice(device: AudioDeviceInfo?): String {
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

internal suspend fun Context.enableBluetoothMic(w610Only: Boolean = false): Boolean {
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

internal fun Context.disableBluetoothMic() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    val audioManager = getSystemService(AudioManager::class.java)
    audioManager.clearCommunicationDevice()
    audioManager.mode = AudioManager.MODE_NORMAL
}

@SuppressLint("MissingPermission")
internal suspend fun Context.streamPcm(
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
                onRoute("실시간 수음 장치: ${formatAudioDevice(router.routedDevice)}")
            },
            Handler(Looper.getMainLooper())
        )
        audioRecord.startRecording()
        onRoute("실시간 수음 장치: ${formatAudioDevice(audioRecord.routedDevice)}")
        while (currentCoroutineContext().isActive) {
            val readCount = audioRecord.read(buffer, 0, buffer.size)
            if (onChunk != null) {
                check(readCount >= 0) { "W610에서 음성을 읽지 못했습니다" }
                if (readCount > 0 && !onChunk(audioRecord, buffer, readCount)) break
            }
            if (readCount > 0) {
                totalBytes += readCount
                onProgress(totalBytes)
            }
        }
    } finally {
        runCatching { audioRecord.stop() }
        audioRecord.release()
        if (manageBluetooth) disableBluetoothMic()
    }
}

internal suspend fun Context.acquireW610CommunicationDevice(): AudioDeviceInfo {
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

internal suspend fun Context.runVoiceTurn(
    finishQuestion: CompletableDeferred<Unit>,
    onStatus: (String) -> Unit,
    onRoute: (String) -> Unit,
    onTranscript: (String) -> Unit = {},
): String = withLiveConnection(context = this) { socket, messages ->
    runVoiceTurnInSession(socket, messages, finishQuestion, onStatus, onRoute, onTranscript)
}

internal fun formatTurnEntry(userText: String, assistantText: String): String = buildString {
    if (userText.isNotEmpty()) append("나: $userText")
    if (assistantText.isNotEmpty()) {
        if (isNotEmpty()) append("\n")
        append("말벗: $assistantText")
    }
}

private const val OPENING_GREETING_PROMPT =
    "어르신이 대화를 시작하셨습니다. 안내에 맞춰 자연스러운 한국어 한 문장으로 짧게 먼저 인사해 주세요."

private suspend fun playOpeningGreeting(
    socket: WebSocket,
    messages: ReceiveChannel<JSONObject>,
    device: AudioDeviceInfo,
    onStatus: (String) -> Unit,
    onTranscript: (String) -> Unit,
    onPartialTranscript: (String, String) -> Unit = { _, _ -> },
): String {
    while (messages.tryReceive().isSuccess) Unit
    onStatus("인사 준비 중...")
    check(socket.sendPromptText(OPENING_GREETING_PROMPT)) { "인사 요청을 보내지 못했습니다" }
    val reply = streamLiveReply(
        messages = messages,
        device = device,
        onPartialTranscript = onPartialTranscript,
    ) {
        onStatus("인사하는 중...")
    }
    if (reply.assistantText.isNotEmpty()) onTranscript("말벗: ${reply.assistantText}")
    return reply.assistantText
}

internal suspend fun Context.runVoiceSession(
    onTurnReady: (CompletableDeferred<Unit>) -> Unit,
    onStatus: (String) -> Unit,
    onRoute: (String) -> Unit,
    onTranscript: (String) -> Unit = {},
    onPartialTranscript: (String, String) -> Unit = { _, _ -> },
    playStartChime: Boolean = true,
    transport: VoiceAudioTransport = ScoVoiceTransport(this),
): String {
    var injectedNoteIds: List<String>? = null
    return withLiveConnection(
        manualActivity = transport.manualActivity,
        context = this,
        onInjectedNoteIds = { injectedNoteIds = it },
    ) { socket, messages ->
    coroutineScope {
    var outputDevice: AudioDeviceInfo? = null
    var serverSessionId: String? = null
    val recordedTurns = AtomicInteger(0)
    val pendingTurns = Channel<PendingTurnSave>(Channel.UNLIMITED)
    val turnSaverJob = launch(NonCancellable + Dispatchers.IO) {
        for (item in pendingTurns) {
            if (saveServerTurn(item.sessionId, item.turnIndex, item.userText, item.assistantText)) {
                recordedTurns.incrementAndGet()
            }
        }
    }
    var endedNormally = false
    var endedByNoSpeech = false
    var skipEndAudio = false
    var endReason = "연속 대화 종료 · 마이크 해제"
    try {
        val device = transport.prepare()
        outputDevice = device
        serverSessionId = startServerSession()
        if (playStartChime && transport.playSessionChimes) playReadyChime(device)
        val greeting = playOpeningGreeting(socket, messages, device, onStatus, onTranscript, onPartialTranscript)
        val sid = serverSessionId
        if (sid != null && greeting.isNotEmpty()) {
            pendingTurns.trySend(PendingTurnSave(sid, 0, "", greeting))
        }
        var turn = 1
        while (currentCoroutineContext().isActive) {
            while (messages.tryReceive().isSuccess) Unit
            val finishTurn = CompletableDeferred<Unit>()
            onTurnReady(finishTurn)
            val currentTurn = turn
            val outcome = transport.runTurn(
                socket = socket,
                messages = messages,
                outputDevice = device,
                finishQuestion = finishTurn,
                onStatus = { status -> onStatus("${turn}턴 · $status") },
                onRoute = onRoute,
                onTranscript = onTranscript,
                onPartialTranscript = onPartialTranscript,
                onTurnRecorded = { userText, assistantText ->
                    val activeSid = serverSessionId ?: return@runTurn
                    pendingTurns.trySend(PendingTurnSave(activeSid, currentTurn, userText, assistantText))
                },
            )
            when (outcome) {
                TurnOutcome.CONTINUE -> turn += 1
                TurnOutcome.END_SILENT -> {
                    endedNormally = true
                    endedByNoSpeech = true
                    endReason = "응답이 없어 대화를 마쳤어요"
                    break
                }
                TurnOutcome.END_BY_BUTTON -> {
                    endedNormally = true
                    endedByNoSpeech = false
                    endReason = "안경 버튼으로 대화를 마쳤어요"
                    break
                }
                TurnOutcome.END_BY_VOICE -> {
                    endedNormally = true
                    skipEndAudio = true
                    endReason = "말씀에 따라 대화를 마쳤어요"
                    break
                }
                TurnOutcome.END_BY_VOICE_SILENT -> {
                    endedNormally = true
                    skipEndAudio = false
                    endReason = "말씀에 따라 대화를 마쳤어요"
                    break
                }
            }
        }
        endReason
    } finally {
        withContext(NonCancellable) {
            pendingTurns.close()
            if (!endedNormally) transport.stopCapture()
            if (!skipEndAudio) {
                outputDevice?.let { device ->
                    if (transport.playSessionChimes) {
                        if (runCatching { playEndChime(device) }.isSuccess) {
                            // 블루투스 출력 버퍼에 남은 종료음 여운이 끊기지 않도록 대기한다.
                            delay(350)
                        }
                    } else if (transport.playEndVoiceCue) {
                        runCatching { playEndVoiceCue(device, noSpeech = endedByNoSpeech) }
                    }
                }
            }
            transport.release()
            withTimeoutOrNull(10_000) { turnSaverJob.join() }
            serverSessionId?.let { sid ->
                if (recordedTurns.get() > 0) {
                    completeServerSession(sid, injectedNoteIds)
                } else {
                    deleteServerSession(sid)
                }
            }
        }
    }
    }
    }
}

internal suspend fun Context.runVoiceTurnInSession(
    socket: WebSocket,
    messages: ReceiveChannel<JSONObject>,
    finishQuestion: CompletableDeferred<Unit>,
    onStatus: (String) -> Unit,
    onRoute: (String) -> Unit,
    onTranscript: (String) -> Unit = {},
    onPartialTranscript: (String, String) -> Unit = { _, _ -> },
    existingOutputDevice: AudioDeviceInfo? = null,
    autoFinishQuestion: Boolean = false,
    onTurnRecorded: (suspend (String, String) -> Unit)? = null,
    onEndRequested: () -> Unit = {},
): String = coroutineScope {
    val manageBluetooth = existingOutputDevice == null
    var saveTurnJob: Job? = null
    try {
        val outputDevice = existingOutputDevice ?: acquireW610CommunicationDevice()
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
                    Log.i("SsudamLive", "W610 capture ready")
                    onRoute("녹음 장치: ${formatAudioDevice(input)}")
                    onStatus("말씀하세요")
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
        Log.i("SsudamLive", "input sentMs=${sentBytes / 32} peak=$peak heardSpeech=$heardSpeech silence=${silenceMs}ms")
        onStatus("답변 기다리는 중...")
        onRoute("W610 입력 ${sentBytes / 32}ms · 최대 신호 $peak/32768")
        val reply = streamLiveReply(
            messages = messages,
            device = outputDevice,
            socket = socket,
            onPartialTranscript = onPartialTranscript,
        ) { route ->
            onStatus("답변 재생 중...")
            val playStartAt = SystemClock.elapsedRealtime()
            val finishMs = finishSentAt - speechEndAt
            val firstAudioMs = playStartAt - finishSentAt
            val afterDetectMs = playStartAt - speechEndAt
            Log.i(
                "SsudamLive",
                "latency silence=${silenceMs}ms finish=${finishMs}ms firstAudio=${firstAudioMs}ms afterDetect=${afterDetectMs}ms"
            )
            onRoute("녹음·재생: ${formatAudioDevice(route)} · 지연 무음${silenceMs}+전송${finishMs}+첫소리${firstAudioMs}ms")
        }
        val transcript = formatTurnEntry(reply.userText, reply.assistantText)
        if (transcript.isNotEmpty()) onTranscript(transcript)
        if (onTurnRecorded != null && (reply.userText.isNotEmpty() || reply.assistantText.isNotEmpty())) {
            // 답변 재생 지연을 늘리지 않기 위해 턴 저장을 병렬로 시작한다.
            saveTurnJob = launch(NonCancellable) {
                onTurnRecorded(reply.userText, reply.assistantText)
            }
        }
        if (reply.endRequested) onEndRequested()
        "한 턴 완료 · 마이크 해제"
    } finally {
        withContext(NonCancellable) {
            withTimeoutOrNull(5_000) { saveTurnJob?.join() }
        }
        if (manageBluetooth) disableBluetoothMic()
    }
}
