package com.example.smartglassescompanion

import android.util.Log
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.RequestBody.Companion.toRequestBody
import okio.ByteString
import org.json.JSONObject

private val liveCheckClient = OkHttpClient.Builder()
    .callTimeout(8, TimeUnit.SECONDS)
    .build()

internal suspend fun checkLiveConnection(): String =
    withLiveConnection { _, _ -> "Gemini Live 연결 성공" }

internal suspend fun withLiveConnection(
    manualActivity: Boolean = false,
    useSession: suspend (WebSocket, ReceiveChannel<JSONObject>) -> String,
): String = withContext(Dispatchers.IO) {
    val tokenUrl = "http://localhost:8000/v1/live-tokens" +
        if (manualActivity) "?manual_activity=true" else ""
    val tokenRequest = Request.Builder()
        .url(tokenUrl)
        .post(ByteArray(0).toRequestBody())
        .build()
    val token = try {
        liveCheckClient.newCall(tokenRequest).execute().use { response ->
            if (!response.isSuccessful) return@withContext "토큰 발급 실패 (HTTP ${response.code})"
            JSONObject(response.body?.string().orEmpty()).optString("token")
        }
    } catch (_: IOException) {
        return@withContext "PC의 토큰 서버에 연결하지 못했습니다"
    } catch (_: org.json.JSONException) {
        return@withContext "토큰 서버 응답을 읽지 못했습니다"
    }
    if (token.isBlank()) return@withContext "토큰 서버 응답에 토큰이 없습니다"

    val ready = CompletableDeferred<Boolean>()
    val messages = Channel<JSONObject>(256)
    val request = Request.Builder()
        .url("wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContentConstrained")
        .header("Authorization", "Token $token")
        .build()
    val socket = liveCheckClient.newWebSocket(request, object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            val setup = """{"setup":{"model":"models/gemini-3.8-live","generationConfig":{"responseModalities":["AUDIO"]}}}"""
            if (!webSocket.send(setup)) ready.complete(false)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val message = runCatching { JSONObject(text) }.getOrNull() ?: return
            if (message.has("setupComplete")) {
                ready.complete(true)
            } else if (messages.trySend(message).isFailure) {
                Log.w("SsudamLive", "Live response queue rejected a message")
                messages.close()
                webSocket.cancel()
            }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            onMessage(webSocket, bytes.utf8())
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            Log.w("SsudamLive", "Live socket closing (code=$code reason=$reason)")
            webSocket.close(1000, null)
            ready.complete(false)
            messages.close()
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            Log.w("SsudamLive", "Live socket failure (${t.javaClass.simpleName}, HTTP ${response?.code})")
            ready.complete(false)
            messages.close()
        }
    })
    try {
        when (withTimeoutOrNull(12_000) { ready.await() }) {
            true -> useSession(socket, messages)
            false -> "Gemini Live 연결 실패"
            null -> "Gemini Live 연결 시간 초과"
        }
    } finally {
        socket.cancel()
        messages.cancel()
    }
}
