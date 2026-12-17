package com.example.smartglassescompanion

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class VoiceSessionUiState(
    val active: Boolean = false,
    val starting: Boolean = false,
    val stopping: Boolean = false,
    val status: String = "",
    val route: String = "",
    val transcript: String = "",
    val liveTranscript: String = "",
    val liveAssistantSpeech: String = "",
)

data class BleStandbyUiState(
    val standbyActive: Boolean = false,
    val ready: Boolean = false,
    val status: String = "",
    val observerAvailable: Boolean = false,
)

class CompanionVoiceService : Service() {
    companion object {
        const val ACTION_START = "com.example.smartglassescompanion.action.START_VOICE_SERVICE"
        const val ACTION_STOP = "com.example.smartglassescompanion.action.STOP_VOICE_SERVICE"
        const val ACTION_START_STANDBY = "com.example.smartglassescompanion.action.START_BLE_STANDBY"
        const val ACTION_STOP_STANDBY = "com.example.smartglassescompanion.action.STOP_BLE_STANDBY"
        const val EXTRA_PLAY_START_CHIME = "play_start_chime"
        const val EXTRA_TRANSPORT_MODE = "transport_mode"
        private const val CHANNEL_ID = "ssudam_voice"
        private const val NOTIFICATION_ID = 1001
        private const val WAKE_LOCK_TIMEOUT_MS = 15 * 60 * 1000L

        @Volatile
        internal var sharedBleObserver: W610BleObserver? = null

        internal val captureNextBleSample = AtomicBoolean(false)

        @Volatile
        internal var suppressAutoStart: Boolean = false

        @Volatile
        internal var onDevRearButtonPress: (() -> Boolean)? = null

        private val _uiState = MutableStateFlow(VoiceSessionUiState())
        val uiState: StateFlow<VoiceSessionUiState> = _uiState

        private val _bleState = MutableStateFlow(BleStandbyUiState())
        val bleState: StateFlow<BleStandbyUiState> = _bleState

        @Volatile
        private var currentTurnFinish: CompletableDeferred<Unit>? = null

        fun finishCurrentTurn() {
            currentTurnFinish?.complete(Unit)
        }

        fun reconnectBle() {
            sharedBleObserver?.reconnectNow()
        }

        fun markStarting() {
            _uiState.update {
                if (it.active || it.starting || it.stopping) it
                else VoiceSessionUiState(active = true, starting = true, status = "연속 대화 연결 중...")
            }
        }
    }

    // 시작·종료 요청과 세션 정리가 겹치지 않도록 서비스 콜백과 같은 스레드를 사용한다.
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var sessionJob: Job? = null
    private var latestStartId = 0
    private var disconnectedByBluetooth = false
    private var audioCallbackRegistered = false
    private var activeTransportMode = VoiceTransportMode.SCO
    private var activeTransport: VoiceAudioTransport? = null
    private var bleObserver: W610BleObserver? = null
    private var standbyActive = false
    private var voiceWakeLock: PowerManager.WakeLock? = null
    private var standbyAudioCallbackRegistered = false
    private var standbyReconnectJob: Job? = null

    private fun AudioDeviceInfo.isW610MediaOutput(): Boolean =
        type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP &&
            productName.toString().contains("W610", ignoreCase = true)

    private fun hasBluetoothPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun standbyNotificationText(): String =
        if (bleObserver?.isReady() == true) {
            "안경 연결됨 · 뒤 버튼으로 바로 대화"
        } else {
            "안경 연결을 기다리고 있어요"
        }

    private fun ensureBleObserverStarted() {
        if (bleObserver != null || !hasBluetoothPermission()) return
        val observer = W610BleObserver(
            context = applicationContext,
            onEvent = { message ->
                serviceScope.launch {
                    val current = bleObserver ?: return@launch
                    val ready = current.isReady()
                    _bleState.value = BleStandbyUiState(
                        standbyActive = standbyActive,
                        ready = ready,
                        status = message,
                        observerAvailable = true,
                    )
                    if (standbyActive && sessionJob == null) {
                        updateNotification(standbyNotificationText())
                    }
                }
            },
            captureNextSample = captureNextBleSample,
            onRearButtonPress = { handleRearButtonPress() },
        )
        bleObserver = observer
        sharedBleObserver = observer
        _bleState.value = BleStandbyUiState(
            standbyActive = standbyActive,
            ready = observer.isReady(),
            status = "W610 BLE 연결 준비 중...",
            observerAvailable = true,
        )
        observer.start()
        registerStandbyAudioWatch()
    }

    private fun releaseBleObserver() {
        standbyReconnectJob?.cancel()
        standbyReconnectJob = null
        unregisterStandbyAudioWatch()
        val existing = bleObserver ?: run {
            _bleState.value = BleStandbyUiState(standbyActive = standbyActive)
            return
        }
        if (sharedBleObserver === existing) {
            sharedBleObserver = null
        }
        bleObserver = null
        captureNextBleSample.set(false)
        existing.release()
        _bleState.value = BleStandbyUiState(standbyActive = standbyActive)
    }

    private fun handleRearButtonPress() {
        serviceScope.launch {
            if (onDevRearButtonPress?.invoke() == true) return@launch
            if (suppressAutoStart) return@launch
            val state = _uiState.value
            Log.i(
                "W610Ble",
                "Service rear button: active=${state.active} starting=${state.starting} stopping=${state.stopping}",
            )
            if (state.starting || state.stopping) return@launch
            if (state.active || sessionJob != null) {
                requestStopFromRearButton()
                return@launch
            }
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                return@launch
            }
            if (!hasBluetoothPermission()) return@launch
            bleObserver?.stopMicrophoneStream()
            activeTransportMode = VoiceTransportMode.BLE
            startForegroundTyped(VoiceTransportMode.BLE, "안경과 대화를 유지하고 있어요")
            startVoiceSessionInternal(mode = VoiceTransportMode.BLE, playStartChime = false)
        }
    }

    private fun requestStopFromRearButton() {
        serviceScope.launch {
            val job = sessionJob ?: return@launch
            if (!_uiState.value.stopping) {
                Log.i("W610Ble", "BLE service stopped by rear button")
                _uiState.update { it.copy(stopping = true, status = "대화 종료 중…") }
                activeTransport?.stopCapture()
                job.cancel()
            }
        }
    }

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesRemoved(removedDevices: Array<AudioDeviceInfo>) {
            if (disconnectedByBluetooth || sessionJob?.isActive != true) return
            val audioManager = getSystemService(AudioManager::class.java)
            if (activeTransportMode == VoiceTransportMode.BLE) {
                if (removedDevices.none { it.isW610MediaOutput() }) return
                if (audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.isW610MediaOutput() }) return
            } else {
                if (removedDevices.none { it.isW610Audio() }) return
                if (
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    audioManager.availableCommunicationDevices.any { it.isW610Audio() }
                ) {
                    return
                }
            }
            disconnectedByBluetooth = true
            _uiState.update { it.copy(starting = false, stopping = true, status = "안경 연결이 끊겨 대화를 종료했어요") }
            sessionJob?.cancel()
        }
    }

    private val standbyAudioCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<AudioDeviceInfo>) {
            if (!standbyActive || sessionJob?.isActive == true) return
            if (addedDevices.none { it.isW610MediaOutput() || it.isW610Audio() }) return
            serviceScope.launch {
                val observer = bleObserver ?: return@launch
                if (observer.isConnectedOrConnecting()) return@launch
                standbyReconnectJob?.cancel()
                standbyReconnectJob = serviceScope.launch {
                    delay(1_000L)
                    val current = bleObserver ?: return@launch
                    if (!standbyActive || current.isConnectedOrConnecting()) return@launch
                    Log.i("W610Ble", "W610 audio detected; triggering BLE reconnect")
                    current.reconnectNow()
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startStandby(startId: Int, fromSystemRestart: Boolean): Int {
        if (!hasBluetoothPermission()) {
            standbyActive = false
            _bleState.value = BleStandbyUiState()
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        standbyActive = true
        val text = if (sessionJob != null) "안경과 대화 중이에요" else standbyNotificationText()
        val foregroundResult = runCatching {
            startForegroundTyped(
                mode = if (sessionJob != null) activeTransportMode else VoiceTransportMode.BLE,
                contentText = text,
            )
        }
        if (foregroundResult.isFailure) {
            Log.w(
                "W610Ble",
                "Failed to restore BLE standby foreground (${foregroundResult.exceptionOrNull()?.javaClass?.simpleName})",
            )
            standbyActive = false
            _bleState.value = BleStandbyUiState()
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        ensureBleObserverStarted()
        _bleState.update { it.copy(standbyActive = true) }
        if (fromSystemRestart) {
            Log.i("W610Ble", "Restored BLE standby after system restart")
        }
        return START_STICKY
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        if (intent == null) {
            return startStandby(startId = startId, fromSystemRestart = true)
        }
        when (intent.action) {
            ACTION_START_STANDBY -> {
                return startStandby(startId = startId, fromSystemRestart = false)
            }
            ACTION_STOP_STANDBY -> {
                standbyActive = false
                releaseBleObserver()
                val job = sessionJob
                if (job != null) {
                    if (!_uiState.value.stopping) {
                        _uiState.update { it.copy(stopping = true, status = "대화 종료 중…") }
                        activeTransport?.stopCapture()
                        job.cancel()
                    }
                } else {
                    stopForegroundCompat()
                    stopSelfResult(startId)
                }
                return START_NOT_STICKY
            }
            ACTION_STOP -> {
                val job = sessionJob
                if (job == null) {
                    if (!standbyActive) stopSelfResult(startId)
                } else if (!_uiState.value.stopping) {
                    _uiState.update { it.copy(stopping = true, status = "대화 종료 중…") }
                    activeTransport?.stopCapture()
                    job.cancel()
                }
                return if (standbyActive) START_STICKY else START_NOT_STICKY
            }
            ACTION_START -> {
                val playStartChime = intent.getBooleanExtra(EXTRA_PLAY_START_CHIME, true)
                val mode = if (intent.getStringExtra(EXTRA_TRANSPORT_MODE) == VoiceTransportMode.BLE.name) {
                    VoiceTransportMode.BLE
                } else {
                    VoiceTransportMode.SCO
                }
                // 취소된 작업도 종료음을 재생하고 SCO를 해제할 때까지 포그라운드 상태를 유지한다.
                if (sessionJob != null) {
                    startForegroundTyped(activeTransportMode, "안경과 대화 중이에요")
                    return if (standbyActive) START_STICKY else START_NOT_STICKY
                }

                activeTransportMode = mode
                startForegroundTyped(mode, "안경과 대화를 유지하고 있어요")
                if (mode == VoiceTransportMode.BLE) {
                    standbyActive = true
                    ensureBleObserverStarted()
                }
                startVoiceSessionInternal(mode = mode, playStartChime = playStartChime)
                return if (standbyActive) START_STICKY else START_NOT_STICKY
            }
            else -> {
                Log.w("W610Ble", "Ignored unexpected service action: ${intent.action}")
                if (!standbyActive && sessionJob == null) {
                    stopSelfResult(startId)
                }
                return if (standbyActive) START_STICKY else START_NOT_STICKY
            }
        }
    }

    private fun startVoiceSessionInternal(mode: VoiceTransportMode, playStartChime: Boolean) {
        if (sessionJob != null) return
        activeTransportMode = mode
        acquireVoiceWakeLock()
        _uiState.value = VoiceSessionUiState(active = true, starting = true, status = "연속 대화 연결 중...")
        disconnectedByBluetooth = false
        registerBluetoothWatch()
        sessionJob = serviceScope.launch {
            val transport: VoiceAudioTransport = if (mode == VoiceTransportMode.BLE) {
                BleVoiceTransport(
                    context = this@CompanionVoiceService,
                    sharedObserver = sharedBleObserver,
                    onRearButtonStop = ::requestStopFromRearButton,
                )
            } else {
                ScoVoiceTransport(this@CompanionVoiceService)
            }
            activeTransport = transport
            try {
                val result = runVoiceSession(
                    onTurnReady = { currentTurnFinish = it },
                    onStatus = { status -> _uiState.update { it.copy(starting = false, status = status) } },
                    onRoute = { route -> _uiState.update { it.copy(route = route) } },
                    onTranscript = { line ->
                        _uiState.update { state ->
                            val next = if (state.transcript.isEmpty()) line else "${state.transcript}\n\n$line"
                            state.copy(
                                transcript = next,
                                liveTranscript = "",
                                liveAssistantSpeech = "",
                            )
                        }
                    },
                    onPartialTranscript = { userText, assistantText ->
                        val partial = formatTurnEntry(userText, assistantText)
                        _uiState.update {
                            it.copy(
                                liveTranscript = partial,
                                liveAssistantSpeech = assistantText,
                            )
                        }
                    },
                    playStartChime = playStartChime,
                    transport = transport,
                )
                _uiState.update { it.copy(status = result) }
            } catch (e: CancellationException) {
                if (sessionJob != null && !disconnectedByBluetooth) {
                    _uiState.update { it.copy(status = "연속 대화 종료 · 마이크 해제") }
                }
                throw e
            } catch (e: IllegalStateException) {
                _uiState.update { it.copy(status = e.message ?: "연속 대화 실패") }
            } catch (_: Exception) {
                _uiState.update { it.copy(status = "연속 대화 실패") }
            } finally {
                if (sessionJob != null) {
                    releaseVoiceWakeLock()
                    unregisterBluetoothWatch()
                    currentTurnFinish = null
                    activeTransport = null
                    sessionJob = null
                    if (standbyActive) {
                        updateNotification(standbyNotificationText())
                    } else {
                        stopSelfResult(latestStartId)
                    }
                    _uiState.update {
                        it.copy(
                            active = false,
                            starting = false,
                            stopping = false,
                            liveTranscript = "",
                            liveAssistantSpeech = "",
                        )
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        releaseVoiceWakeLock()
        releaseBleObserver()
        unregisterBluetoothWatch()
        sessionJob = null
        serviceScope.cancel()
        currentTurnFinish = null
        _uiState.update { it.copy(active = false, starting = false, stopping = false) }
        if (activeTransportMode == VoiceTransportMode.SCO) disableBluetoothMic()
        super.onDestroy()
    }

    private fun acquireVoiceWakeLock() {
        if (voiceWakeLock?.isHeld == true) return
        val manager = getSystemService(PowerManager::class.java)
        val lock = manager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SmartGlassesCompanion:VoiceSession").apply {
            setReferenceCounted(false)
        }
        lock.acquire(WAKE_LOCK_TIMEOUT_MS)
        voiceWakeLock = lock
    }

    private fun releaseVoiceWakeLock() {
        try {
            if (voiceWakeLock?.isHeld == true) voiceWakeLock?.release()
        } catch (_: RuntimeException) {
        }
        voiceWakeLock = null
    }

    private fun startForegroundTyped(mode: VoiceTransportMode, contentText: String) {
        ensureNotificationChannel()
        val notification = buildNotification(contentText)
        if (mode == VoiceTransportMode.BLE) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } else {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val types = if (standbyActive) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                } else {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                }
                startForeground(NOTIFICATION_ID, notification, types)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }
    }

    private fun updateNotification(contentText: String) {
        ensureNotificationChannel()
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(contentText))
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun buildNotification(contentText: String): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        builder
            .setContentTitle("쓰담 말벗")
            .setContentText(contentText)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
        if (standbyActive) {
            val stopStandbyIntent = PendingIntent.getService(
                this,
                1,
                Intent(this, CompanionVoiceService::class.java).setAction(ACTION_STOP_STANDBY),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(
                Notification.Action.Builder(null, "대기 끄기", stopStandbyIntent).build()
            )
        }
        return builder.build()
    }

    private fun registerBluetoothWatch() {
        if (audioCallbackRegistered) return
        getSystemService(AudioManager::class.java).registerAudioDeviceCallback(audioDeviceCallback, null)
        audioCallbackRegistered = true
    }

    private fun unregisterBluetoothWatch() {
        if (!audioCallbackRegistered) return
        getSystemService(AudioManager::class.java).unregisterAudioDeviceCallback(audioDeviceCallback)
        audioCallbackRegistered = false
    }

    private fun registerStandbyAudioWatch() {
        if (standbyAudioCallbackRegistered) return
        getSystemService(AudioManager::class.java).registerAudioDeviceCallback(standbyAudioCallback, null)
        standbyAudioCallbackRegistered = true
    }

    private fun unregisterStandbyAudioWatch() {
        if (!standbyAudioCallbackRegistered) return
        getSystemService(AudioManager::class.java).unregisterAudioDeviceCallback(standbyAudioCallback)
        standbyAudioCallbackRegistered = false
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
