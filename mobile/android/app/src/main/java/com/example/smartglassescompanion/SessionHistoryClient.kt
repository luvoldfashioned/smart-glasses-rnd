package com.example.smartglassescompanion

import android.content.Context
import android.util.Log
import java.io.IOException
import java.util.Calendar
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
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
    val isBookmarked: Boolean = false,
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
    val isBookmarked: Boolean = false,
)

internal data class FamilyNoteItem(
    val noteId: String,
    val author: String,
    val content: String,
    val sortOrder: Int = 0,
    val deliverOnGreeting: Boolean = false,
    val expiresAt: String? = null,
    val status: String = "pending",
    val isPriority: Boolean = false,
    val createdAt: String,
    val deliveredAt: String?,
)

internal enum class FamilyNoteExpiryOption(val label: String) {
    NONE("기한 없음"),
    TODAY("오늘까지"),
    TOMORROW("내일까지"),
    CUSTOM("직접 선택"),
}

internal sealed interface CreateFamilyNoteResult {
    data class Success(val item: FamilyNoteItem) : CreateFamilyNoteResult
    data class GreetingConflict(val currentId: String, val content: String) : CreateFamilyNoteResult
    data object GreetingRemoved : CreateFamilyNoteResult
    data object Failed : CreateFamilyNoteResult
}

internal data class NoteDeadline(
    val option: FamilyNoteExpiryOption = FamilyNoteExpiryOption.NONE,
    val customMillis: Long? = null,
) {
    fun iso(): String? {
        if (option == FamilyNoteExpiryOption.NONE) return null
        val seoul = java.util.TimeZone.getTimeZone("Asia/Seoul")
        val cal = Calendar.getInstance(seoul)
        if (option == FamilyNoteExpiryOption.CUSTOM) {
            cal.timeInMillis = requireNotNull(customMillis)
        } else {
            cal.add(Calendar.DAY_OF_MONTH, if (option == FamilyNoteExpiryOption.TODAY) 1 else 2)
            cal.set(Calendar.HOUR_OF_DAY, 0)
            cal.set(Calendar.MINUTE, 0)
        }
        return java.text.SimpleDateFormat(
            "yyyy-MM-dd'T'HH:mm:00'+09:00'", java.util.Locale.US,
        ).apply { timeZone = seoul }.format(cal.time)
    }
}

internal data class MemoryFactItem(
    val factId: String,
    val sessionId: String,
    val category: String,
    val factKey: String,
    val content: String,
    val status: String,
    val eventAt: String? = null,
    val place: String? = null,
    val isBookmarked: Boolean = false,
    val updatedAt: String,
)

internal data class RoutineItem(
    val routineId: String,
    val title: String,
    val timeOfDay: String,
    val weekdays: List<Int>,
    val enabled: Boolean,
    val lastCompletedDate: String?,
    val completedToday: Boolean,
    val createdAt: String,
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

internal suspend fun completeServerSession(
    sessionId: String,
    deliveredNoteIds: List<String>? = null,
): String? {
    var summary: String? = null
    val body = if (deliveredNoteIds != null) {
        JSONObject()
            .put("delivered_note_ids", JSONArray(deliveredNoteIds))
            .toString()
            .toRequestBody(jsonMediaType)
    } else {
        ByteArray(0).toRequestBody()
    }
    val request = Request.Builder()
        .url("$SERVER_BASE_URL/v1/sessions/$sessionId/complete")
        .post(body)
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

internal data class PagedResult<T>(
    val items: List<T>,
    val total: Int,
    val hasMore: Boolean,
)

internal enum class HistoryPeriodFilter(val label: String) {
    ALL("전체"),
    TODAY("오늘"),
    THIS_WEEK("이번 주"),
    THIS_MONTH("이번 달"),
}

internal fun resolvePeriodDateRange(filter: HistoryPeriodFilter): Pair<String?, String?> {
    if (filter == HistoryPeriodFilter.ALL) return null to null
    val cal = Calendar.getInstance()
    fun formatCal(c: Calendar): String = String.format(
        "%04d-%02d-%02d",
        c.get(Calendar.YEAR),
        c.get(Calendar.MONTH) + 1,
        c.get(Calendar.DAY_OF_MONTH),
    )
    return when (filter) {
        HistoryPeriodFilter.ALL -> null to null
        HistoryPeriodFilter.TODAY -> {
            val today = formatCal(cal)
            today to today
        }
        HistoryPeriodFilter.THIS_WEEK -> {
            val start = cal.clone() as Calendar
            start.firstDayOfWeek = Calendar.MONDAY
            val dow = start.get(Calendar.DAY_OF_WEEK)
            val diffToMonday = if (dow == Calendar.SUNDAY) -6 else Calendar.MONDAY - dow
            start.add(Calendar.DAY_OF_MONTH, diffToMonday)
            val end = start.clone() as Calendar
            end.add(Calendar.DAY_OF_MONTH, 6)
            formatCal(start) to formatCal(end)
        }
        HistoryPeriodFilter.THIS_MONTH -> {
            val start = cal.clone() as Calendar
            start.set(Calendar.DAY_OF_MONTH, 1)
            val end = start.clone() as Calendar
            end.set(Calendar.DAY_OF_MONTH, end.getActualMaximum(Calendar.DAY_OF_MONTH))
            formatCal(start) to formatCal(end)
        }
    }
}

internal suspend fun queryServerSessions(
    limit: Int = 20,
    offset: Int = 0,
    dateFrom: String? = null,
    dateTo: String? = null,
    query: String? = null,
    bookmarkedOnly: Boolean = false,
): PagedResult<SessionSummaryItem>? {
    var result: PagedResult<SessionSummaryItem>? = null
    val urlBuilder = "$SERVER_BASE_URL/v1/sessions".toHttpUrl().newBuilder()
        .addQueryParameter("limit", limit.toString())
        .addQueryParameter("offset", offset.toString())
    if (!dateFrom.isNullOrBlank()) urlBuilder.addQueryParameter("date_from", dateFrom.trim())
    if (!dateTo.isNullOrBlank()) urlBuilder.addQueryParameter("date_to", dateTo.trim())
    if (!query.isNullOrBlank()) urlBuilder.addQueryParameter("q", query.trim())
    if (bookmarkedOnly) urlBuilder.addQueryParameter("bookmarked_only", "true")
    val request = Request.Builder()
        .url(urlBuilder.build())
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
                        isBookmarked = item.optBoolean("is_bookmarked", false),
                    )
                )
            }
        }
        val total = json.optInt("total", list.size)
        val hasMore = json.optBoolean("has_more", false)
        result = PagedResult(items = list, total = total, hasMore = hasMore)
    }
    return result
}

internal suspend fun setSessionBookmarked(
    sessionId: String,
    isBookmarked: Boolean,
): SessionSummaryItem? {
    var result: SessionSummaryItem? = null
    val payload = JSONObject()
        .put("is_bookmarked", isBookmarked)
        .toString()
        .toRequestBody(jsonMediaType)
    val request = Request.Builder()
        .url("$SERVER_BASE_URL/v1/sessions/$sessionId")
        .patch(payload)
        .build()
    executeJson("Bookmark session", request) { item ->
        result = SessionSummaryItem(
            sessionId = item.optString("session_id"),
            startedAt = item.optString("started_at"),
            endedAt = if (item.isNull("ended_at")) null else item.optString("ended_at"),
            summary = item.optString("summary"),
            turnCount = item.optInt("turn_count"),
            isBookmarked = item.optBoolean("is_bookmarked", isBookmarked),
        )
    }
    return result
}

internal suspend fun fetchServerSessions(): List<SessionSummaryItem>? =
    queryServerSessions()?.items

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
            isBookmarked = json.optBoolean("is_bookmarked", false),
        )
    }
    return result
}

private fun JSONObject.toFamilyNoteItem(): FamilyNoteItem {
    val deliveredAt = if (isNull("delivered_at")) null else optString("delivered_at").takeIf { it.isNotBlank() }
    val expiresAt = if (isNull("expires_at")) null else optString("expires_at").takeIf { it.isNotBlank() }
    val deliverOnGreeting = optBoolean("deliver_on_greeting", optBoolean("is_priority", false))
    return FamilyNoteItem(
        noteId = optString("note_id"),
        author = optString("author"),
        content = optString("content"),
        sortOrder = optInt("sort_order", 0),
        deliverOnGreeting = deliverOnGreeting,
        expiresAt = expiresAt,
        status = optString("status").ifBlank { if (deliveredAt != null) "delivered" else "pending" },
        isPriority = deliverOnGreeting,
        createdAt = optString("created_at"),
        deliveredAt = deliveredAt,
    )
}

private fun JSONObject.toMemoryFactItem(): MemoryFactItem = MemoryFactItem(
    factId = optString("fact_id"),
    sessionId = optString("session_id"),
    category = optString("category"),
    factKey = optString("fact_key"),
    content = optString("content"),
    status = optString("status"),
    eventAt = if (isNull("event_at")) null else optString("event_at").takeIf { it.isNotBlank() },
    place = if (isNull("place")) null else optString("place").takeIf { it.isNotBlank() },
    isBookmarked = optBoolean("is_bookmarked", false),
    updatedAt = optString("updated_at"),
)

internal enum class FamilyNoteStatusFilter(val label: String, val queryValue: String) {
    ALL("전체", "all"),
    PENDING("대기", "pending"),
    DELIVERED("완료", "delivered"),
    EXPIRED("만료", "expired"),
}

internal data class FamilyNoteQueryPage(
    val items: List<FamilyNoteItem>,
    val total: Int,
    val hasMore: Boolean,
    val queueVersion: String,
)

internal sealed interface ReorderNotesResult {
    data class Success(val items: List<FamilyNoteItem>, val queueVersion: String) : ReorderNotesResult
    data object Conflict : ReorderNotesResult
    data object Failed : ReorderNotesResult
}

internal suspend fun queryFamilyNotes(
    status: String = "all",
    limit: Int = 20,
    offset: Int = 0,
): FamilyNoteQueryPage? {
    var result: FamilyNoteQueryPage? = null
    val url = "$SERVER_BASE_URL/v1/family-notes".toHttpUrl().newBuilder()
        .addQueryParameter("status", status)
        .addQueryParameter("limit", limit.toString())
        .addQueryParameter("offset", offset.toString())
        .build()
    val request = Request.Builder()
        .url(url)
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
        val total = json.optInt("total", list.size)
        val hasMore = json.optBoolean("has_more", false)
        val queueVersion = json.optString("queue_version")
        result = FamilyNoteQueryPage(
            items = list,
            total = total,
            hasMore = hasMore,
            queueVersion = queueVersion,
        )
    }
    return result
}

internal suspend fun reorderFamilyNotes(
    orderedIds: List<String>,
    greetingNoteId: String?,
    version: String,
): ReorderNotesResult = withContext(Dispatchers.IO) {
    val bodyObj = JSONObject()
        .put("ordered_ids", JSONArray(orderedIds))
        .put("greeting_note_id", greetingNoteId ?: JSONObject.NULL)
        .put("version", version)
    val request = Request.Builder()
        .url("$SERVER_BASE_URL/v1/family-notes/order")
        .put(bodyObj.toString().toRequestBody(jsonMediaType))
        .build()
    try {
        historyClient.newCall(request).execute().use { response ->
            if (response.code == 409) {
                return@withContext ReorderNotesResult.Conflict
            }
            if (!response.isSuccessful) {
                Log.w("SsudamHistory", "Reorder family notes failed (HTTP ${response.code})")
                return@withContext ReorderNotesResult.Failed
            }
            val raw = response.body?.string().orEmpty()
            val json = if (raw.isBlank()) JSONObject() else JSONObject(raw)
            val array = json.optJSONArray("notes")
            val list = mutableListOf<FamilyNoteItem>()
            if (array != null) {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    list.add(item.toFamilyNoteItem())
                }
            }
            ReorderNotesResult.Success(list, json.optString("queue_version"))
        }
    } catch (e: IOException) {
        Log.w("SsudamHistory", "Reorder family notes IO error (${e.javaClass.simpleName})")
        ReorderNotesResult.Failed
    } catch (_: JSONException) {
        Log.w("SsudamHistory", "Reorder family notes returned invalid JSON")
        ReorderNotesResult.Failed
    }
}

internal suspend fun fetchFamilyNotes(includeDelivered: Boolean = true): List<FamilyNoteItem>? =
    queryFamilyNotes(status = if (includeDelivered) "all" else "pending")?.items

internal suspend fun createFamilyNote(
    author: String,
    content: String,
    deliverOnGreeting: Boolean = false,
    expiresAt: String? = null,
    expectedGreetingId: String? = null,
): CreateFamilyNoteResult = withContext(Dispatchers.IO) {
    val jsonObj = JSONObject()
        .put("author", author)
        .put("content", content)
        .put("deliver_on_greeting", deliverOnGreeting)
        .put("replace_greeting", expectedGreetingId != null)
        .put("expected_greeting_id", expectedGreetingId)
    if (!expiresAt.isNullOrBlank()) {
        jsonObj.put("expires_at", expiresAt)
    }
    val payload = jsonObj.toString().toRequestBody(jsonMediaType)
    val request = Request.Builder()
        .url("$SERVER_BASE_URL/v1/family-notes")
        .post(payload)
        .build()
    try {
        historyClient.newCall(request).execute().use { response ->
            if (response.code == 409) {
                val detail = JSONObject(response.body?.string().orEmpty()).getJSONObject("detail")
                if (detail.isNull("current_note_id")) {
                    return@withContext CreateFamilyNoteResult.GreetingRemoved
                }
                return@withContext CreateFamilyNoteResult.GreetingConflict(
                    detail.getString("current_note_id"), detail.getString("content"),
                )
            }
            if (!response.isSuccessful) {
                Log.w("SsudamHistory", "Create family note failed (HTTP ${response.code})")
                return@withContext CreateFamilyNoteResult.Failed
            }
            val body = response.body?.string().orEmpty()
            val parsed = (if (body.isBlank()) JSONObject() else JSONObject(body)).toFamilyNoteItem()
            CreateFamilyNoteResult.Success(parsed)
        }
    } catch (e: IOException) {
        Log.w("SsudamHistory", "Create family note IO error (${e.javaClass.simpleName})")
        CreateFamilyNoteResult.Failed
    } catch (_: JSONException) {
        Log.w("SsudamHistory", "Create family note returned invalid JSON")
        CreateFamilyNoteResult.Failed
    }
}

internal suspend fun resendFamilyNote(noteId: String, expiresAt: String?): FamilyNoteItem? {
    // A missing field keeps the previous deadline. Explicit JSON null clears it.
    val body = JSONObject().put("expires_at", expiresAt ?: JSONObject.NULL)
    var result: FamilyNoteItem? = null
    val request = Request.Builder()
        .url("$SERVER_BASE_URL/v1/family-notes/$noteId/resend")
        .post(body.toString().toRequestBody(jsonMediaType))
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

internal suspend fun queryMemoryFacts(
    category: String? = null,
    limit: Int = 20,
    offset: Int = 0,
    dateFrom: String? = null,
    dateTo: String? = null,
    query: String? = null,
    bookmarkedOnly: Boolean = false,
): PagedResult<MemoryFactItem>? {
    var result: PagedResult<MemoryFactItem>? = null
    val urlBuilder = "$SERVER_BASE_URL/v1/memory-facts".toHttpUrl().newBuilder()
        .addQueryParameter("limit", limit.toString())
        .addQueryParameter("offset", offset.toString())
    if (!category.isNullOrBlank()) urlBuilder.addQueryParameter("category", category.trim())
    if (!dateFrom.isNullOrBlank()) urlBuilder.addQueryParameter("date_from", dateFrom.trim())
    if (!dateTo.isNullOrBlank()) urlBuilder.addQueryParameter("date_to", dateTo.trim())
    if (!query.isNullOrBlank()) urlBuilder.addQueryParameter("q", query.trim())
    if (bookmarkedOnly) urlBuilder.addQueryParameter("bookmarked_only", "true")
    val request = Request.Builder()
        .url(urlBuilder.build())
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
        val total = json.optInt("total", list.size)
        val hasMore = json.optBoolean("has_more", false)
        result = PagedResult(items = list, total = total, hasMore = hasMore)
    }
    return result
}

internal suspend fun fetchMemoryFacts(): List<MemoryFactItem>? =
    queryMemoryFacts()?.items

internal suspend fun createMemoryFact(
    category: String = "schedule",
    content: String,
    status: String = "예정",
    eventAt: String? = null,
    place: String? = null,
    isBookmarked: Boolean = false,
): MemoryFactItem? {
    var result: MemoryFactItem? = null
    val payloadObj = JSONObject()
        .put("category", category)
        .put("content", content)
        .put("status", status)
        .put("is_bookmarked", isBookmarked)
    if (!eventAt.isNullOrBlank()) payloadObj.put("event_at", eventAt.trim())
    if (!place.isNullOrBlank()) payloadObj.put("place", place.trim())
    val request = Request.Builder()
        .url("$SERVER_BASE_URL/v1/memory-facts")
        .post(payloadObj.toString().toRequestBody(jsonMediaType))
        .build()
    executeJson("Create memory fact", request) { json ->
        result = json.toMemoryFactItem()
    }
    return result
}

internal suspend fun updateMemoryFact(
    factId: String,
    content: String,
    status: String,
    eventAt: String? = null,
    place: String? = null,
): MemoryFactItem? {
    var result: MemoryFactItem? = null
    val payload = JSONObject()
        .put("content", content)
        .put("status", status)
        .put("event_at", eventAt?.trim().orEmpty())
        .put("place", place?.trim().orEmpty())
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

internal suspend fun setMemoryFactBookmarked(
    factId: String,
    isBookmarked: Boolean,
): MemoryFactItem? {
    var result: MemoryFactItem? = null
    val payload = JSONObject()
        .put("is_bookmarked", isBookmarked)
        .toString()
        .toRequestBody(jsonMediaType)
    val request = Request.Builder()
        .url("$SERVER_BASE_URL/v1/memory-facts/$factId")
        .patch(payload)
        .build()
    executeJson("Bookmark memory fact", request) { json ->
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

private fun JSONObject.toRoutineItem(): RoutineItem {
    val daysArray = optJSONArray("weekdays")
    val weekdays = buildList {
        if (daysArray != null) {
            for (index in 0 until daysArray.length()) {
                add(daysArray.optInt(index))
            }
        }
    }
    return RoutineItem(
        routineId = optString("routine_id"),
        title = optString("title"),
        timeOfDay = optString("time_of_day"),
        weekdays = weekdays,
        enabled = optBoolean("enabled", true),
        lastCompletedDate = if (isNull("last_completed_date")) null else optString("last_completed_date").takeIf { it.isNotBlank() },
        completedToday = optBoolean("completed_today", false),
        createdAt = optString("created_at"),
    )
}

internal suspend fun fetchRoutines(): List<RoutineItem>? {
    var result: List<RoutineItem>? = null
    val request = Request.Builder()
        .url("$SERVER_BASE_URL/v1/routines")
        .get()
        .build()
    executeJson("Fetch routines", request) { json ->
        val array = json.optJSONArray("routines")
        val list = mutableListOf<RoutineItem>()
        if (array != null) {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                list.add(item.toRoutineItem())
            }
        }
        result = list
    }
    return result
}

internal suspend fun createRoutine(
    title: String,
    timeOfDay: String,
    weekdays: List<Int>,
): RoutineItem? {
    var result: RoutineItem? = null
    val payload = JSONObject()
        .put("title", title)
        .put("time_of_day", timeOfDay)
        .put("weekdays", JSONArray(weekdays))
        .toString()
        .toRequestBody(jsonMediaType)
    val request = Request.Builder()
        .url("$SERVER_BASE_URL/v1/routines")
        .post(payload)
        .build()
    executeJson("Create routine", request) { json ->
        result = json.toRoutineItem()
    }
    return result
}

internal suspend fun updateRoutine(
    routineId: String,
    title: String? = null,
    timeOfDay: String? = null,
    weekdays: List<Int>? = null,
    enabled: Boolean? = null,
    completedToday: Boolean? = null,
): RoutineItem? {
    var result: RoutineItem? = null
    val payloadObj = JSONObject()
    if (title != null) payloadObj.put("title", title)
    if (timeOfDay != null) payloadObj.put("time_of_day", timeOfDay)
    if (weekdays != null) payloadObj.put("weekdays", JSONArray(weekdays))
    if (enabled != null) payloadObj.put("enabled", enabled)
    if (completedToday != null) payloadObj.put("completed_today", completedToday)
    val request = Request.Builder()
        .url("$SERVER_BASE_URL/v1/routines/$routineId")
        .patch(payloadObj.toString().toRequestBody(jsonMediaType))
        .build()
    executeJson("Update routine", request) { json ->
        result = json.toRoutineItem()
    }
    return result
}

internal suspend fun deleteRoutine(routineId: String): Boolean {
    val request = Request.Builder()
        .url("$SERVER_BASE_URL/v1/routines/$routineId")
        .delete()
        .build()
    return executeJson("Delete routine", request)
}

internal enum class WindowWeatherCondition {
    SUNNY,
    CLOUDY,
    RAIN,
    SNOW,
}

internal enum class WindowTimeOfDay {
    DAY,
    SUNSET,
    NIGHT,
}

internal data class WindowEnvironment(
    val condition: WindowWeatherCondition = WindowWeatherCondition.SUNNY,
    val timeOfDay: WindowTimeOfDay = resolveLocalTimeOfDay(),
    val description: String = "",
    val temperature: Double? = null,
)

internal fun resolveLocalTimeOfDay(
    hour: Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY),
    isDay: Boolean? = null,
): WindowTimeOfDay = when {
    hour in 17..18 -> WindowTimeOfDay.SUNSET
    isDay == false -> WindowTimeOfDay.NIGHT
    hour >= 19 || hour < 6 -> WindowTimeOfDay.NIGHT
    else -> WindowTimeOfDay.DAY
}

internal suspend fun fetchWindowWeather(context: Context): WindowEnvironment? {
    val location = resolveCoarseLocation(context)
    val urlBuilder = "$SERVER_BASE_URL/v1/weather".toHttpUrl().newBuilder()
    if (location != null) {
        urlBuilder.addQueryParameter("lat", location.lat)
        urlBuilder.addQueryParameter("lon", location.lon)
        location.city?.let { urlBuilder.addQueryParameter("city", it) }
    }
    var result: WindowEnvironment? = null
    val request = Request.Builder().url(urlBuilder.build()).get().build()
    executeJson("Fetch window weather", request) { json ->
        if (!json.optBoolean("available", false)) return@executeJson
        val condition = when (json.optString("condition")) {
            "CLOUDY" -> WindowWeatherCondition.CLOUDY
            "RAIN" -> WindowWeatherCondition.RAIN
            "SNOW" -> WindowWeatherCondition.SNOW
            else -> WindowWeatherCondition.SUNNY
        }
        val isDay = if (json.has("is_day")) json.optBoolean("is_day", true) else null
        val temp = if (json.isNull("temperature")) null else json.optDouble("temperature")
        result = WindowEnvironment(
            condition = condition,
            timeOfDay = resolveLocalTimeOfDay(isDay = isDay),
            description = json.optString("description"),
            temperature = temp,
        )
    }
    return result
}

internal data class CalendarDaySummary(
    val date: String,
    val sessionCount: Int,
    val factCount: Int,
    val routineCount: Int,
    val hasBookmarked: Boolean,
    val hasBookmarkedSession: Boolean = false,
    val hasBookmarkedFact: Boolean = false,
)

internal data class RoutineLogItem(
    val routineId: String,
    val title: String,
    val timeOfDay: String,
    val completedDate: String,
    val completedAt: String,
    val source: String,
)

internal data class CalendarDayDetail(
    val date: String,
    val sessions: List<SessionSummaryItem>,
    val facts: List<MemoryFactItem>,
    val routineLogs: List<RoutineLogItem>,
)

internal suspend fun fetchCalendarMonthSummary(month: String): List<CalendarDaySummary>? {
    var result: List<CalendarDaySummary>? = null
    val url = "$SERVER_BASE_URL/v1/calendar".toHttpUrl().newBuilder()
        .addQueryParameter("month", month)
        .build()
    val request = Request.Builder().url(url).get().build()
    executeJson("Fetch calendar month", request) { json ->
        val array = json.optJSONArray("days")
        val list = mutableListOf<CalendarDaySummary>()
        if (array != null) {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val sessionCount = item.optInt("session_count", 0)
                val factCount = item.optInt("fact_count", 0)
                val hasBookmarked = item.optBoolean("has_bookmarked", false)
                list.add(
                    CalendarDaySummary(
                        date = item.optString("date"),
                        sessionCount = sessionCount,
                        factCount = factCount,
                        routineCount = item.optInt("routine_count", 0),
                        hasBookmarked = hasBookmarked,
                        hasBookmarkedSession = if (item.has("has_bookmarked_session")) {
                            item.optBoolean("has_bookmarked_session", false)
                        } else {
                            hasBookmarked && sessionCount > 0
                        },
                        hasBookmarkedFact = if (item.has("has_bookmarked_fact")) {
                            item.optBoolean("has_bookmarked_fact", false)
                        } else {
                            hasBookmarked && factCount > 0
                        },
                    )
                )
            }
        }
        result = list
    }
    return result
}

internal suspend fun fetchCalendarDayDetail(date: String): CalendarDayDetail? {
    var result: CalendarDayDetail? = null
    val url = "$SERVER_BASE_URL/v1/calendar/day".toHttpUrl().newBuilder()
        .addQueryParameter("date", date)
        .build()
    val request = Request.Builder().url(url).get().build()
    executeJson("Fetch calendar day", request) { json ->
        val sessionsArr = json.optJSONArray("sessions")
        val sessions = mutableListOf<SessionSummaryItem>()
        if (sessionsArr != null) {
            for (index in 0 until sessionsArr.length()) {
                val item = sessionsArr.optJSONObject(index) ?: continue
                sessions.add(
                    SessionSummaryItem(
                        sessionId = item.optString("session_id"),
                        startedAt = item.optString("started_at"),
                        endedAt = if (item.isNull("ended_at")) null else item.optString("ended_at"),
                        summary = item.optString("summary"),
                        turnCount = item.optInt("turn_count"),
                        isBookmarked = item.optBoolean("is_bookmarked", false),
                    )
                )
            }
        }
        val factsArr = json.optJSONArray("facts")
        val facts = mutableListOf<MemoryFactItem>()
        if (factsArr != null) {
            for (index in 0 until factsArr.length()) {
                val item = factsArr.optJSONObject(index) ?: continue
                facts.add(item.toMemoryFactItem())
            }
        }
        val logsArr = json.optJSONArray("routine_logs")
        val logs = mutableListOf<RoutineLogItem>()
        if (logsArr != null) {
            for (index in 0 until logsArr.length()) {
                val item = logsArr.optJSONObject(index) ?: continue
                logs.add(
                    RoutineLogItem(
                        routineId = item.optString("routine_id"),
                        title = item.optString("title"),
                        timeOfDay = item.optString("time_of_day"),
                        completedDate = item.optString("completed_date"),
                        completedAt = item.optString("completed_at"),
                        source = item.optString("source"),
                    )
                )
            }
        }
        result = CalendarDayDetail(
            date = json.optString("date", date),
            sessions = sessions,
            facts = facts,
            routineLogs = logs,
        )
    }
    return result
}
