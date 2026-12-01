package com.example.smartglassescompanion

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
    manualTurn: Boolean = false,
    useSession: suspend (WebSocket, ReceiveChannel<JSONObject>) -> String,
): String = withContext(Dispatchers.IO) {
    val tokenRequest = Request.Builder()
        .url("http://localhost:8000/v1/live-tokens")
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
    val messages = Channel<JSONObject>(64)
    val request = Request.Builder()
        .url("wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContentConstrained")
        .header("Authorization", "Token $token")
        .build()
    val socket = liveCheckClient.newWebSocket(request, object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            val setup = JSONObject()
                .put("model", "models/gemini-3.8-live")
                .put("generationConfig", JSONObject().put("responseModalities", org.json.JSONArray().put("AUDIO")))
            if (manualTurn) {
                setup.put("realtimeInputConfig", JSONObject()
                    .put("automaticActivityDetection", JSONObject().put("disabled", true)))
            }
            if (!webSocket.send(JSONObject().put("setup", setup).toString())) ready.complete(false)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val message = runCatching { JSONObject(text) }.getOrNull() ?: return
            if (message.has("setupComplete")) {
                ready.complete(true)
            } else if (messages.trySend(message).isFailure) {
                messages.close()
                webSocket.cancel()
            }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            onMessage(webSocket, bytes.utf8())
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
            ready.complete(false)
            messages.close()
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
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
