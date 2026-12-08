package com.example.smartglassescompanion

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class VoiceSessionUiState(
    val active: Boolean = false,
    val status: String = "",
    val route: String = "",
    val transcript: String = "",
)

class CompanionVoiceService : Service() {
    companion object {
        const val ACTION_START = "com.example.smartglassescompanion.action.START_VOICE_SERVICE"
        const val ACTION_STOP = "com.example.smartglassescompanion.action.STOP_VOICE_SERVICE"
        private const val CHANNEL_ID = "ssudam_voice"
        private const val NOTIFICATION_ID = 1001

        private val _uiState = MutableStateFlow(VoiceSessionUiState())
        val uiState: StateFlow<VoiceSessionUiState> = _uiState

        @Volatile
        private var currentTurnFinish: CompletableDeferred<Unit>? = null

        fun finishCurrentTurn() {
            currentTurnFinish?.complete(Unit)
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var sessionJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            sessionJob?.cancel()
            stopSelf()
            return START_NOT_STICKY
        }
        if (sessionJob?.isActive == true) return START_NOT_STICKY

        ensureNotificationChannel()
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val notification = builder
            .setContentTitle("쓰담 말벗")
            .setContentText("안경과 대화를 유지하고 있어요")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        _uiState.value = VoiceSessionUiState(active = true, status = "연속 대화 연결 중...")
        sessionJob = serviceScope.launch {
            try {
                val result = runVoiceSession(
                    onTurnReady = { currentTurnFinish = it },
                    onStatus = { status -> _uiState.update { it.copy(status = status) } },
                    onRoute = { route -> _uiState.update { it.copy(route = route) } },
                    onTranscript = { line ->
                        _uiState.update { state ->
                            val next = if (state.transcript.isEmpty()) line else "${state.transcript}\n\n$line"
                            state.copy(transcript = next)
                        }
                    },
                )
                _uiState.update { it.copy(status = result) }
            } catch (e: CancellationException) {
                _uiState.update { it.copy(status = "연속 대화 종료 · 마이크 해제") }
                throw e
            } catch (e: IllegalStateException) {
                _uiState.update { it.copy(status = e.message ?: "연속 대화 실패") }
            } catch (_: Exception) {
                _uiState.update { it.copy(status = "연속 대화 실패") }
            } finally {
                currentTurnFinish = null
                _uiState.update { it.copy(active = false) }
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        sessionJob?.cancel()
        serviceScope.cancel()
        currentTurnFinish = null
        _uiState.update { it.copy(active = false) }
        disableBluetoothMic()
        super.onDestroy()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "쓰담 말벗", NotificationManager.IMPORTANCE_LOW)
        )
    }
}
