package com.example.smartglassescompanion

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.SystemClock
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.WebSocket
import org.json.JSONArray
import org.json.JSONObject

internal fun AudioDeviceInfo?.isW610Audio(): Boolean =
    this != null && productName.toString().contains("W610", ignoreCase = true) &&
        (type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || type == AudioDeviceInfo.TYPE_BLE_HEADSET)

internal fun WebSocket.sendQuestionAudio(buffer: ByteArray, size: Int, sampleRate: Int = 16_000): Boolean {
    val audio = JSONObject()
        .put("mimeType", "audio/pcm;rate=$sampleRate")
        .put("data", Base64.encodeToString(buffer, 0, size, Base64.NO_WRAP))
    return send(JSONObject().put("realtimeInput", JSONObject().put("audio", audio)).toString())
}

internal fun WebSocket.sendPromptText(text: String): Boolean =
    send(JSONObject().put("realtimeInput", JSONObject().put("text", text)).toString())

internal fun pcmPeak(buffer: ByteArray, size: Int): Int {
    var peak = 0
    for (index in 0 until size - 1 step 2) {
        val sample = (buffer[index + 1].toInt() shl 8) or (buffer[index].toInt() and 0xff)
        peak = maxOf(peak, kotlin.math.abs(sample))
    }
    return peak
}

internal fun pcmHasSustainedLevel(buffer: ByteArray, size: Int): Boolean {
    var energy = 0L
    val sampleCount = size / 2
    for (index in 0 until sampleCount * 2 step 2) {
        val sample = (buffer[index + 1].toInt() shl 8) or (buffer[index].toInt() and 0xff)
        energy += sample * sample
    }
    // 프레임마다 제곱근을 구하지 않고 평균 제곱값으로 최소 음량 기준을 비교한다.
    return sampleCount > 0 && energy >= 70L * 70 * sampleCount
}

internal suspend fun WebSocket.finishQuestionAudio(addTrailingSilence: Boolean) {
    // 마이크를 닫은 뒤 합성 무음으로 발화 감지가 문장 끝을 처리할 시간을 준다.
    if (addTrailingSilence) {
        val silence = ByteArray(6_400)
        repeat(5) {
            check(sendQuestionAudio(silence, silence.size)) { "질문 끝의 무음을 보내지 못했습니다" }
            delay(200)
        }
    }
    check(send("""{"realtimeInput":{"audioStreamEnd":true}}""")) { "질문 끝을 보내지 못했습니다" }
}

internal data class LiveTranscript(
    val userText: String,
    val assistantText: String,
    val endRequested: Boolean = false,
    val playedAudio: Boolean = false,
)

private suspend fun writePcm(track: AudioTrack, data: ByteArray): Int {
    var offset = 0
    while (offset < data.size) {
        currentCoroutineContext().ensureActive()
        val chunkSize = minOf(4_800, data.size - offset)
        val written = track.write(data, offset, chunkSize)
        check(written >= 0) { "음성 데이터를 재생 장치에 쓰지 못했습니다 ($written)" }
        offset += written
    }
    return data.size
}

internal suspend fun streamLiveReply(
    messages: ReceiveChannel<JSONObject>,
    device: AudioDeviceInfo,
    socket: WebSocket? = null,
    onPartialTranscript: (userText: String, assistantText: String) -> Unit = { _, _ -> },
    onPlaybackStart: (AudioDeviceInfo) -> Unit = {},
): LiveTranscript = withContext(Dispatchers.IO) {
    val sampleRate = 24_000
    val bytesPerSecond = sampleRate * 2
    val mediaPlayback = device.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
    val usage = if (mediaPlayback) AudioAttributes.USAGE_MEDIA else AudioAttributes.USAGE_VOICE_COMMUNICATION
    val isExpectedRoute: (AudioDeviceInfo?) -> Boolean = { actual ->
        if (mediaPlayback) actual?.id == device.id else actual.isW610Audio()
    }
    // 재생 경로를 확인하는 동안 답변의 첫 음절이 지나가지 않도록 앞뒤에 무음을 둔다.
    val leadingSilence = ByteArray(bytesPerSecond * (if (mediaPlayback) 3 else 1) / 4)
    val trailingSilence = ByteArray(bytesPerSecond / 4)
    val prebufferBytes = bytesPerSecond * (if (mediaPlayback) 50 else 35) / 100
    val minBuffer = AudioTrack.getMinBufferSize(
        sampleRate,
        AudioFormat.CHANNEL_OUT_MONO,
        AudioFormat.ENCODING_PCM_16BIT,
    )
    val track = AudioTrack.Builder()
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(usage)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        .setAudioFormat(
            AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()
        )
        .setBufferSizeInBytes(maxOf(minBuffer, bytesPerSecond))
        .setTransferMode(AudioTrack.MODE_STREAM)
        .build()

    val userTranscript = StringBuilder()
    val assistantTranscript = StringBuilder()
    val pendingAudio = ByteArrayOutputStream()
    var totalAudioBytes = 0
    var totalWrittenBytes = 0
    var started = false
    var endRequested = false

    suspend fun startTrackPlayback(initialPcm: ByteArray) {
        track.setVolume(0f)
        track.play()
        totalWrittenBytes += writePcm(track, leadingSilence)
        val route = withTimeoutOrNull(if (mediaPlayback) 500 else 250) {
            var actual = track.routedDevice
            while (!isExpectedRoute(actual)) {
                delay(10)
                actual = track.routedDevice
            }
            actual
        } ?: error("재생 장치가 W610으로 확인되지 않았습니다")
        onPlaybackStart(route)
        track.setVolume(0.6f)
        totalWrittenBytes += writePcm(track, initialPcm)
        started = true
    }

    try {
        check(track.state == AudioTrack.STATE_INITIALIZED) { "음성 재생 장치를 초기화하지 못했습니다" }
        check(track.setPreferredDevice(device)) { "W610 재생 장치를 지정하지 못했습니다" }

        while (true) {
            val received = withTimeoutOrNull(15_000) { messages.receiveCatching() }
                ?: error("Gemini 음성 답변 대기 시간이 초과됐습니다")
            val message = received.getOrNull()
                ?: error("음성 답변이 오기 전에 Gemini 연결이 닫혔습니다")
            check(!message.has("error")) { "Gemini가 음성 요청을 처리하지 못했습니다" }
            message.optJSONObject("toolCall")?.optJSONArray("functionCalls")?.let { calls ->
                val responses = JSONArray()
                for (i in 0 until calls.length()) {
                    val call = calls.optJSONObject(i) ?: continue
                    val name = call.optString("name")
                    val id = call.optString("id")
                    if (name == "end_conversation") {
                        endRequested = true
                        android.util.Log.i("SsudamLive", "Gemini requested end_conversation tool")
                    }
                    responses.put(
                        JSONObject()
                            .put("id", id)
                            .put("name", name)
                            .put("response", JSONObject().put("ok", true))
                            .put("scheduling", "SILENT"),
                    )
                }
                if (responses.length() > 0) {
                    socket?.send(
                        JSONObject()
                            .put("toolResponse", JSONObject().put("functionResponses", responses))
                            .toString(),
                    )
                }
            }
            val content = message.optJSONObject("serverContent") ?: continue
            if (content.optBoolean("interrupted")) {
                android.util.Log.i("SsudamLive", "Gemini reported reply interruption")
            }

            var transcriptUpdated = false
            content.optJSONObject("inputTranscription")?.optString("text")?.let {
                if (it.isNotEmpty()) {
                    userTranscript.append(it)
                    transcriptUpdated = true
                }
            }
            content.optJSONObject("outputTranscription")?.optString("text")?.let {
                if (it.isNotEmpty()) {
                    assistantTranscript.append(it)
                    transcriptUpdated = true
                }
            }
            if (transcriptUpdated) {
                onPartialTranscript(
                    userTranscript.toString().trim(),
                    assistantTranscript.toString().trim(),
                )
            }

            val parts = content.optJSONObject("modelTurn")?.optJSONArray("parts")
            if (parts != null) {
                for (index in 0 until parts.length()) {
                    val audio = parts.optJSONObject(index)?.optJSONObject("inlineData") ?: continue
                    if (!audio.optString("mimeType").startsWith("audio/pcm")) continue
                    val chunk = Base64.decode(audio.getString("data"), Base64.DEFAULT)
                    if (chunk.isEmpty()) continue
                    totalAudioBytes += chunk.size
                    check(totalAudioBytes <= bytesPerSecond * 25) { "답변 오디오가 너무 깁니다" }
                    if (!started) {
                        pendingAudio.write(chunk)
                        if (pendingAudio.size() >= prebufferBytes) {
                            startTrackPlayback(pendingAudio.toByteArray())
                            pendingAudio.reset()
                        }
                    } else {
                        check(isExpectedRoute(track.routedDevice)) { "W610 재생 연결이 끊겼습니다" }
                        totalWrittenBytes += writePcm(track, chunk)
                    }
                }
            }

            if (content.optBoolean("turnComplete")) {
                check(totalAudioBytes > 0 || endRequested) { "Gemini가 대화를 끝냈지만 음성 답변이 없습니다" }
                if (totalAudioBytes > 0) {
                    if (!started) {
                        startTrackPlayback(pendingAudio.toByteArray())
                        pendingAudio.reset()
                    }
                    totalWrittenBytes += writePcm(track, trailingSilence)
                    val totalFrames = totalWrittenBytes / 2
                    check(withTimeoutOrNull(15_000) {
                        while (track.playbackHeadPosition < totalFrames) {
                            check(isExpectedRoute(track.routedDevice)) { "W610 재생 연결이 끊겼습니다" }
                            delay(20)
                        }
                        true
                    } == true) { "답변 재생 시간이 초과됐습니다" }
                }
                return@withContext LiveTranscript(
                    userText = userTranscript.toString().trim(),
                    assistantText = assistantTranscript.toString().trim(),
                    endRequested = endRequested,
                    playedAudio = totalAudioBytes > 0,
                )
            }
        }
        @Suppress("UNREACHABLE_CODE")
        error("음성 답변이 오기 전에 Gemini 연결이 닫혔습니다")
    } finally {
        runCatching { track.stop() }
        track.release()
    }
}

internal suspend fun playLiveReply(
    reply: ByteArray,
    device: AudioDeviceInfo,
    volume: Float = 1f,
    onRoute: (AudioDeviceInfo) -> Unit = {},
) {
    val mediaPlayback = device.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
    val usage = if (mediaPlayback) AudioAttributes.USAGE_MEDIA else AudioAttributes.USAGE_VOICE_COMMUNICATION
    // 재생 경로를 확인하는 동안 답변의 첫 음절이 지나가지 않도록 앞에 무음을 둔다.
    val leadingSilenceMs = if (mediaPlayback) 750 else 250
    val silence = ByteArray(24_000 * 2 * leadingSilenceMs / 1_000)
    val tail = if (mediaPlayback) ByteArray(24_000 * 2 / 4) else ByteArray(0)
    val audio = silence + reply + tail
    val isExpectedRoute: (AudioDeviceInfo?) -> Boolean = { actual ->
        if (mediaPlayback) actual?.id == device.id else actual.isW610Audio()
    }
    val track = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(usage)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(24_000).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
        .setBufferSizeInBytes(audio.size)
        .setTransferMode(AudioTrack.MODE_STATIC)
        .build()
    try {
        check(track.state == AudioTrack.STATE_NO_STATIC_DATA) { "음성 재생 장치를 초기화하지 못했습니다" }
        check(track.setPreferredDevice(device)) { "W610 재생 장치를 지정하지 못했습니다" }
        check(track.write(audio, 0, audio.size) == audio.size) { "답변 음성을 준비하지 못했습니다" }
        track.setVolume(0f)
        track.play()
        val route = withTimeoutOrNull(if (mediaPlayback) 500 else 250) {
            var actual = track.routedDevice
            while (!isExpectedRoute(actual)) {
                delay(10)
                actual = track.routedDevice
            }
            actual
        } ?: error("재생 장치가 W610으로 확인되지 않았습니다")
        onRoute(route)
        track.setVolume(volume)
        check(withTimeoutOrNull(22_000) {
            while (track.playbackHeadPosition < audio.size / 2) {
                check(isExpectedRoute(track.routedDevice)) { "W610 재생 연결이 끊겼습니다" }
                delay(20)
            }
            true
        } == true) { "답변 재생 시간이 초과됐습니다" }
    } finally {
        track.release()
    }
}

private fun buildChimePcm(notes: List<Pair<Double, Int>>, totalMs: Int): ByteArray {
    val sampleRate = 24_000
    val totalSamples = sampleRate * totalMs / 1_000
    val out = ByteArrayOutputStream(totalSamples * 2)
    for (i in 0 until totalSamples) {
        var mixed = 0.0
        for ((freq, startMs) in notes) {
            val local = i - sampleRate * startMs / 1_000
            if (local < 0) continue
            val t = local.toDouble() / sampleRate
            val attack = (t / 0.008).coerceAtMost(1.0)
            val decay = exp(-t * 9.0)
            val wave = sin(2.0 * PI * freq * t) + 0.22 * sin(4.0 * PI * freq * t)
            mixed += wave * attack * decay
        }
        val sample = (mixed * 3_200.0).toInt().coerceIn(-32_767, 32_767)
        out.write(sample and 0xff)
        out.write((sample shr 8) and 0xff)
    }
    return out.toByteArray()
}

internal suspend fun playReadyChime(device: AudioDeviceInfo) {
    val notes = listOf(523.25 to 0, 659.25 to 75, 783.99 to 150)
    playLiveReply(buildChimePcm(notes, totalMs = 420), device) {}
}

internal fun Context.requireW610MediaOutput(): AudioDeviceInfo {
    val audioManager = getSystemService(AudioManager::class.java)
    return audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull {
        it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP &&
            it.productName.toString().contains("W610", ignoreCase = true)
    } ?: error("W610의 블루투스 미디어 오디오를 연결해 주세요")
}

internal suspend fun Context.playW610MediaTest(onRoute: (AudioDeviceInfo) -> Unit) {
    val notes = listOf(523.25 to 0, 659.25 to 180, 783.99 to 360)
    playLiveReply(buildChimePcm(notes, totalMs = 700), requireW610MediaOutput(), onRoute = onRoute)
}

internal suspend fun Context.runBleLiveTest(
    observer: W610BleObserver,
    turnCount: Int,
    saveInput: Boolean,
    streamInput: Boolean,
    onStatus: (String) -> Unit,
    onTranscript: (Int, LiveTranscript) -> Unit,
): String = withLiveConnection(manualActivity = true) { socket, messages ->
    val device = requireW610MediaOutput()
    val inputMode = if (streamInput) "stream" else "buffered"
    for (turn in 1..turnCount) {
        onStatus("${turn}턴 · BLE 수음 시작음을 들은 뒤 말씀하세요")
        android.util.Log.i("W610Ble", "BLE Live turn listening: turn=$turn")
        var firstPcmAt = 0L
        var firstSendAt = 0L
        var sentBytes = 0
        var heardSpeech = false
        var consecutiveSpeechMs = 0
        var silenceMs = 0
        var earlyFinishSent = false
        fun sendPcm(pcm: BlePcm) {
            if (firstSendAt == 0L) {
                check(socket.send("""{"realtimeInput":{"activityStart":{}}}""")) { "BLE 발화 시작을 보내지 못했습니다" }
                firstSendAt = SystemClock.elapsedRealtime()
            }
            check(socket.sendQuestionAudio(pcm.bytes, pcm.bytes.size, pcm.sampleRate)) { "BLE 음성을 Gemini에 보내지 못했습니다" }
            sentBytes += pcm.bytes.size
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
                if (streamInput) {
                    sendPcm(frame)
                    val frameMs = (frame.bytes.size * 1_000) / (frame.sampleRate * 2)
                    val loud = pcmHasSustainedLevel(frame.bytes, frame.bytes.size)
                    if (!heardSpeech) {
                        consecutiveSpeechMs = if (loud) consecutiveSpeechMs + frameMs else 0
                        if (consecutiveSpeechMs >= 80) heardSpeech = true
                    } else {
                        silenceMs = if (loud) 0 else silenceMs + frameMs
                        if (!earlyFinishSent && silenceMs >= 2_500) {
                            earlyFinishSent = observer.finishLiveCaptureEarly()
                        }
                    }
                }
            }
            recording.await()
        }
        val captureEndedAt = SystemClock.elapsedRealtime()
        if (!streamInput) {
            val chunkBytes = input.sampleRate * 2 / 10
            for (offset in input.bytes.indices step chunkBytes) {
                val chunk = input.bytes.copyOfRange(offset, minOf(offset + chunkBytes, input.bytes.size))
                sendPcm(BlePcm(chunk, input.sampleRate))
            }
        }
        check(sentBytes == input.bytes.size && firstSendAt > 0) { "BLE 음성 전송 길이가 입력과 다릅니다" }
        check(socket.send("""{"realtimeInput":{"activityEnd":{}}}""")) { "BLE 발화 종료를 보내지 못했습니다" }
        val endSentAt = SystemClock.elapsedRealtime()
        android.util.Log.i(
            "W610Ble", "BLE Live input sent: turn=$turn mode=$inputMode bytes=$sentBytes sampleRate=${input.sampleRate} " +
                "pcmToFirstSendMs=${firstSendAt - firstPcmAt} captureEndToActivityEndMs=${endSentAt - captureEndedAt} " +
                "earlyStop=$earlyFinishSent silenceMs=$silenceMs",
        )
        if (saveInput && turn == 1) {
            try {
                saveBleLiveInput(input)
                android.util.Log.i("W610Ble", "BLE Live input WAV ready")
            } catch (error: IOException) {
                android.util.Log.w("W610Ble", "BLE Live input WAV could not be saved", error)
            }
        }
        onStatus("${turn}턴 · Gemini 답변을 기다리는 중")
        val reply = streamLiveReply(messages, device) {
            val playbackAt = SystemClock.elapsedRealtime()
            android.util.Log.i("W610Ble", "BLE Live answer playback: A2DP turn=$turn")
            android.util.Log.i(
                "W610Ble", "BLE Live timings: turn=$turn mode=$inputMode activityEndToPlaybackMs=${playbackAt - endSentAt} " +
                    "firstPcmToPlaybackMs=${playbackAt - firstPcmAt}",
            )
            onStatus("${turn}턴 · W610에서 답변 재생 중")
        }
        onTranscript(turn, reply)
        android.util.Log.i("W610Ble", "BLE Live turn completed: turn=$turn")
    }
    if (turnCount == 1) "BLE 말벗 한 턴 완료" else "BLE 말벗 두 턴 완료"
}

private fun Context.saveBleLiveInput(input: BlePcm) {
    val size = input.bytes.size
    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
    header.put("RIFF".toByteArray()).putInt(size + 36)
    header.put("WAVEfmt ".toByteArray()).putInt(16)
    header.putShort(1).putShort(1).putInt(input.sampleRate)
    header.putInt(input.sampleRate * 2).putShort(2).putShort(16)
    header.put("data".toByteArray()).putInt(size)
    File(cacheDir, "w610-ble-live-input.wav").outputStream().use { file ->
        file.write(header.array())
        file.write(input.bytes)
    }
}

internal suspend fun playEndChime(device: AudioDeviceInfo) {
    val notes = listOf(783.99 to 0, 659.25 to 90, 523.25 to 180)
    playLiveReply(buildChimePcm(notes, totalMs = 520), device) {}
}

private val END_VOICE_CUES = listOf(
    R.raw.end_cue_next_time,
    R.raw.end_cue_call_again,
    R.raw.end_cue_tell_me,
)
private var lastEndCueIndex = -1

internal suspend fun Context.playEndVoiceCue(device: AudioDeviceInfo, noSpeech: Boolean = false) {
    // 뒤 버튼 종료 시 안경 자체 시작·중지 효과음이 끝난 뒤 첫 음절이 나오도록 앞 무음을 보탠다.
    val pad = if (noSpeech) ByteArray(0) else ByteArray(24_000 * 2 * 650 / 1_000)
    val resId = if (noSpeech) {
        R.raw.end_cue_no_speech
    } else {
        val nextIndex = END_VOICE_CUES.indices.filter { it != lastEndCueIndex }.random()
        lastEndCueIndex = nextIndex
        END_VOICE_CUES[nextIndex]
    }
    val pcm = resources.openRawResource(resId).use { it.readBytes() }
    playLiveReply(pad + pcm, device, onRoute = {}, volume = 0.7f)
}
