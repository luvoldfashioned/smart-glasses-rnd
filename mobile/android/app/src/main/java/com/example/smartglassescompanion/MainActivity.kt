package com.example.smartglassescompanion

import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var recorder: MediaRecorder? = null
    private var player: MediaPlayer? = null

    private fun playRecording(outputFile: File, onDone: (String) -> Unit) {
        if (!outputFile.exists() || outputFile.length() == 0L) {
            onDone("재생할 녹음 파일이 없어요")
            return
        }
        player?.release()
        val mediaPlayer = MediaPlayer()
        player = mediaPlayer
        try {
            mediaPlayer.setDataSource(outputFile.absolutePath)
            mediaPlayer.setOnCompletionListener {
                it.release()
                if (player === it) player = null
                onDone("재생 완료")
            }
            mediaPlayer.prepare()
            mediaPlayer.start()
        } catch (e: Exception) {
            mediaPlayer.release()
            if (player === mediaPlayer) player = null
            onDone("재생 실패: ${e.message}")
        }
    }

    override fun onStop() {
        super.onStop()
        player?.release()
        player = null
    }

    private suspend fun recordTenSeconds(outputFile: File): Long {
        val mediaRecorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(this)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
        recorder = mediaRecorder
        return try {
            mediaRecorder.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setOutputFile(outputFile.absolutePath)
                prepare()
                start()
            }
            delay(10_000)
            mediaRecorder.stop()
            outputFile.length()
        } finally {
            mediaRecorder.release()
            if (recorder === mediaRecorder) recorder = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val microphone = Manifest.permission.RECORD_AUDIO
            var status by rememberSaveable { mutableStateOf("말벗 대기 중") }
            var isRecording by rememberSaveable { mutableStateOf(false) }
            var isPlaying by rememberSaveable { mutableStateOf(false) }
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
                Button(
                    enabled = !isRecording && !isPlaying,
                    onClick = {
                        if (checkSelfPermission(microphone) == PackageManager.PERMISSION_GRANTED) {
                            scope.launch {
                                isRecording = true
                                status = "10초 녹음 중..."
                                status = try {
                                    val sizeBytes = recordTenSeconds(outputFile)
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
                    enabled = !isRecording && !isPlaying,
                    onClick = {
                        isPlaying = true
                        status = "재생 중..."
                        playRecording(outputFile) { result ->
                            isPlaying = false
                            status = result
                        }
                    }
                ) {
                    Text(if (isPlaying) "재생 중..." else "녹음 재생")
                }
            }
        }
    }
}
