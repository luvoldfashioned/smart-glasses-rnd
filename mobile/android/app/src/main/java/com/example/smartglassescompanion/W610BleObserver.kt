package com.example.smartglassescompanion

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.SystemClock
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

internal data class BlePcm(val bytes: ByteArray, val sampleRate: Int)

internal class W610BleObserver(
    private val context: Context,
    private val onEvent: (String) -> Unit,
    private val captureNextSample: AtomicBoolean,
    private val onRearButtonPress: () -> Unit = {},
) {
    @Volatile private var gatt: BluetoothGatt? = null
    private val pendingChars = ArrayDeque<BluetoothGattCharacteristic>()
    @Volatile private var subscribedCount = 0
    private var audioSample: ByteArrayOutputStream? = null
    private val captureTimer = Executors.newSingleThreadScheduledExecutor()
    private var idleCheck: ScheduledFuture<*>? = null
    private var lastLiveFrameAt: Long? = null
    private var longestLiveGapMs = 0L
    private var microphoneRequestPending = false
    private var realtimeDecoder: MediaCodec? = null
    private var realtimeReceivedFrames = 0
    private var realtimeQueuedFrames = 0
    private var realtimeDroppedFrames = 0
    private var realtimePcmBytes = 0
    private var realtimeSampleRate = 0
    private var liveCapture: CompletableDeferred<BlePcm>? = null
    private var livePcm: ByteArrayOutputStream? = null
    private var onLivePcm: ((BlePcm) -> Unit)? = null
    private val firstAudioSeen = AtomicBoolean(false)
    @Volatile private var released = false
    private var reconnectTask: ScheduledFuture<*>? = null
    private var reconnectAttempt = 0

    @SuppressLint("MissingPermission")
    @Synchronized
    private fun writeControl(payload: ByteArray): Boolean {
        val connection = gatt ?: return false
        val channel = connection.getService(CONTROL_SERVICE_UUID)?.getCharacteristic(CONTROL_UUID)
        if (subscribedCount == 0 || channel == null) return false
        val writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            connection.writeCharacteristic(channel, payload, writeType) == BluetoothGatt.GATT_SUCCESS
        } else {
            @Suppress("DEPRECATION")
            channel.value = payload
            channel.writeType = writeType
            @Suppress("DEPRECATION")
            connection.writeCharacteristic(channel)
        }
    }

    @SuppressLint("MissingPermission")
    @Synchronized
    fun requestMicrophoneStream() {
        val connection = gatt ?: return onEvent("W610 BLE에 연결해 주세요")
        if (microphoneRequestPending || audioSample != null) {
            return onEvent("BLE 수음 중입니다. 현재 캡처를 마친 뒤 다시 요청하세요")
        }
        val channel = connection.getService(CONTROL_SERVICE_UUID)?.getCharacteristic(CONTROL_UUID)
        if (subscribedCount == 0 || channel == null) {
            onEvent("W610 BLE 수음 채널을 준비하지 못했습니다")
            return
        }
        firstAudioSeen.set(false)
        Log.i(TAG, "BLE microphone requested")
        val queued = writeControl(START_MICROPHONE)
        if (queued) microphoneRequestPending = true
        Log.i(TAG, "BLE microphone request queued=$queued")
        onEvent(if (queued) "BLE 수음 요청을 보냈습니다" else "BLE 수음 요청을 보내지 못했습니다")
    }

    @Synchronized
    fun stopMicrophoneStream(): Boolean {
        val queued = writeControl(STOP_MICROPHONE)
        Log.i(TAG, "BLE microphone stop requested queued=$queued")
        return queued
    }

    fun isReady(): Boolean = gatt != null && subscribedCount > 0

    fun isConnectedOrConnecting(): Boolean = gatt != null

    @Synchronized
    fun finishLiveCaptureEarly(): Boolean {
        if (liveCapture == null || audioSample == null) return false
        Log.i(TAG, "BLE capture early-finish by silence")
        stopMicrophoneStream()
        finishSampleCapture()
        return true
    }

    @Synchronized
    fun finishSampleCapture() {
        val captured = audioSample ?: return onEvent("진행 중인 BLE 캡처가 없습니다")
        audioSample = null
        idleCheck?.cancel(false)
        idleCheck = null
        lastLiveFrameAt = null
        microphoneRequestPending = false
        finishRealtimeDecode()
        liveCapture?.let { capture ->
            val pcm = livePcm
            liveCapture = null
            livePcm = null
            onLivePcm = null
            if (pcm != null && pcm.size() > 0 && realtimeSampleRate > 0) {
                capture.complete(BlePcm(pcm.toByteArray(), realtimeSampleRate))
            } else {
                capture.completeExceptionally(IllegalStateException("BLE 입력을 PCM으로 복원하지 못했습니다"))
            }
            return
        }
        try {
            File(context.cacheDir, "w610-ble-sample.bin").writeBytes(captured.toByteArray())
            Log.i(TAG, "BLE sample ready: frames=${captured.size() / FRAME_SIZE}")
            onEvent(
                "BLE 캡처 완료 · 수신 $realtimeReceivedFrames, 처리 $realtimeQueuedFrames, " +
                    "누락 $realtimeDroppedFrames · PCM ${realtimePcmBytes}B",
            )
        } catch (error: IOException) {
            Log.e(TAG, "BLE sample write failed", error)
            onEvent("BLE 음성 샘플 저장 실패")
        }
    }

    suspend fun capturePcmForLive(onPcm: (BlePcm) -> Unit): BlePcm {
        val capture = beginLiveCapture(onPcm)
        try {
            return withTimeoutOrNull(20_000) { capture.await() }
                ?: error("W610 BLE 수음 완료를 기다리다 시간이 초과됐습니다")
        } finally {
            discardLiveCapture(capture)
        }
    }

    @Synchronized
    private fun beginLiveCapture(onPcm: (BlePcm) -> Unit): CompletableDeferred<BlePcm> {
        check(liveCapture == null && audioSample == null && !microphoneRequestPending) { "진행 중인 BLE 수음을 먼저 마쳐 주세요" }
        val capture = CompletableDeferred<BlePcm>()
        liveCapture = capture
        livePcm = ByteArrayOutputStream()
        onLivePcm = onPcm
        requestMicrophoneStream()
        if (!microphoneRequestPending) {
            discardLiveCapture(capture)
            error("W610에 BLE 수음 요청을 보내지 못했습니다")
        }
        return capture
    }

    @Synchronized
    private fun discardLiveCapture(capture: CompletableDeferred<BlePcm>) {
        if (liveCapture !== capture) return
        liveCapture = null
        livePcm = null
        onLivePcm = null
        audioSample = null
        microphoneRequestPending = false
        idleCheck?.cancel(false)
        idleCheck = null
        releaseRealtimeDecoder()
        capture.cancel()
    }

    private fun consumePcmOutput(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
        if (info.size > 0) {
            livePcm?.let { pcm ->
                if (realtimeSampleRate == 0) {
                    val format = codec.getOutputFormat(index)
                    check(format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) == 1) { "BLE 입력이 모노 PCM이 아닙니다" }
                    realtimeSampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                }
                val output = checkNotNull(codec.getOutputBuffer(index))
                val bytes = ByteArray(info.size)
                output.position(info.offset)
                output.get(bytes)
                pcm.write(bytes)
                onLivePcm?.invoke(BlePcm(bytes, realtimeSampleRate))
            }
            realtimePcmBytes += info.size
        }
        codec.releaseOutputBuffer(index, false)
    }

    @Synchronized
    private fun checkCaptureIdle(captured: ByteArrayOutputStream) {
        if (audioSample !== captured) return
        val lastFrame = lastLiveFrameAt ?: return
        val idleMs = SystemClock.elapsedRealtime() - lastFrame
        if (idleMs >= CAPTURE_IDLE_MS) {
            Log.i(TAG, "BLE capture auto-finish: idleMs=$idleMs maxLiveGapMs=$longestLiveGapMs")
            finishSampleCapture()
        } else {
            idleCheck = captureTimer.schedule(
                { checkCaptureIdle(captured) }, CAPTURE_IDLE_MS - idleMs, TimeUnit.MILLISECONDS,
            )
        }
    }

    @SuppressLint("MissingPermission")
    @Synchronized
    fun start() {
        if (released) return
        reconnectTask?.cancel(false)
        reconnectTask = null
        reconnectAttempt = 0
        startInternal(isRetry = false)
    }

    @SuppressLint("MissingPermission")
    @Synchronized
    fun reconnectNow() {
        if (released) return
        reconnectTask?.cancel(false)
        reconnectTask = null
        reconnectAttempt = 0
        startInternal(isRetry = false)
    }

    @SuppressLint("MissingPermission")
    @Synchronized
    private fun startInternal(isRetry: Boolean) {
        if (released) return
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        val device = adapter?.bondedDevices?.firstOrNull {
            it.name?.contains("W610", ignoreCase = true) == true
        }
        if (device == null) {
            onEvent("페어링된 W610 없음")
            return
        }
        val previous = gatt
        gatt = null
        subscribedCount = 0
        previous?.close()
        if (!isRetry) {
            Log.i(TAG, "Opus decoder: ${findOpusDecoderName() ?: "unavailable"}")
            onEvent("W610 BLE 연결 중...")
        } else {
            Log.i(TAG, "BLE auto-reconnect attempt #$reconnectAttempt")
        }
        gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    @SuppressLint("MissingPermission")
    @Synchronized
    private fun handleDisconnected(closedGatt: BluetoothGatt, status: Int) {
        if (gatt !== closedGatt) return
        subscribedCount = 0
        gatt = null
        closedGatt.close()
        liveCapture?.let(::discardLiveCapture)
        if (released) return
        if (reconnectAttempt < RECONNECT_DELAYS_SEC.size) {
            val delaySec = RECONNECT_DELAYS_SEC[reconnectAttempt]
            reconnectAttempt += 1
            Log.w(TAG, "BLE disconnected (status=$status); retry #$reconnectAttempt in ${delaySec}s")
            onEvent("BLE 연결 끊김 (status=$status) · ${delaySec}초 뒤 재연결")
            reconnectTask?.cancel(false)
            if (!captureTimer.isShutdown) {
                reconnectTask = captureTimer.schedule(
                    { startInternal(isRetry = true) },
                    delaySec,
                    TimeUnit.SECONDS,
                )
            }
        } else {
            Log.w(TAG, "BLE disconnected (status=$status); auto-reconnect paused")
            onEvent("안경 연결 끊김 (status=$status)")
        }
    }

    private fun findOpusDecoderName(): String? {
        val format = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_OPUS,
            16_000,
            1,
        )
        return MediaCodecList(MediaCodecList.REGULAR_CODECS)
            .findDecoderForFormat(format)
    }

    private fun createOpusDecoder(): MediaCodec {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, 16_000, 1)
        format.setByteBuffer("csd-0", ByteBuffer.wrap(OPUS_HEAD))
        format.setByteBuffer("csd-1", ByteBuffer.wrap(OPUS_CODEC_DELAY))
        format.setByteBuffer("csd-2", ByteBuffer.wrap(OPUS_CODEC_DELAY))
        val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
        var started = false
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            started = true
            return codec
        } finally {
            if (!started) codec.release()
        }
    }

    fun decodeCachedSample(): String {
        val sample = File(context.cacheDir, "w610-ble-sample.bin").readBytes()
        if (sample.size < FRAME_SIZE || sample[0] != 0xBC.toByte() || sample[1] != 0x59.toByte()) {
            return "유효한 BLE 음성 프레임이 없습니다"
        }
        val codec = createOpusDecoder()
        try {
            val info = MediaCodec.BufferInfo()
            var frameOffset = 0
            var frameCount = 0
            var pcmBytes = 0
            var outputStatus = MediaCodec.INFO_TRY_AGAIN_LATER
            while (frameOffset + FRAME_SIZE <= sample.size) {
                val inputIndex = codec.dequeueInputBuffer(100_000)
                if (inputIndex < 0) return "Opus 입력 버퍼를 받지 못했습니다 ($frameCount 프레임)"
                val input = codec.getInputBuffer(inputIndex) ?: return "Opus 입력 버퍼가 없습니다"
                input.clear()
                input.put(sample, frameOffset + FRAME_HEADER_SIZE, FRAME_PAYLOAD_SIZE)
                codec.queueInputBuffer(inputIndex, 0, FRAME_PAYLOAD_SIZE, frameCount * 20_000L, 0)
                frameOffset += FRAME_SIZE
                frameCount += 1
                var outputIndex = codec.dequeueOutputBuffer(info, 10_000)
                outputStatus = outputIndex
                if (outputIndex >= 0) {
                    pcmBytes += info.size
                    codec.releaseOutputBuffer(outputIndex, false)
                    outputIndex = codec.dequeueOutputBuffer(info, 0)
                    while (outputIndex >= 0) {
                        pcmBytes += info.size
                        codec.releaseOutputBuffer(outputIndex, false)
                        outputIndex = codec.dequeueOutputBuffer(info, 0)
                    }
                    outputStatus = outputIndex
                }
            }
            val eosIndex = codec.dequeueInputBuffer(100_000)
            if (eosIndex < 0) return "Opus 종료 입력 버퍼를 받지 못했습니다"
            codec.queueInputBuffer(
                eosIndex,
                0,
                0,
                frameCount * 20_000L,
                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
            )
            var sawEndOfStream = false
            repeat(10) {
                if (!sawEndOfStream) {
                    val outputIndex = codec.dequeueOutputBuffer(info, 100_000)
                    outputStatus = outputIndex
                    if (outputIndex >= 0) {
                        pcmBytes += info.size
                        sawEndOfStream = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        codec.releaseOutputBuffer(outputIndex, false)
                    }
                }
            }
            Log.i(TAG, "Opus probe: frames=$frameCount pcmBytes=$pcmBytes outputStatus=$outputStatus")
            return if (pcmBytes > 0) {
                val outputFormat = codec.outputFormat
                val sampleRate = outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                val channels = outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                "Opus 디코딩 출력: $frameCount 프레임 → PCM ${pcmBytes}B, ${sampleRate}Hz/${channels}ch"
            } else {
                "Opus $frameCount 프레임 후 PCM 없음 (출력 상태 $outputStatus)"
            }
        } finally {
            try {
                codec.stop()
            } finally {
                codec.release()
            }
        }
    }

    fun replayCachedSampleRealtime(): String {
        val sample = File(context.cacheDir, "w610-ble-sample.bin").readBytes()
        if (sample.size < FRAME_SIZE || sample.size % FRAME_SIZE != 0) {
            return "저장된 BLE 샘플 길이가 올바르지 않습니다"
        }
        audioSample = ByteArrayOutputStream()
        try {
            startRealtimeDecode()
            if (realtimeDecoder == null) return "실시간 Opus 디코더를 시작하지 못했습니다"
            var offset = 0
            while (offset < sample.size) {
                val frame = sample.copyOfRange(offset, offset + FRAME_SIZE)
                if (frame[0] != 0xBC.toByte() || frame[1] != 0x59.toByte()) {
                    return "저장 샘플에 예상하지 못한 프레임이 있습니다"
                }
                handleNotify(frame)
                offset += FRAME_SIZE
                Thread.sleep(20)
            }
            finishRealtimeDecode()
            return "저장 샘플 순차 점검: 수신 $realtimeReceivedFrames, 처리 $realtimeQueuedFrames, " +
                "누락 $realtimeDroppedFrames · PCM ${realtimePcmBytes}B · ${realtimeSampleRate}Hz"
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            return "저장 샘플 실시간 경로 점검이 중단됐습니다"
        } finally {
            audioSample = null
            releaseRealtimeDecoder()
        }
    }

    @Synchronized
    private fun startRealtimeDecode() {
        releaseRealtimeDecoder()
        realtimeReceivedFrames = 0
        realtimeQueuedFrames = 0
        realtimeDroppedFrames = 0
        realtimePcmBytes = 0
        realtimeSampleRate = 0
        try {
            realtimeDecoder = createOpusDecoder()
            Log.i(TAG, "Realtime Opus decoder ready")
        } catch (error: IOException) {
            Log.e(TAG, "Realtime Opus decoder creation failed", error)
            onEvent("실시간 Opus 디코더를 만들지 못했습니다")
        } catch (error: IllegalArgumentException) {
            Log.e(TAG, "Realtime Opus decoder configuration failed", error)
            onEvent("실시간 Opus 설정에 실패했습니다")
        } catch (error: IllegalStateException) {
            Log.e(TAG, "Realtime Opus decoder state failed", error)
            onEvent("실시간 Opus 디코더를 시작하지 못했습니다")
        }
    }

    @Synchronized
    private fun decodeRealtimeFrame(frame: ByteArray) {
        realtimeReceivedFrames += 1
        val codec = realtimeDecoder ?: return
        try {
            val inputIndex = codec.dequeueInputBuffer(5_000)
            if (inputIndex < 0) {
                realtimeDroppedFrames += 1
                return
            }
            val input = codec.getInputBuffer(inputIndex)
            if (input == null) {
                realtimeDroppedFrames += 1
                return
            }
            input.clear()
            input.put(frame, FRAME_HEADER_SIZE, FRAME_PAYLOAD_SIZE)
            codec.queueInputBuffer(
                inputIndex,
                0,
                FRAME_PAYLOAD_SIZE,
                realtimeQueuedFrames * 20_000L,
                0,
            )
            realtimeQueuedFrames += 1
            val info = MediaCodec.BufferInfo()
            var outputIndex = codec.dequeueOutputBuffer(info, 0)
            while (outputIndex >= 0) {
                if (info.size > 0 && realtimePcmBytes == 0) {
                    Log.i(TAG, "First realtime PCM output after $realtimeQueuedFrames frames")
                }
                consumePcmOutput(codec, outputIndex, info)
                outputIndex = codec.dequeueOutputBuffer(info, 0)
            }
        } catch (error: IllegalStateException) {
            realtimeDroppedFrames += 1
            Log.e(TAG, "Realtime Opus frame decode failed", error)
            onEvent("실시간 Opus 디코딩 상태 오류")
            releaseRealtimeDecoder()
        } catch (error: IllegalArgumentException) {
            realtimeDroppedFrames += 1
            Log.e(TAG, "Realtime Opus frame rejected", error)
            onEvent("실시간 Opus 프레임을 처리하지 못했습니다")
            releaseRealtimeDecoder()
        }
    }

    @Synchronized
    private fun finishRealtimeDecode() {
        val codec = realtimeDecoder ?: return
        try {
            val eosIndex = codec.dequeueInputBuffer(50_000)
            val eosQueued = eosIndex >= 0
            if (eosQueued) {
                codec.queueInputBuffer(
                    eosIndex,
                    0,
                    0,
                    realtimeQueuedFrames * 20_000L,
                    MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                )
            }
            val info = MediaCodec.BufferInfo()
            var sawEndOfStream = false
            repeat(10) {
                if (!sawEndOfStream) {
                    val outputIndex = codec.dequeueOutputBuffer(info, 50_000)
                    if (outputIndex >= 0) {
                        sawEndOfStream = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        consumePcmOutput(codec, outputIndex, info)
                    }
                }
            }
            val format = codec.outputFormat
            val sampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else {
                0
            }
            if (liveCapture != null) {
                check(sawEndOfStream && format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) == 1) {
                    "BLE 디코딩이 끝나지 않았거나 모노 음성이 아닙니다"
                }
            }
            realtimeSampleRate = sampleRate
            Log.i(
                TAG,
                "Realtime Opus: received=$realtimeReceivedFrames queued=$realtimeQueuedFrames " +
                    "dropped=$realtimeDroppedFrames pcmBytes=$realtimePcmBytes " +
                    "sampleRate=$sampleRate eosQueued=$eosQueued",
            )
            onEvent(
                "실시간 Opus: 수신 $realtimeReceivedFrames, 처리 $realtimeQueuedFrames, " +
                    "누락 $realtimeDroppedFrames 프레임 · PCM ${realtimePcmBytes}B",
            )
        } catch (error: IllegalStateException) {
            Log.e(TAG, "Realtime Opus finalization failed", error)
            onEvent("실시간 Opus 마무리에 실패했습니다")
        } finally {
            releaseRealtimeDecoder()
        }
    }

    @Synchronized
    private fun releaseRealtimeDecoder() {
        val codec = realtimeDecoder ?: return
        realtimeDecoder = null
        try {
            codec.stop()
        } catch (error: IllegalStateException) {
            Log.w(TAG, "Realtime Opus decoder stopped unexpectedly", error)
        } finally {
            codec.release()
        }
    }

    @SuppressLint("MissingPermission")
    @Synchronized
    fun release() {
        released = true
        reconnectTask?.cancel(false)
        reconnectTask = null
        subscribedCount = 0
        captureTimer.shutdownNow()
        liveCapture?.let(::discardLiveCapture)
        pendingChars.clear()
        audioSample = null
        microphoneRequestPending = false
        releaseRealtimeDecoder()
        val previous = gatt
        gatt = null
        previous?.close()
    }

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (this@W610BleObserver.gatt !== gatt) {
                gatt.close()
                return
            }
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                onEvent("BLE 연결됨 · 서비스 탐색 중")
                if (!gatt.discoverServices()) {
                    retrySubscription(gatt, "service discovery did not start")
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                handleDisconnected(gatt, status)
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (this@W610BleObserver.gatt !== gatt) return
            if (status != BluetoothGatt.GATT_SUCCESS) {
                handleDisconnected(gatt, status)
                return
            }
            pendingChars.clear()
            subscribedCount = 0
            for (service in gatt.services) {
                for (ch in service.characteristics) {
                    if (ch.uuid == EVENT_UUID) pendingChars.addLast(ch)
                }
            }
            if (pendingChars.isEmpty()) {
                retrySubscription(gatt, "event channel missing")
                return
            }
            subscribeNext(gatt)
        }

        @SuppressLint("MissingPermission")
        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int,
        ) {
            if (this@W610BleObserver.gatt !== gatt) return
            if (status == BluetoothGatt.GATT_SUCCESS) subscribedCount += 1
            subscribeNext(gatt)
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            handleNotify(value, SystemClock.elapsedRealtime())
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
        ) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                @Suppress("DEPRECATION")
                val value = characteristic.value ?: return
                handleNotify(value, SystemClock.elapsedRealtime())
            }
        }
    }

    private fun retrySubscription(gatt: BluetoothGatt, reason: String) {
        Log.w(TAG, "BLE subscription failed: $reason")
        handleDisconnected(gatt, BluetoothGatt.GATT_FAILURE)
    }

    @SuppressLint("MissingPermission")
    private fun subscribeNext(gatt: BluetoothGatt) {
        while (pendingChars.isNotEmpty()) {
            val ch = pendingChars.removeFirst()
            if (!gatt.setCharacteristicNotification(ch, true)) continue
            val descriptor = ch.getDescriptor(CCCD_UUID) ?: continue
            val enableValue = if ((ch.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0) {
                BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            } else {
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            }
            val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gatt.writeDescriptor(descriptor, enableValue) == BluetoothGatt.GATT_SUCCESS
            } else {
                @Suppress("DEPRECATION")
                descriptor.value = enableValue
                @Suppress("DEPRECATION")
                gatt.writeDescriptor(descriptor)
            }
            if (started) return
        }
        if (subscribedCount == 0) {
            retrySubscription(gatt, "no subscribed channels")
            return
        }
        reconnectAttempt = 0
        Log.i(TAG, "subscribed count=$subscribedCount")
        onEvent("BLE 구독 완료 (${subscribedCount}개 채널 대기 중)")
    }

    @Synchronized
    private fun handleNotify(value: ByteArray, receivedAt: Long? = null) {
        if (value.contentEquals(ASSISTANT_END)) {
            Log.i(TAG, "Assistant end signal")
            if (audioSample != null) finishSampleCapture()
            return
        }
        if (!value.contentEquals(REAR_BUTTON_START)) {
            if (value.size == FRAME_SIZE && value[0] == 0xBC.toByte() &&
                value[1] == 0x59.toByte()
            ) {
                if (firstAudioSeen.compareAndSet(false, true)) {
                    Log.i(TAG, "First BLE microphone frame")
                }
                audioSample?.let { captured ->
                    if (receivedAt != null && !captureTimer.isShutdown) {
                        val previousFrame = lastLiveFrameAt
                        lastLiveFrameAt = receivedAt
                        if (previousFrame == null) {
                            idleCheck = captureTimer.schedule(
                                { checkCaptureIdle(captured) }, CAPTURE_IDLE_MS, TimeUnit.MILLISECONDS,
                            )
                        } else {
                            longestLiveGapMs = maxOf(longestLiveGapMs, receivedAt - previousFrame)
                        }
                    }
                    if (liveCapture == null && captured.size() < FRAME_SIZE * 650) captured.write(value)
                    decodeRealtimeFrame(value)
                }
                return
            }
            val command = if (value.size >= 6 && value[0] == 0xBC.toByte()) {
                "0x${(value[1].toInt() and 0xff).toString(16).padStart(2, '0')}"
            } else {
                "unknown"
            }
            if (value.size == 20 && value[0] == 0xBC.toByte() && value[1] == 0x73.toByte()) {
                val eventType = "%02x".format(value[6].toInt() and 0xff)
                val fingerprint = MessageDigest.getInstance("SHA-256").digest(value)
                    .take(6).joinToString("") { "%02x".format(it.toInt() and 0xff) }
                Log.i(TAG, "Device report: bytes=20 command=$command type=0x$eventType fingerprint=$fingerprint")
            } else if (command == "0x73" && value.size in 7..16) {
                val hex = value.joinToString("-") { "%02X".format(it) }
                Log.i(TAG, "Other assistant notification: bytes=${value.size} command=$command hex=$hex")
            } else {
                Log.i(TAG, "Other assistant notification: bytes=${value.size} command=$command")
            }
            return
        }
        Log.i(TAG, "Assistant start signal")
        val fromAppRequest = microphoneRequestPending
        microphoneRequestPending = false
        idleCheck?.cancel(false)
        idleCheck = null
        lastLiveFrameAt = null
        longestLiveGapMs = 0L
        val keepDiagnosticSample = captureNextSample.getAndSet(false)
        audioSample = if (keepDiagnosticSample || liveCapture != null) ByteArrayOutputStream() else null
        if (audioSample != null) startRealtimeDecode()
        onEvent(if (fromAppRequest) "BLE 수음 시작됨" else "음성 비서 시작 신호 감지")
        if (!fromAppRequest) onRearButtonPress()
    }

    private companion object {
        const val TAG = "W610Ble"
        const val CAPTURE_IDLE_MS = 1_200L
        const val FRAME_SIZE = 46
        const val FRAME_HEADER_SIZE = 6
        const val FRAME_PAYLOAD_SIZE = 40
        val OPUS_CODEC_DELAY = ByteBuffer.allocate(8)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putLong(80_000_000L)
            .array()
        val OPUS_HEAD = byteArrayOf(
            0x4F, 0x70, 0x75, 0x73, 0x48, 0x65, 0x61, 0x64,
            0x01, 0x01, 0x00, 0x0F, 0x80.toByte(), 0x3E, 0x00, 0x00,
            0x00, 0x00, 0x00,
        )
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        val REAR_BUTTON_START = byteArrayOf(
            0xBC.toByte(), 0x73, 0x02, 0x00, 0xC0.toByte(), 0x80.toByte(), 0x03, 0x01
        )
        val ASSISTANT_END = byteArrayOf(
            0xBC.toByte(), 0x73, 0x02, 0x00, 0xC6.toByte(), 0xD0.toByte(), 0x0A, 0x01
        )
        val EVENT_UUID: UUID = UUID.fromString("de5bf729-d711-4e47-af26-65e3012a5dc7")
        val CONTROL_SERVICE_UUID: UUID = UUID.fromString("de5bf728-d711-4e47-af26-65e3012a5dc7")
        val CONTROL_UUID: UUID = UUID.fromString("de5bf72a-d711-4e47-af26-65e3012a5dc7")
        // HeyCyan 호환 모델의 순정 음성 비서 수음 명령이다.
        val START_MICROPHONE = byteArrayOf(0xBC.toByte(), 0x41, 0x03, 0x00, 0x90.toByte(), 0x52.toByte(), 0x02, 0x01, 0x07)
        val STOP_MICROPHONE = byteArrayOf(0xBC.toByte(), 0x41, 0x03, 0x00, 0x90.toByte(), 0x57, 0x02, 0x01, 0x0B)
        val RECONNECT_DELAYS_SEC = longArrayOf(2L, 4L, 8L)
    }
}
