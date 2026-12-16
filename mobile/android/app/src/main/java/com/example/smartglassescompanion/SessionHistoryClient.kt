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

internal data class SessionSummaryItem(
    val sessionId: String,
    val startedAt: String,
    val endedAt: String?,
    val summary: String,
    val turnCount: Int,
)

internal data class SessionTurnItem(
    val turnNo: Int,
    val userText: String,
    val assistantText: String,
)

internal data class SessionDetail(
    val sessionId: String,
    val startedAt: String,
    val endedAt: String?,
    val summary: String,
    val turns: List<SessionTurnItem>,
)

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

internal suspend fun fetchServerSessions(): List<SessionSummaryItem>? {
    var result: List<SessionSummaryItem>? = null
    val request = Request.Builder()
        .url("$SERVER_BASE_URL/v1/sessions")
        .get()
        .build()
    executeJson("Fetch sessions", request) { json ->
        val array = json.optJSONArray("sessions")
        val list = mutableListOf<SessionSummaryItem>()
        if (array != null) {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                list.add(
                    SessionSummaryItem(
                        sessionId = item.optString("session_id"),
                        startedAt = item.optString("started_at"),
                        endedAt = if (item.isNull("ended_at")) null else item.optString("ended_at"),
                        summary = item.optString("summary"),
                        turnCount = item.optInt("turn_count"),
                    )
                )
            }
        }
        result = list
    }
    return result
}

internal suspend fun fetchServerSessionDetail(sessionId: String): SessionDetail? {
    var result: SessionDetail? = null
    val request = Request.Builder()
        .url("$SERVER_BASE_URL/v1/sessions/$sessionId")
        .get()
        .build()
    executeJson("Fetch session detail", request) { json ->
        val turnsArray = json.optJSONArray("turns")
        val turns = mutableListOf<SessionTurnItem>()
        if (turnsArray != null) {
            for (index in 0 until turnsArray.length()) {
                val turn = turnsArray.optJSONObject(index) ?: continue
                turns.add(
                    SessionTurnItem(
                        turnNo = turn.optInt("turn_no"),
                        userText = turn.optString("user_text"),
                        assistantText = turn.optString("assistant_text"),
                    )
                )
            }
        }
        result = SessionDetail(
            sessionId = json.optString("session_id"),
            startedAt = json.optString("started_at"),
            endedAt = if (json.isNull("ended_at")) null else json.optString("ended_at"),
            summary = json.optString("summary"),
            turns = turns,
        )
    }
    return result
}
