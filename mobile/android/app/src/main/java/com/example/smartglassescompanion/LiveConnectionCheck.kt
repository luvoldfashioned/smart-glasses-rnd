package com.example.smartglassescompanion

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.util.Log
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.RequestBody.Companion.toRequestBody
import okio.ByteString
import org.json.JSONObject

private val liveTokenClient = OkHttpClient.Builder()
    .callTimeout(20, TimeUnit.SECONDS)
    .followRedirects(false)
    .addInterceptor(AppAccount.interceptor)
    .build()

private val liveCheckClient = OkHttpClient.Builder()
    .callTimeout(8, TimeUnit.SECONDS)
    .build()

internal data class CoarseLocationQuery(
    val lat: String,
    val lon: String,
    val city: String?,
)

private suspend fun resolveCityName(context: Context, lat: Double, lon: Double): String? {
    if (!Geocoder.isPresent()) return null
    val geocoder = Geocoder(context, Locale.KOREAN)
    val address = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val deferred = CompletableDeferred<String?>()
        runCatching {
            geocoder.getFromLocation(lat, lon, 1) { addresses ->
                val first = addresses.firstOrNull()
                deferred.complete(first?.locality ?: first?.subAdminArea ?: first?.adminArea)
            }
        }.onFailure { deferred.complete(null) }
        withTimeoutOrNull(1_000) { deferred.await() }
    } else {
        @Suppress("DEPRECATION")
        runCatching {
            val first = geocoder.getFromLocation(lat, lon, 1)?.firstOrNull()
            first?.locality ?: first?.subAdminArea ?: first?.adminArea
        }.getOrNull()
    }
    return address?.trim()?.takeIf { it.isNotEmpty() }
}

internal suspend fun resolveCoarseLocation(context: Context): CoarseLocationQuery? {
    if (context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
        return null
    }
    val manager = context.getSystemService(LocationManager::class.java) ?: return null
    val providers = buildList {
        add(LocationManager.NETWORK_PROVIDER)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(LocationManager.FUSED_PROVIDER)
        add(LocationManager.PASSIVE_PROVIDER)
        add(LocationManager.GPS_PROVIDER)
    }
    var best: Location? = null
    for (provider in providers) {
        val candidate = runCatching { manager.getLastKnownLocation(provider) }.getOrNull() ?: continue
        if (best == null || candidate.time > best.time) best = candidate
    }
    if (best == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val deferred = CompletableDeferred<Location?>()
        runCatching {
            manager.getCurrentLocation(LocationManager.NETWORK_PROVIDER, null, context.mainExecutor) { loc ->
                deferred.complete(loc)
            }
        }.onFailure { deferred.complete(null) }
        best = withTimeoutOrNull(1_500) { deferred.await() }
    }
    val location = best ?: return null
    val latStr = String.format(Locale.US, "%.2f", location.latitude)
    val lonStr = String.format(Locale.US, "%.2f", location.longitude)
    val city = resolveCityName(context, location.latitude, location.longitude)
    return CoarseLocationQuery(latStr, lonStr, city)
}

internal suspend fun checkLiveConnection(): String =
    withLiveConnection { _, _ -> "Gemini Live 연결 성공" }

internal suspend fun withLiveConnection(
    manualActivity: Boolean = false,
    context: Context? = null,
    onInjectedNoteIds: (List<String>?) -> Unit = {},
    useSession: suspend (WebSocket, ReceiveChannel<JSONObject>) -> String,
): String = withContext(Dispatchers.IO) {
    val coarseLocation = context?.let { resolveCoarseLocation(it) }
    val tokenUrl = "$serverBaseUrl/v1/live-tokens".toHttpUrl().newBuilder().apply {
        if (manualActivity) addQueryParameter("manual_activity", "true")
        if (coarseLocation != null) {
            addQueryParameter("lat", coarseLocation.lat)
            addQueryParameter("lon", coarseLocation.lon)
            coarseLocation.city?.let { addQueryParameter("city", it) }
        }
    }.build()
    val tokenRequest = Request.Builder()
        .url(tokenUrl)
        .post(ByteArray(0).toRequestBody())
        .build()
    val (token, injectedNoteIds) = try {
        liveTokenClient.newCall(tokenRequest).execute().use { response ->
            if (!response.isSuccessful) return@withContext "토큰 발급 실패 (HTTP ${response.code})"
            val json = JSONObject(response.body?.string().orEmpty())
            val noteIds = if (json.has("injected_note_ids")) {
                val array = json.optJSONArray("injected_note_ids")
                buildList<String> {
                    if (array != null) {
                        for (index in 0 until array.length()) {
                            val id = array.optString(index)
                            if (id.isNotBlank()) add(id)
                        }
                    }
                }
            } else {
                null
            }
            json.optString("token") to noteIds
        }
    } catch (_: IOException) {
        return@withContext "쓰담 서버에 연결하지 못했습니다"
    } catch (_: org.json.JSONException) {
        return@withContext "토큰 서버 응답을 읽지 못했습니다"
    }
    if (token.isBlank()) return@withContext "토큰 서버 응답에 토큰이 없습니다"
    onInjectedNoteIds(injectedNoteIds)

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
