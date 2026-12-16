package com.example.smartglassescompanion

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.os.Build
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.WebSocket
import org.json.JSONObject

internal enum class VoiceTransportMode {
    SCO,
    BLE,
}

internal enum class TurnOutcome {
    CONTINUE,
    END_SILENT,
    END_BY_BUTTON,
    END_BY_VOICE,
    END_BY_VOICE_SILENT,
}

private val EXIT_UTTERANCE_KEYWORDS = listOf(
    "그만할게", "그만할래", "그만하자", "그만해요", "그만둘게", "그만얘기", "그만이야기",
    "대화종료", "대화끝", "대화그만", "종료해", "종료할게", "끝내줘", "끝낼게", "꺼줘",
    "이제쉴게", "이만쉴게", "이만끊을게", "다음에또얘기", "다음에또이야기",
    "나중에또얘기", "나중에또이야기", "잘자", "안녕히계세요",
)

internal fun isExitUtterance(userText: String): Boolean {
    val normalized = userText.filter { it.isLetterOrDigit() }
    return normalized.isNotEmpty() && EXIT_UTTERANCE_KEYWORDS.any { normalized.contains(it) }
}

private fun isMeaningfulTranscript(text: String): Boolean =
    text.replace(Regex("<[^>]*>|\\{[^}]*\\}"), "").isNotBlank()

internal interface VoiceAudioTransport {
    val mode: VoiceTransportMode
    val manualActivity: Boolean
    val playSessionChimes: Boolean
    val playEndVoiceCue: Boolean get() = false
    suspend fun prepare(): AudioDeviceInfo
    suspend fun runTurn(
        socket: WebSocket,
        messages: ReceiveChannel<JSONObject>,
        outputDevice: AudioDeviceInfo,
        finishQuestion: CompletableDeferred<Unit>,
        onStatus: (String) -> Unit,
        onRoute: (String) -> Unit,
        onTranscript: (String) -> Unit,
        onPartialTranscript: (String, String) -> Unit = { _, _ -> },
        onTurnRecorded: suspend (String, String) -> Unit,
    ): TurnOutcome
    fun stopCapture() {}
    fun release() {}
}

internal class ScoVoiceTransport(
    private val context: Context,
) : VoiceAudioTransport {
    override val mode = VoiceTransportMode.SCO
    override val manualActivity = false
    override val playSessionChimes = true

    override suspend fun prepare(): AudioDeviceInfo = context.acquireW610CommunicationDevice()

    override suspend fun runTurn(
        socket: WebSocket,
        messages: ReceiveChannel<JSONObject>,
        outputDevice: AudioDeviceInfo,
        finishQuestion: CompletableDeferred<Unit>,
        onStatus: (String) -> Unit,
        onRoute: (String) -> Unit,
        onTranscript: (String) -> Unit,
        onPartialTranscript: (String, String) -> Unit,
        onTurnRecorded: suspend (String, String) -> Unit,
    ): TurnOutcome {
        var lastUserText = ""
        var toolEndRequested = false
        context.runVoiceTurnInSession(
            socket = socket,
            messages = messages,
            finishQuestion = finishQuestion,
            onStatus = onStatus,
            onRoute = onRoute,
            onTranscript = onTranscript,
            onPartialTranscript = onPartialTranscript,
            existingOutputDevice = outputDevice,
            autoFinishQuestion = true,
            onTurnRecorded = { userText, assistantText ->
                lastUserText = userText
                onTurnRecorded(userText, assistantText)
            },
            onEndRequested = { toolEndRequested = true },
        )
        return if (toolEndRequested || isExitUtterance(lastUserText)) {
            TurnOutcome.END_BY_VOICE
        } else {
            TurnOutcome.CONTINUE
        }
    }

    override fun release() {
        context.disableBluetoothMic()
    }
}

internal class BleVoiceTransport(
    private val context: Context,
    private val sharedObserver: W610BleObserver? = null,
    private val onRearButtonStop: () -> Unit = {},
) : VoiceAudioTransport {
    override val mode = VoiceTransportMode.BLE
    override val manualActivity = true
    override val playSessionChimes = false
    override val playEndVoiceCue = true

    private var activeObserver: W610BleObserver? = null
    private var ownsObserver = false
    @Volatile private var stoppedForExit = false

    override suspend fun prepare(): AudioDeviceInfo {
        stoppedForExit = false
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            error("블루투스 권한을 허용한 뒤 다시 시도해 주세요")
        }
        val output = context.requireW610MediaOutput()
        val observer = sharedObserver ?: W610BleObserver(
            context = context,
            onEvent = {},
            captureNextSample = AtomicBoolean(false),
            onRearButtonPress = onRearButtonStop,
        ).also {
            ownsObserver = true
            it.start()
        }
        activeObserver = observer
        val ready = withTimeoutOrNull(8_000) {
            while (!observer.isReady()) delay(50)
            true
        } == true
        if (!ready) {
            release()
            error("W610 BLE 연결 시간이 초과됐습니다. 안경 연결을 확인해 주세요.")
        }
        return output
    }

    override suspend fun runTurn(
        socket: WebSocket,
        messages: ReceiveChannel<JSONObject>,
        outputDevice: AudioDeviceInfo,
        finishQuestion: CompletableDeferred<Unit>,
        onStatus: (String) -> Unit,
        onRoute: (String) -> Unit,
        onTranscript: (String) -> Unit,
        onPartialTranscript: (String, String) -> Unit,
        onTurnRecorded: suspend (String, String) -> Unit,
    ): TurnOutcome = coroutineScope {
        val observer = checkNotNull(activeObserver) { "W610 BLE 연결이 준비되지 않았습니다" }
        onStatus("말씀하세요")
        onRoute("BLE 수음 · ${formatAudioDevice(outputDevice)}")
        var firstPcmAt = 0L
        var firstSendAt = 0L
        var receivedPcmBytes = 0
        var sentBytes = 0
        var heardSpeech = false
        var consecutiveSpeechMs = 0
        var silenceMs = 0
        var earlyFinishSent = false
        val preRoll = ArrayDeque<BlePcm>()
        fun sendFrame(frame: BlePcm) {
            if (firstSendAt == 0L) {
                check(socket.send("""{"realtimeInput":{"activityStart":{}}}""")) { "BLE 발화 시작을 보내지 못했습니다" }
                firstSendAt = SystemClock.elapsedRealtime()
            }
            check(socket.sendQuestionAudio(frame.bytes, frame.bytes.size, frame.sampleRate)) { "BLE 음성을 Gemini에 보내지 못했습니다" }
            sentBytes += frame.bytes.size
        }
        val input = coroutineScope {
            val frames = Channel<BlePcm>(capacity = 64)
            val recording = async {
                try {
                    observer.capturePcmForLive { frame ->
                        if (frames.trySend(frame).isFailure) {
                            frames.close(IllegalStateException("BLE 음성 전송 대기열이 가득 찼습니다"))
                        }
                    }
                } finally {
                    frames.close()
                }
            }
            for (frame in frames) {
                if (firstPcmAt == 0L) firstPcmAt = SystemClock.elapsedRealtime()
                receivedPcmBytes += frame.bytes.size
                val frameMs = (frame.bytes.size * 1_000) / (frame.sampleRate * 2)
                val loud = pcmHasSustainedLevel(frame.bytes, frame.bytes.size)
                if (!heardSpeech) {
                    if (preRoll.size == 50) preRoll.removeFirst()
                    preRoll.addLast(frame)
                    consecutiveSpeechMs = if (loud) consecutiveSpeechMs + frameMs else 0
                    if (consecutiveSpeechMs >= 160) {
                        heardSpeech = true
                        for (buffered in preRoll) sendFrame(buffered)
                        preRoll.clear()
                    }
                } else {
                    sendFrame(frame)
                    silenceMs = if (loud) 0 else silenceMs + frameMs
                    if (!earlyFinishSent && silenceMs >= 2_500) {
                        earlyFinishSent = observer.finishLiveCaptureEarly()
                    }
                }
                if (!earlyFinishSent && finishQuestion.isCompleted) {
                    earlyFinishSent = observer.finishLiveCaptureEarly()
                }
            }
            recording.await()
        }
        if (!heardSpeech && finishQuestion.isCompleted) {
            for (buffered in preRoll) sendFrame(buffered)
            preRoll.clear()
        }
        if (sentBytes == 0 || firstSendAt == 0L) {
            if (!earlyFinishSent && receivedPcmBytes < 850_000) {
                Log.i("W610Ble", "BLE turn ended early by button (pcmBytes=$receivedPcmBytes)")
                return@coroutineScope TurnOutcome.END_BY_BUTTON
            }
            Log.i("W610Ble", "BLE turn ended with no speech")
            return@coroutineScope TurnOutcome.END_SILENT
        }
        check(socket.send("""{"realtimeInput":{"activityEnd":{}}}""")) { "BLE 발화 종료를 보내지 못했습니다" }
        val endSentAt = SystemClock.elapsedRealtime()
        Log.i(
            "W610Ble",
            "BLE session input sent: bytes=$sentBytes sampleRate=${input.sampleRate} " +
                "earlyStop=$earlyFinishSent silenceMs=$silenceMs",
        )
        onStatus("답변 기다리는 중...")
        val reply = streamLiveReply(
            messages = messages,
            device = outputDevice,
            socket = socket,
            onPartialTranscript = onPartialTranscript,
        ) { route ->
            val playbackAt = SystemClock.elapsedRealtime()
            Log.i(
                "W610Ble",
                "BLE session timings: activityEndToPlaybackMs=${playbackAt - endSentAt} " +
                    "firstPcmToPlaybackMs=${playbackAt - firstPcmAt}",
            )
            onStatus("답변 재생 중...")
            onRoute("BLE 입력 · ${formatAudioDevice(route)} · 첫소리 ${playbackAt - endSentAt}ms")
        }
        val hasMeaningfulReply = isMeaningfulTranscript(reply.assistantText)
        if (reply.userText.isNotBlank() || hasMeaningfulReply) {
            val transcript = formatTurnEntry(reply.userText, reply.assistantText)
            if (transcript.isNotEmpty()) onTranscript(transcript)
            withContext(NonCancellable) {
                onTurnRecorded(reply.userText, reply.assistantText)
            }
        }
        if (reply.userText.isBlank() && !hasMeaningfulReply && !earlyFinishSent && receivedPcmBytes < 850_000) {
            Log.i("W610Ble", "BLE turn ended early by button with no speech (pcmBytes=$receivedPcmBytes)")
            return@coroutineScope TurnOutcome.END_BY_BUTTON
        }
        if (reply.endRequested || isExitUtterance(reply.userText)) {
            Log.i("W610Ble", "BLE session ended by voice (tool=${reply.endRequested} audio=${reply.playedAudio})")
            if (reply.playedAudio) TurnOutcome.END_BY_VOICE else TurnOutcome.END_BY_VOICE_SILENT
        } else {
            TurnOutcome.CONTINUE
        }
    }

    override fun stopCapture() {
        if (stoppedForExit) return
        stoppedForExit = true
        activeObserver?.stopMicrophoneStream()
    }

    override fun release() {
        if (ownsObserver) activeObserver?.release()
        activeObserver = null
        ownsObserver = false
    }
}
