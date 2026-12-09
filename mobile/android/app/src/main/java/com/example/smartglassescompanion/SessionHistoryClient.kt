package com.example.smartglassescompanion

import android.util.Log
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONException
import org.json.JSONObject

private const val SERVER_BASE_URL = "http://localhost:8000"
private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
private val historyClient = OkHttpClient.Builder()
    .callTimeout(10, TimeUnit.SECONDS)
    .build()

private suspend fun executeJson(
    label: String,
    request: Request,
    onSuccess: (JSONObject) -> Unit = {},
): Boolean = withContext(Dispatchers.IO) {
    try {
        historyClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                Log.w("SsudamHistory", "$label failed (HTTP ${response.code})")
                return@withContext false
            }
            val body = response.body?.string().orEmpty()
            onSuccess(if (body.isBlank()) JSONObject() else JSONObject(body))
            true
        }
    } catch (e: IOException) {
        Log.w("SsudamHistory", "$label IO error (${e.javaClass.simpleName})")
        false
    } catch (_: JSONException) {
        Log.w("SsudamHistory", "$label returned invalid JSON")
        false
    }
}

internal suspend fun startServerSession(): String? {
    var sessionId: String? = null
    val request = Request.Builder()
        .url("$SERVER_BASE_URL/v1/sessions")
        .post(ByteArray(0).toRequestBody())
        .build()
    executeJson("Start session", request) { json ->
        sessionId = json.optString("session_id").takeIf { it.isNotBlank() }
    }
    return sessionId
}

internal suspend fun saveServerTurn(
    sessionId: String,
    turnNo: Int,
    userText: String,
    assistantText: String,
): Boolean {
    val payload = JSONObject()
        .put("user_text", userText)
        .put("assistant_text", assistantText)
        .toString()
        .toRequestBody(jsonMediaType)
    val request = Request.Builder()
        .url("$SERVER_BASE_URL/v1/sessions/$sessionId/turns/$turnNo")
        .put(payload)
        .build()
    return executeJson("Save turn $turnNo", request)
}

internal suspend fun completeServerSession(sessionId: String): String? {
    var summary: String? = null
    val request = Request.Builder()
        .url("$SERVER_BASE_URL/v1/sessions/$sessionId/complete")
        .post(ByteArray(0).toRequestBody())
        .build()
    executeJson("Complete session", request) { json ->
        val text = json.optString("summary")
        summary = text
        Log.i("SsudamHistory", "Session completed (summaryLen=${text.length})")
    }
    return summary
}

internal suspend fun deleteServerSession(sessionId: String): Boolean {
    val request = Request.Builder()
        .url("$SERVER_BASE_URL/v1/sessions/$sessionId")
        .delete()
        .build()
    return executeJson("Delete session", request)
}
