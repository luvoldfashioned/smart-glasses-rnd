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

internal data class FamilyNoteItem(
    val noteId: String,
    val author: String,
    val content: String,
    val createdAt: String,
    val deliveredAt: String?,
)

internal data class MemoryFactItem(
    val factId: String,
    val sessionId: String,
    val category: String,
    val factKey: String,
    val content: String,
    val status: String,
    val updatedAt: String,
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

private fun JSONObject.toFamilyNoteItem(): FamilyNoteItem = FamilyNoteItem(
    noteId = optString("note_id"),
    author = optString("author"),
    content = optString("content"),
    createdAt = optString("created_at"),
    deliveredAt = if (isNull("delivered_at")) null else optString("delivered_at").takeIf { it.isNotBlank() },
)

private fun JSONObject.toMemoryFactItem(): MemoryFactItem = MemoryFactItem(
    factId = optString("fact_id"),
    sessionId = optString("session_id"),
    category = optString("category"),
    factKey = optString("fact_key"),
    content = optString("content"),
    status = optString("status"),
    updatedAt = optString("updated_at"),
)

internal suspend fun fetchFamilyNotes(includeDelivered: Boolean = true): List<FamilyNoteItem>? {
    var result: List<FamilyNoteItem>? = null
    val request = Request.Builder()
        .url("$SERVER_BASE_URL/v1/family-notes?include_delivered=$includeDelivered")
        .get()
        .build()
    executeJson("Fetch family notes", request) { json ->
        val array = json.optJSONArray("notes")
        val list = mutableListOf<FamilyNoteItem>()
        if (array != null) {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                list.add(item.toFamilyNoteItem())
            }
        }
        result = list
    }
    return result
}

internal suspend fun createFamilyNote(author: String, content: String): FamilyNoteItem? {
    var result: FamilyNoteItem? = null
    val payload = JSONObject()
        .put("author", author)
        .put("content", content)
        .toString()
        .toRequestBody(jsonMediaType)
    val request = Request.Builder()
        .url("$SERVER_BASE_URL/v1/family-notes")
        .post(payload)
        .build()
    executeJson("Create family note", request) { json ->
        result = json.toFamilyNoteItem()
    }
    return result
}

internal suspend fun resendFamilyNote(noteId: String): FamilyNoteItem? {
    var result: FamilyNoteItem? = null
    val request = Request.Builder()
        .url("$SERVER_BASE_URL/v1/family-notes/$noteId/resend")
        .post(ByteArray(0).toRequestBody())
        .build()
    executeJson("Resend family note", request) { json ->
        result = json.toFamilyNoteItem()
    }
    return result
}

internal suspend fun deleteFamilyNote(noteId: String): Boolean {
    val request = Request.Builder()
        .url("$SERVER_BASE_URL/v1/family-notes/$noteId")
        .delete()
        .build()
    return executeJson("Delete family note", request)
}

internal suspend fun fetchMemoryFacts(): List<MemoryFactItem>? {
    var result: List<MemoryFactItem>? = null
    val request = Request.Builder()
        .url("$SERVER_BASE_URL/v1/memory-facts")
        .get()
        .build()
    executeJson("Fetch memory facts", request) { json ->
        val array = json.optJSONArray("facts")
        val list = mutableListOf<MemoryFactItem>()
        if (array != null) {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                list.add(item.toMemoryFactItem())
            }
        }
        result = list
    }
    return result
}

internal suspend fun updateMemoryFact(
    factId: String,
    content: String,
    status: String,
): MemoryFactItem? {
    var result: MemoryFactItem? = null
    val payload = JSONObject()
        .put("content", content)
        .put("status", status)
        .toString()
        .toRequestBody(jsonMediaType)
    val request = Request.Builder()
        .url("$SERVER_BASE_URL/v1/memory-facts/$factId")
        .patch(payload)
        .build()
    executeJson("Update memory fact", request) { json ->
        result = json.toMemoryFactItem()
    }
    return result
}

internal suspend fun deleteMemoryFact(factId: String): Boolean {
    val request = Request.Builder()
        .url("$SERVER_BASE_URL/v1/memory-facts/$factId")
        .delete()
        .build()
    return executeJson("Delete memory fact", request)
}
