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
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.Text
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private var recorder: MediaRecorder? = null
    private var player: MediaPlayer? = null
    private var streamJob: Job? = null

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
        streamJob?.cancel()
        streamJob = null
        player?.release()
        player = null
        disableBluetoothMic()
    }

    private suspend fun enableBluetoothMic(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        val audioManager = getSystemService(AudioManager::class.java)
        val btMic = audioManager.availableCommunicationDevices.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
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
        onProgress: (Long) -> Unit
    ) = withContext(Dispatchers.IO) {
        enableBluetoothMic()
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
        check(audioRecord.state == AudioRecord.STATE_INITIALIZED) { "AudioRecord 초기화 실패" }
        val buffer = ByteArray(chunkBytes)
        var totalBytes = 0L
        try {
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
                if (readCount > 0) {
                    totalBytes += readCount
                    runOnUiThread { onProgress(totalBytes) }
                }
            }
        } finally {
            runCatching { audioRecord.stop() }
            audioRecord.release()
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
        setContent {
            val microphone = Manifest.permission.RECORD_AUDIO
            var status by rememberSaveable { mutableStateOf("말벗 대기 중") }
            var routeInfo by rememberSaveable { mutableStateOf("장치 정보 없음") }
            var isRecording by rememberSaveable { mutableStateOf(false) }
            var isPlaying by rememberSaveable { mutableStateOf(false) }
            var isStreaming by rememberSaveable { mutableStateOf(false) }
            var isCheckingLive by remember { mutableStateOf(false) }
            var liveStatus by remember { mutableStateOf("") }
            val scope = rememberCoroutineScope()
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
                    enabled = !isRecording && !isPlaying && !isStreaming,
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
                    enabled = !isRecording && !isPlaying && !isStreaming,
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
                    enabled = !isRecording && !isPlaying,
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
                    Button(enabled = !isCheckingLive, onClick = {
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
                    if (liveStatus.isNotEmpty()) Text(liveStatus)
                }
            }
        }
    }
}
