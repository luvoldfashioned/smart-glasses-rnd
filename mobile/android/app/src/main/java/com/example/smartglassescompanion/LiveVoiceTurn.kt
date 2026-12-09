package com.example.smartglassescompanion

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Base64
import java.io.ByteArrayOutputStream
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.WebSocket
import org.json.JSONObject

internal fun AudioDeviceInfo?.isW610Audio(): Boolean =
    this != null && productName.toString().contains("W610", ignoreCase = true) &&
        (type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || type == AudioDeviceInfo.TYPE_BLE_HEADSET)

internal fun WebSocket.sendQuestionAudio(buffer: ByteArray, size: Int): Boolean {
    val audio = JSONObject()
        .put("mimeType", "audio/pcm;rate=16000")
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
    onPlaybackStart: (AudioDeviceInfo) -> Unit = {},
): LiveTranscript = withContext(Dispatchers.IO) {
    val sampleRate = 24_000
    val bytesPerSecond = sampleRate * 2
    // 재생 경로를 확인하는 동안 답변의 첫 음절이 지나가지 않도록 앞뒤에 무음을 둔다.
    val leadingSilence = ByteArray(bytesPerSecond / 4)
    val trailingSilence = ByteArray(bytesPerSecond / 4)
    val prebufferBytes = bytesPerSecond * 35 / 100
    val minBuffer = AudioTrack.getMinBufferSize(
        sampleRate,
        AudioFormat.CHANNEL_OUT_MONO,
        AudioFormat.ENCODING_PCM_16BIT,
    )
    val track = AudioTrack.Builder()
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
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

    suspend fun startTrackPlayback(initialPcm: ByteArray) {
        track.setVolume(0f)
        track.play()
        totalWrittenBytes += writePcm(track, leadingSilence)
        val route = withTimeoutOrNull(250) {
            var actual = track.routedDevice
            while (!actual.isW610Audio()) {
                delay(10)
                actual = track.routedDevice
            }
            actual
        } ?: error("재생 장치가 W610으로 확인되지 않았습니다")
        onPlaybackStart(route)
        track.setVolume(1f)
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
            val content = message.optJSONObject("serverContent") ?: continue

            content.optJSONObject("inputTranscription")?.optString("text")?.let {
                if (it.isNotEmpty()) userTranscript.append(it)
            }
            content.optJSONObject("outputTranscription")?.optString("text")?.let {
                if (it.isNotEmpty()) assistantTranscript.append(it)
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
                        check(track.routedDevice.isW610Audio()) { "W610 재생 연결이 끊겼습니다" }
                        totalWrittenBytes += writePcm(track, chunk)
                    }
                }
            }

            if (content.optBoolean("turnComplete")) {
                check(totalAudioBytes > 0) { "Gemini가 대화를 끝냈지만 음성 답변이 없습니다" }
                if (!started) {
                    startTrackPlayback(pendingAudio.toByteArray())
                    pendingAudio.reset()
                }
                totalWrittenBytes += writePcm(track, trailingSilence)
                val totalFrames = totalWrittenBytes / 2
                check(withTimeoutOrNull(15_000) {
                    while (track.playbackHeadPosition < totalFrames) {
                        check(track.routedDevice.isW610Audio()) { "W610 재생 연결이 끊겼습니다" }
                        delay(20)
                    }
                    true
                } == true) { "답변 재생 시간이 초과됐습니다" }
                return@withContext LiveTranscript(
                    userText = userTranscript.toString().trim(),
                    assistantText = assistantTranscript.toString().trim(),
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

internal suspend fun playLiveReply(reply: ByteArray, device: AudioDeviceInfo, onRoute: (AudioDeviceInfo) -> Unit) {
    // 재생 경로를 확인하는 동안 답변의 첫 음절이 지나가지 않도록 앞에 무음을 둔다.
    val silence = ByteArray(24_000 * 2 / 4)
    val track = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(24_000).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
        .setBufferSizeInBytes(silence.size + reply.size)
        .setTransferMode(AudioTrack.MODE_STATIC)
        .build()
    try {
        check(track.state == AudioTrack.STATE_NO_STATIC_DATA) { "음성 재생 장치를 초기화하지 못했습니다" }
        check(track.setPreferredDevice(device)) { "W610 재생 장치를 지정하지 못했습니다" }
        val audio = silence + reply
        check(track.write(audio, 0, audio.size) == audio.size) { "답변 음성을 준비하지 못했습니다" }
        track.setVolume(0f)
        track.play()
        val route = withTimeoutOrNull(250) {
            var actual = track.routedDevice
            while (!actual.isW610Audio()) {
                delay(10)
                actual = track.routedDevice
            }
            actual
        } ?: error("재생 장치가 W610으로 확인되지 않았습니다")
        onRoute(route)
        track.setVolume(1f)
        check(withTimeoutOrNull(22_000) {
            while (track.playbackHeadPosition < audio.size / 2) {
                check(track.routedDevice.isW610Audio()) { "W610 재생 연결이 끊겼습니다" }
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

internal suspend fun playEndChime(device: AudioDeviceInfo) {
    val notes = listOf(783.99 to 0, 659.25 to 90, 523.25 to 180)
    playLiveReply(buildChimePcm(notes, totalMs = 520), device) {}
}
