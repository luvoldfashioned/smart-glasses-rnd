package com.example.smartglassescompanion

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import java.util.Calendar
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.activity.compose.BackHandler
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

private enum class CaregiverTab(val label: String) {
    NOTES("메모"),
    FACTS("안부·일정"),
    HISTORY("지난 이야기"),
}

private val AUTHOR_PRESETS = listOf("보호자")
private val FACT_FILTER_OPTIONS = listOf(
    null to "전체",
    "meal" to "식사",
    "medication" to "복약",
    "schedule" to "일정",
    "preference" to "선호",
)
private val FACT_STATUS_OPTIONS = listOf("완료", "예정", "미확인")
private val ROUTINE_WEEKDAY_LABELS = listOf("월", "화", "수", "목", "금", "토", "일")
private val ROUTINE_TIME_OPTIONS = listOf("아침", "점심", "저녁", "언제나")
private const val CAREGIVER_PREFS_NAME = "ssudam_caregiver"
private const val KEY_CUSTOM_AUTHORS = "custom_authors"

@Composable
internal fun CaregiverDashboardScreen(onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(initialPage = 0) { CaregiverTab.entries.size }
    val selectedTab = CaregiverTab.entries[pagerState.currentPage]
    var isHistoryDetailOpen by remember { mutableStateOf(false) }
    var isCalendarOpen by remember { mutableStateOf(false) }
    var notesRefreshTick by remember { mutableIntStateOf(0) }
    var factsRefreshTick by remember { mutableIntStateOf(0) }
    var historyRefreshTick by remember { mutableIntStateOf(0) }
    var notesStatusFilter by remember { mutableStateOf(FamilyNoteStatusFilter.ALL) }
    var factsCategory by remember { mutableStateOf<String?>(null) }
    var factsPeriod by remember { mutableStateOf(HistoryPeriodFilter.ALL) }
    var factsBookmarkedOnly by remember { mutableStateOf(false) }
    var factsSearchInput by remember { mutableStateOf("") }
    var factsAppliedQuery by remember { mutableStateOf("") }
    var historyPeriod by remember { mutableStateOf(HistoryPeriodFilter.ALL) }
    var historyBookmarkedOnly by remember { mutableStateOf(false) }
    var historySearchInput by remember { mutableStateOf("") }
    var historyAppliedQuery by remember { mutableStateOf("") }

    if (isCalendarOpen) {
        CaregiverCalendarScreen(onClose = { isCalendarOpen = false })
        return
    }

    BackHandler {
        onClose()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SsudamAvatarBadge(size = 32.dp)
                Text(
                    text = "보호자 관리",
                    fontSize = 23.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = SsudamColors.SagePrimary,
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HistoryPillButton(
                    label = "달력",
                    containerColor = SsudamColors.SageTint,
                    contentColor = SsudamColors.SagePrimary,
                    onClick = { isCalendarOpen = true },
                )
                HistoryPillButton(
                    label = "새로고침",
                    containerColor = SsudamColors.CardSurface,
                    contentColor = SsudamColors.TextPrimary,
                    elevated = true,
                    onClick = {
                        when (selectedTab) {
                            CaregiverTab.NOTES -> notesRefreshTick += 1
                            CaregiverTab.FACTS -> factsRefreshTick += 1
                            CaregiverTab.HISTORY -> historyRefreshTick += 1
                        }
                    },
                )
                HistoryPillButton(
                    label = "닫기",
                    containerColor = SsudamColors.SagePrimary,
                    contentColor = Color.White,
                    onClick = onClose,
                )
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(50),
            color = SsudamColors.WallWarm,
            border = BorderStroke(1.dp, Color(0xFFE8E3D8)),
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(4.dp),
            ) {
                val tabWidth = maxWidth / CaregiverTab.entries.size
                val pageFraction = (pagerState.currentPage + pagerState.currentPageOffsetFraction)
                    .coerceIn(0f, (CaregiverTab.entries.size - 1).toFloat())
                val indicatorOffset = tabWidth * pageFraction
                Surface(
                    modifier = Modifier
                        .offset(x = indicatorOffset)
                        .width(tabWidth)
                        .height(38.dp),
                    shape = RoundedCornerShape(50),
                    color = SsudamColors.CardSurface,
                    border = BorderStroke(1.dp, Color(0xFFE6E2D8)),
                ) {}
                Row(modifier = Modifier.fillMaxWidth()) {
                    CaregiverTab.entries.forEach { tab ->
                        val selected = tab == selectedTab
                        val tabText by animateColorAsState(
                            targetValue = if (selected) SsudamColors.SagePrimary else SsudamColors.TextSecondary,
                            animationSpec = tween(180),
                            label = "tabText",
                        )
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(38.dp)
                                .clip(RoundedCornerShape(50))
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) {
                                    scope.launch {
                                        pagerState.animateScrollToPage(
                                            page = tab.ordinal,
                                            animationSpec = spring(
                                                dampingRatio = Spring.DampingRatioNoBouncy,
                                                stiffness = Spring.StiffnessMediumLow,
                                            ),
                                        )
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = tab.label,
                                fontSize = 14.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = tabText,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
        }

        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            userScrollEnabled = !isHistoryDetailOpen,
            pageSpacing = 16.dp,
        ) { page ->
            when (CaregiverTab.entries[page]) {
                CaregiverTab.NOTES -> FamilyNotesTab(
                    refreshTick = notesRefreshTick,
                    selectedStatus = notesStatusFilter,
                    onSelectedStatusChange = { notesStatusFilter = it },
                )
                CaregiverTab.FACTS -> MemoryFactsTab(
                    refreshTick = factsRefreshTick,
                    selectedCategory = factsCategory,
                    onSelectedCategoryChange = { factsCategory = it },
                    selectedPeriod = factsPeriod,
                    onSelectedPeriodChange = { factsPeriod = it },
                    bookmarkedOnly = factsBookmarkedOnly,
                    onBookmarkedOnlyChange = { factsBookmarkedOnly = it },
                    searchInput = factsSearchInput,
                    onSearchInputChange = { factsSearchInput = it },
                    appliedQuery = factsAppliedQuery,
                    onAppliedQueryChange = { factsAppliedQuery = it },
                )
                CaregiverTab.HISTORY -> SessionHistoryScreen(
                    onClose = onClose,
                    embedded = true,
                    refreshTick = historyRefreshTick,
                    onDetailOpenChange = { isHistoryDetailOpen = it },
                    selectedPeriod = historyPeriod,
                    onSelectedPeriodChange = { historyPeriod = it },
                    bookmarkedOnly = historyBookmarkedOnly,
                    onBookmarkedOnlyChange = { historyBookmarkedOnly = it },
                    searchInput = historySearchInput,
                    onSearchInputChange = { historySearchInput = it },
                    appliedQuery = historyAppliedQuery,
                    onAppliedQueryChange = { historyAppliedQuery = it },
                )
            }
        }
    }
}

private fun pickDeadline(context: Context, onSelected: (NoteDeadline) -> Unit) {
    val time = Calendar.getInstance(java.util.TimeZone.getTimeZone("Asia/Seoul"))
    time.add(Calendar.HOUR_OF_DAY, 1)
    DatePickerDialog(
        context,
        { _, year, month, day ->
            TimePickerDialog(
                context,
                { _, hour, minute ->
                    time.clear()
                    time.set(year, month, day, hour, minute)
                    if (time.timeInMillis <= System.currentTimeMillis()) {
                        android.widget.Toast.makeText(
                            context, "현재보다 늦은 시각을 선택해 주세요.", android.widget.Toast.LENGTH_SHORT,
                        ).show()
                    } else {
                        onSelected(NoteDeadline(FamilyNoteExpiryOption.CUSTOM, time.timeInMillis))
                    }
                },
                time.get(Calendar.HOUR_OF_DAY), time.get(Calendar.MINUTE), true,
            ).apply { setTitle("전달 기한 (한국 시간)") }.show()
        },
        time.get(Calendar.YEAR), time.get(Calendar.MONTH), time.get(Calendar.DAY_OF_MONTH),
    ).show()
}

@Composable
private fun DeadlineSelector(selected: NoteDeadline?, onSelect: (NoteDeadline) -> Unit) {
    val context = LocalContext.current
    Column {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FamilyNoteExpiryOption.entries.forEach { option ->
                val active = selected?.option == option
                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (active) SsudamColors.SageTint else Color.Transparent,
                    border = BorderStroke(1.dp, if (active) SsudamColors.SagePrimary else SsudamColors.CardBorder),
                    modifier = Modifier.clip(RoundedCornerShape(50)).clickable {
                        if (option == FamilyNoteExpiryOption.CUSTOM) pickDeadline(context, onSelect)
                        else onSelect(NoteDeadline(option))
                    },
                ) {
                    Text(
                        text = option.label,
                        fontSize = 13.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        color = if (active) SsudamColors.SagePrimary else SsudamColors.TextSecondary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }
            }
        }
        if (selected?.option == FamilyNoteExpiryOption.CUSTOM) {
            val label = selected.iso()?.take(16)?.replace('T', ' ')
            Text("한국 시간 ${label}까지", fontSize = 13.sp, color = SsudamColors.TextSecondary)
        }
    }
}

private data class GreetingReplacement(
    val author: String,
    val content: String,
    val expiresAt: String?,
    val previous: CreateFamilyNoteResult.GreetingConflict,
    val changed: Boolean,
)

@Composable
private fun FamilyNotesTab(
    refreshTick: Int,
    selectedStatus: FamilyNoteStatusFilter,
    onSelectedStatusChange: (FamilyNoteStatusFilter) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val prefs = remember(context) {
        context.getSharedPreferences(CAREGIVER_PREFS_NAME, Context.MODE_PRIVATE)
    }
    var customAuthors by remember { mutableStateOf(loadCustomAuthors(prefs)) }
    var showAddAuthorDialog by remember { mutableStateOf(false) }
    var newAuthorInput by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf<List<FamilyNoteItem>?>(null) }
    var notesTotal by remember { mutableStateOf(0) }
    var notesHasMore by remember { mutableStateOf(false) }
    var isLoadingMore by remember { mutableStateOf(false) }
    var loadSeq by remember { mutableIntStateOf(0) }
    var isReorderMode by remember { mutableStateOf(false) }
    var isSavingOrder by remember { mutableStateOf(false) }
    var reorderDraft by remember { mutableStateOf<List<FamilyNoteItem>>(emptyList()) }
    var reorderVersion by remember { mutableStateOf("") }
    var originalGreetingId by remember { mutableStateOf<String?>(null) }
    var confirmDemoteGreeting by remember { mutableStateOf(false) }
    var selectedAuthor by remember { mutableStateOf(AUTHOR_PRESETS.first()) }
    var contentInput by remember { mutableStateOf("") }
    var deliverOnGreeting by remember { mutableStateOf(false) }
    var selectedExpiry by remember { mutableStateOf(NoteDeadline()) }
    var pendingReplaceNote by remember { mutableStateOf<GreetingReplacement?>(null) }
    var showDeliveryHelpDialog by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(false) }
    var isSubmitting by remember { mutableStateOf(false) }
    var busyNoteId by remember { mutableStateOf<String?>(null) }
    var resendTarget by remember { mutableStateOf<FamilyNoteItem?>(null) }
    var confirmDeleteNote by remember { mutableStateOf<FamilyNoteItem?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    fun loadNotes(append: Boolean = false) {
        val seq = ++loadSeq
        val requestStatus = selectedStatus
        val offset = if (append) notes.orEmpty().size else 0
        if (append) {
            isLoadingMore = true
        } else {
            isLoading = true
            isLoadingMore = false
        }
        errorMessage = null
        scope.launch {
            val loaded = queryFamilyNotes(
                status = requestStatus.queryValue,
                limit = 20,
                offset = offset,
            )
            if (seq != loadSeq) return@launch
            if (loaded == null) {
                errorMessage = "메모를 불러오지 못했어요"
            } else {
                notes = if (append) {
                    (notes.orEmpty() + loaded.items).distinctBy { it.noteId }
                } else {
                    loaded.items
                }
                notesTotal = loaded.total
                notesHasMore = loaded.hasMore
            }
            isLoading = false
            isLoadingMore = false
        }
    }

    fun enterReorderMode() {
        scope.launch {
            isLoading = true
            errorMessage = null
            val page = queryFamilyNotes(status = "pending", limit = 100, offset = 0)
            if (page == null) {
                errorMessage = "대기 메모를 불러오지 못했어요"
            } else {
                reorderDraft = page.items
                reorderVersion = page.queueVersion
                originalGreetingId = page.items.firstOrNull { it.deliverOnGreeting }?.noteId
                isReorderMode = true
            }
            isLoading = false
        }
    }

    fun saveOrder(nextGreetingId: String?) {
        if (isSavingOrder) return
        scope.launch {
            isSavingOrder = true
            errorMessage = null
            when (
                reorderFamilyNotes(
                    orderedIds = reorderDraft.map { it.noteId },
                    greetingNoteId = nextGreetingId,
                    version = reorderVersion,
                )
            ) {
                is ReorderNotesResult.Success -> {
                    isReorderMode = false
                    confirmDemoteGreeting = false
                    loadNotes(append = false)
                }
                ReorderNotesResult.Conflict -> {
                    isReorderMode = false
                    confirmDemoteGreeting = false
                    errorMessage = "대기 목록이 변경되어 새로고침했어요. 다시 순서를 바꿔 주세요."
                    loadNotes(append = false)
                }
                ReorderNotesResult.Failed -> {
                    confirmDemoteGreeting = false
                    errorMessage = "순서를 저장하지 못했어요"
                }
            }
            isSavingOrder = false
        }
    }

    fun submitNote(
        author: String, text: String, greeting: Boolean, expiry: String?,
        previousId: String? = null,
    ) {
        if (isSubmitting) return
        isSubmitting = true
        errorMessage = null
        scope.launch {
            val result = createFamilyNote(author, text, greeting, expiry, previousId)
            pendingReplaceNote = null
            when (result) {
                is CreateFamilyNoteResult.Success -> {
                    contentInput = ""
                    deliverOnGreeting = false
                    selectedExpiry = NoteDeadline()
                    loadNotes()
                }
                is CreateFamilyNoteResult.GreetingConflict -> {
                    pendingReplaceNote = GreetingReplacement(
                        author, text, expiry, result, changed = previousId != null,
                    )
                }
                CreateFamilyNoteResult.GreetingRemoved ->
                    errorMessage = "기존 첫인사 지정이 해제됐어요. 다시 등록해 주세요."
                CreateFamilyNoteResult.Failed ->
                    errorMessage = "등록하지 못했어요. 전달 기한과 연결 상태를 확인해 주세요."
            }
            isSubmitting = false
        }
    }


    LaunchedEffect(refreshTick, selectedStatus) {
        loadNotes(append = false)
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = SsudamColors.CardSurface,
            border = BorderStroke(1.dp, Color(0xFFE6E2D8)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val allAuthors = AUTHOR_PRESETS + customAuthors.filterNot { it in AUTHOR_PRESETS }
                    allAuthors.forEach { author ->
                        val active = author == selectedAuthor
                        val isCustom = author !in AUTHOR_PRESETS
                        val chipBg by animateColorAsState(
                            targetValue = if (active) SsudamColors.SagePrimary else SsudamColors.WallWarm,
                            animationSpec = tween(160),
                            label = "authorBg",
                        )
                        val chipText by animateColorAsState(
                            targetValue = if (active) Color.White else SsudamColors.TextSecondary,
                            animationSpec = tween(160),
                            label = "authorText",
                        )
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = chipBg,
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .clickable { selectedAuthor = author },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = author,
                                    fontSize = 13.sp,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                    color = chipText,
                                )
                                if (active && isCustom) {
                                    Text(
                                        text = "×",
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White.copy(alpha = 0.85f),
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(50))
                                            .clickable {
                                                val updated = customAuthors.filterNot { it == author }
                                                customAuthors = updated
                                                saveCustomAuthors(prefs, updated)
                                                selectedAuthor = AUTHOR_PRESETS.first()
                                            }
                                            .padding(horizontal = 2.dp),
                                    )
                                }
                            }
                        }
                    }
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = SsudamColors.SageTint,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .clickable {
                                newAuthorInput = ""
                                showAddAuthorDialog = true
                            },
                    ) {
                        Text(
                            text = "+ 추가",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = SsudamColors.SagePrimary,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }
                AnimatedVisibility(visible = customAuthors.isEmpty()) {
                    Text(
                        text = "'+ 추가'로 가족·담당자 이름을 등록해 둘 수 있어요",
                        fontSize = 12.sp,
                        color = SsudamColors.TextSecondary.copy(alpha = 0.78f),
                    )
                }
                OutlinedTextField(
                    value = contentInput,
                    onValueChange = { contentInput = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = {
                        Text(
                            text = "예: 오늘 오후 3시에 전화드릴게요",
                            fontSize = 15.sp,
                            color = SsudamColors.TextSecondary.copy(alpha = 0.45f),
                        )
                    },
                    maxLines = 3,
                    shape = RoundedCornerShape(16.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = SsudamColors.SagePrimary,
                        unfocusedBorderColor = SsudamColors.CardBorder,
                        focusedTextColor = SsudamColors.TextPrimary,
                        unfocusedTextColor = SsudamColors.TextPrimary,
                    ),
                )
                DeadlineSelector(selectedExpiry) { selectedExpiry = it }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = if (deliverOnGreeting) Color(0xFFFBECE8) else SsudamColors.WallWarm,
                            border = BorderStroke(
                                1.dp,
                                if (deliverOnGreeting) SsudamColors.Terracotta.copy(alpha = 0.5f) else Color(0xFFE6E2D8),
                            ),
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .clickable { deliverOnGreeting = !deliverOnGreeting },
                        ) {
                            Text(
                                text = if (deliverOnGreeting) "첫인사에 전하기" else "대화 중 자연스럽게",
                                fontSize = 12.sp,
                                fontWeight = if (deliverOnGreeting) FontWeight.Bold else FontWeight.Medium,
                                color = if (deliverOnGreeting) SsudamColors.Terracotta else SsudamColors.TextSecondary,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            )
                        }
                        Text(
                            text = "ⓘ 전달 안내",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = SsudamColors.TextSecondary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { showDeliveryHelpDialog = true }
                                .padding(horizontal = 6.dp, vertical = 6.dp),
                        )
                    }
                    HistoryPillButton(
                        label = if (isSubmitting) "등록 중..." else "메모 남기기",
                        containerColor = SsudamColors.SagePrimary,
                        contentColor = Color.White,
                        enabled = !isSubmitting && contentInput.isNotBlank(),
                        onClick = {
                            val trimmed = contentInput.trim()
                            if (trimmed.isEmpty()) return@HistoryPillButton
                            val expiresAtIso = selectedExpiry.iso()
                            submitNote(selectedAuthor, trimmed, deliverOnGreeting, expiresAtIso)
                        },
                    )
                }
            }
        }

        errorMessage?.let { message ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                color = Color(0xFFFBECE8),
            ) {
                Text(
                    text = message,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = SsudamColors.Terracotta,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        }

    Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (isReorderMode) {
                    Text(
                        text = "전달 순서 편집 중 (${reorderDraft.size}건)",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = SsudamColors.SagePrimary,
                    )
                } else {
                    FamilyNoteStatusFilter.entries.forEach { filter ->
                        val active = filter == selectedStatus
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = if (active) SsudamColors.SagePrimary else SsudamColors.WallWarm,
                            border = if (active) null else BorderStroke(1.dp, Color(0xFFE6E2D8)),
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .clickable { onSelectedStatusChange(filter) },
                        ) {
                            Text(
                                text = filter.label,
                                fontSize = 13.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                color = if (active) Color.White else SsudamColors.TextSecondary,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                            )
                        }
                    }
                }
            }
            if (isReorderMode) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "취소",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = SsudamColors.TextSecondary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(enabled = !isSavingOrder) { isReorderMode = false }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                    )
                    Text(
                        text = if (isSavingOrder) "저장 중..." else "저장",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = SsudamColors.SagePrimary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(enabled = !isSavingOrder && reorderDraft.isNotEmpty()) {
                                val headId = reorderDraft.firstOrNull()?.noteId
                                if (originalGreetingId != null && headId != originalGreetingId) {
                                    confirmDemoteGreeting = true
                                } else {
                                    saveOrder(originalGreetingId)
                                }
                            }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                    )
                }
            } else if (selectedStatus == FamilyNoteStatusFilter.ALL || selectedStatus == FamilyNoteStatusFilter.PENDING) {
                Text(
                    text = "순서 변경",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = SsudamColors.SagePrimary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(enabled = !isLoading) { enterReorderMode() }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }
        }

        if (isReorderMode) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(reorderDraft.size, key = { reorderDraft[it].noteId }) { idx ->
                    val item = reorderDraft[idx]
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(18.dp),
                        color = SsudamColors.CardSurface,
                        border = BorderStroke(1.dp, Color(0xFFE6E2D8)),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "${idx + 1}. ${item.author}",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = SsudamColors.TextPrimary,
                                    )
                                    if (item.noteId == originalGreetingId) {
                                        Text(
                                            text = if (idx == 0) "첫인사 유지" else "해제 예정",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = SsudamColors.Terracotta,
                                        )
                                    }
                                }
                                Text(
                                    text = item.content,
                                    fontSize = 15.sp,
                                    maxLines = 2,
                                    color = SsudamColors.TextPrimary,
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = "↑",
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (idx > 0) SsudamColors.SagePrimary else SsudamColors.TextSecondary.copy(alpha = 0.3f),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable(enabled = idx > 0 && !isSavingOrder) {
                                            val next = reorderDraft.toMutableList()
                                            val tmp = next[idx - 1]
                                            next[idx - 1] = next[idx]
                                            next[idx] = tmp
                                            reorderDraft = next
                                        }
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                )
                                Text(
                                    text = "↓",
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (idx < reorderDraft.lastIndex) SsudamColors.SagePrimary else SsudamColors.TextSecondary.copy(alpha = 0.3f),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable(enabled = idx < reorderDraft.lastIndex && !isSavingOrder) {
                                            val next = reorderDraft.toMutableList()
                                            val tmp = next[idx + 1]
                                            next[idx + 1] = next[idx]
                                            next[idx] = tmp
                                            reorderDraft = next
                                        }
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                )
                            }
                        }
                    }
                }
            }
        } else when {
            isLoading && notes == null -> {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    color = SsudamColors.CardSurface,
                    border = BorderStroke(1.dp, Color(0xFFE6E2D8)),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        SsudamAvatarBadge(size = 48.dp)
                        Text(
                            text = "메모를 불러오고 있어요...",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium,
                            color = SsudamColors.TextSecondary,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
            notes?.isEmpty() == true -> {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    color = SsudamColors.CardSurface,
                    border = BorderStroke(1.dp, Color(0xFFE6E2D8)),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        SsudamAvatarBadge(size = 48.dp)
                        Text(
                            text = if (selectedStatus == FamilyNoteStatusFilter.ALL) {
                                "아직 남긴 메모가 없어요\n다음 대화에서 전해 드릴 소식을 적어 주세요"
                            } else {
                                "선택한 상태의 메모가 없어요"
                            },
                            fontSize = 16.sp,
                            lineHeight = 24.sp,
                            fontWeight = FontWeight.Medium,
                            color = SsudamColors.TextSecondary,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
            else -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(notes.orEmpty(), key = { it.noteId }) { item ->
                        val pending = item.status == "pending"
                        Surface(
                            modifier = Modifier
                                .animateItem()
                                .fillMaxWidth(),
                            shape = RoundedCornerShape(20.dp),
                            color = SsudamColors.CardSurface,
                            border = BorderStroke(1.dp, Color(0xFFE6E2D8)),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 18.dp, vertical = 16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = item.author,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = SsudamColors.TextPrimary,
                                        )
                                        Text(
                                            text = "·",
                                            fontSize = 13.sp,
                                            color = Color(0xFFB8B3A8),
                                        )
                                        Text(
                                            text = formatSessionTime(item.createdAt),
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = SsudamColors.TextSecondary,
                                        )
                                        if (item.deliverOnGreeting && item.status == "pending") {
                                            Surface(
                                                shape = RoundedCornerShape(50),
                                                color = Color(0xFFFBECE8),
                                            ) {
                                                Text(
                                                    text = "첫인사",
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = SsudamColors.Terracotta,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                                )
                                            }
                                        }
                                    }
                                    val isExpired = item.status == "expired"
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(6.dp)
                                                .clip(CircleShape)
                                                .background(
                                                    when {
                                                        isExpired -> SsudamColors.StatusDisconnected
                                                        pending -> SsudamColors.StatusPending
                                                        else -> SsudamColors.StatusConnected
                                                    }
                                                ),
                                        )
                                        Text(
                                            text = when {
                                                isExpired -> "만료됨"
                                                pending -> "전달 대기"
                                                else -> "전달 완료"
                                            },
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = when {
                                                isExpired -> SsudamColors.TextSecondary
                                                pending -> Color(0xFF9A6A10)
                                                else -> SsudamColors.SagePrimary
                                            },
                                        )
                                    }
                                }
                                Text(
                                    text = item.content,
                                    fontSize = 16.sp,
                                    lineHeight = 24.sp,
                                    color = SsudamColors.TextPrimary,
                                )
                                HorizontalDivider(thickness = 1.dp, color = Color(0xFFF1EEE6))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (!pending) {
                                        Text(
                                            text = "다시 전달",
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (busyNoteId == null) SsudamColors.SagePrimary else SsudamColors.TextSecondary.copy(alpha = 0.5f),
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(10.dp))
                                                .clickable(enabled = busyNoteId == null) {
                                                    resendTarget = item
                                                }
                                                .padding(horizontal = 10.dp, vertical = 6.dp),
                                        )
                                    }
                                    Text(
                                        text = "삭제",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (busyNoteId == null) SsudamColors.TextSecondary else SsudamColors.TextSecondary.copy(alpha = 0.5f),
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(10.dp))
                                            .clickable(enabled = busyNoteId == null) {
                                                confirmDeleteNote = item
                                            }
                                            .padding(horizontal = 10.dp, vertical = 6.dp),
                                    )
                                }
                            }
                        }
                    }
                    if (notesHasMore) {
                        item(key = "notes_load_more") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 4.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                HistoryPillButton(
                                    label = if (isLoadingMore) "불러오는 중..." else "더 보기 (${notes.orEmpty().size}/$notesTotal)",
                                    containerColor = SsudamColors.CardSurface,
                                    contentColor = SsudamColors.SagePrimary,
                                    elevated = true,
                                    enabled = !isLoadingMore,
                                    onClick = { loadNotes(append = true) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmDemoteGreeting) {
        AlertDialog(
            onDismissRequest = { if (!isSavingOrder) confirmDemoteGreeting = false },
            containerColor = SsudamColors.PaperBg,
            titleContentColor = SsudamColors.TextPrimary,
            textContentColor = SsudamColors.TextSecondary,
            title = { Text("첫인사 설정을 해제하고 순서를 바꿀까요?", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "첫인사 소식이 맨 아래로 내려가면 첫인사 지정이 해제되고, 새 맨 위 소식은 대화 중 자연스럽게 전해집니다.",
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !isSavingOrder,
                    onClick = { saveOrder(null) },
                ) {
                    Text("해제하고 저장", color = SsudamColors.Terracotta, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isSavingOrder,
                    onClick = { confirmDemoteGreeting = false },
                ) {
                    Text("취소", color = SsudamColors.TextSecondary)
                }
            },
        )
    }

    resendTarget?.let { target ->
        var deadline by remember(target.noteId) { mutableStateOf<NoteDeadline?>(null) }
        AlertDialog(
            onDismissRequest = { resendTarget = null },
            containerColor = SsudamColors.PaperBg,
            title = { Text("다시 전할 기한을 선택해 주세요") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(target.content, maxLines = 3)
                    Text("새 기한으로 대기 목록 맨 뒤에 추가해요. 첫인사로 지정되지는 않아요.")
                    DeadlineSelector(deadline) { deadline = it }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = deadline != null && busyNoteId == null,
                    onClick = {
                        val expiry = (deadline ?: return@TextButton).iso()
                        resendTarget = null
                        busyNoteId = target.noteId
                        errorMessage = null
                        scope.launch {
                            if (resendFamilyNote(target.noteId, expiry) == null) {
                                errorMessage = "다시 전달하지 못했어요. 기한과 연결 상태를 확인해 주세요."
                            } else {
                                loadNotes()
                            }
                            busyNoteId = null
                        }
                    },
                ) { Text("다시 전달") }
            },
            dismissButton = {
                TextButton(onClick = { resendTarget = null }) { Text("취소") }
            },
        )
    }

    val replaceTarget = pendingReplaceNote
    if (replaceTarget != null) {
        AlertDialog(
            onDismissRequest = { if (!isSubmitting) pendingReplaceNote = null },
            containerColor = SsudamColors.PaperBg,
            titleContentColor = SsudamColors.TextPrimary,
            textContentColor = SsudamColors.TextSecondary,
            title = {
                Text(
                    text = if (replaceTarget.changed) "첫인사 소식이 바뀌었어요" else "첫인사 소식을 바꿀까요?",
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Text(
                    text = "현재 첫인사 소식\n“${replaceTarget.previous.content}”\n\n교체하면 이 소식은 대기 목록에 남고 새 소식이 첫인사로 지정돼요.",
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !isSubmitting,
                    onClick = {
                        submitNote(
                            replaceTarget.author, replaceTarget.content, true,
                            replaceTarget.expiresAt, replaceTarget.previous.currentId,
                        )
                    },
                ) {
                    Text(
                        text = if (replaceTarget.changed) "새 소식으로 교체" else "교체하기",
                        color = SsudamColors.Terracotta,
                        fontWeight = FontWeight.Bold,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isSubmitting,
                    onClick = { pendingReplaceNote = null },
                ) {
                    Text(
                        text = "취소",
                        color = SsudamColors.TextSecondary,
                    )
                }
            },
        )
    }

    if (showDeliveryHelpDialog) {
        AlertDialog(
            onDismissRequest = { showDeliveryHelpDialog = false },
            containerColor = SsudamColors.PaperBg,
            titleContentColor = SsudamColors.TextPrimary,
            textContentColor = SsudamColors.TextSecondary,
            title = {
                Text(
                    text = "가족 메모 전달 안내",
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "• 위에 있는 소식부터 대화에 준비해요. 첫인사로 지정한 한 건 외에는 대화 흐름에 따라 순서가 바뀌거나 다음 대화로 미뤄질 수 있어요.",
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                    )
                    Text(
                        text = "• 기한이 지나면 새 대화에 넣지 않고 '만료됨'으로 남깁니다.",
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                    )
                    Text(
                        text = "• 첫인사 직후 응답이 없거나 자막이 비어 있으면 전달 완료로 처리하지 않고 기한 내 대기 상태를 유지합니다.",
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showDeliveryHelpDialog = false }) {
                    Text(
                        text = "확인",
                        color = SsudamColors.SagePrimary,
                        fontWeight = FontWeight.Bold,
                    )
                }
            },
        )
    }

    val targetDelete = confirmDeleteNote
    if (targetDelete != null) {
        AlertDialog(
            onDismissRequest = { if (busyNoteId == null) confirmDeleteNote = null },
            containerColor = SsudamColors.PaperBg,
            titleContentColor = SsudamColors.TextPrimary,
            textContentColor = SsudamColors.TextSecondary,
            title = {
                Text(
                    text = "이 메모를 지울까요?",
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Text(
                    text = "\"${targetDelete.content}\" 메모가 목록에서 삭제됩니다.",
                    fontSize = 15.sp,
                    lineHeight = 22.sp,
                )
            },
            confirmButton = {
                TextButton(
                    enabled = busyNoteId == null,
                    onClick = {
                        scope.launch {
                            busyNoteId = targetDelete.noteId
                            errorMessage = null
                            if (deleteFamilyNote(targetDelete.noteId)) {
                                confirmDeleteNote = null
                                loadNotes()
                            } else {
                                confirmDeleteNote = null
                                errorMessage = "메모를 지우지 못했어요"
                            }
                            busyNoteId = null
                        }
                    },
                ) {
                    Text(
                        text = "지우기",
                        fontWeight = FontWeight.Bold,
                        color = SsudamColors.Terracotta,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    enabled = busyNoteId == null,
                    onClick = { confirmDeleteNote = null },
                ) {
                    Text(
                        text = "취소",
                        color = SsudamColors.TextSecondary,
                    )
                }
            },
        )
    }

    if (showAddAuthorDialog) {
        AlertDialog(
            onDismissRequest = { showAddAuthorDialog = false },
            containerColor = SsudamColors.PaperBg,
            titleContentColor = SsudamColors.TextPrimary,
            textContentColor = SsudamColors.TextSecondary,
            title = {
                Text(
                    text = "작성자 추가",
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                OutlinedTextField(
                    value = newAuthorInput,
                    onValueChange = { newAuthorInput = it.replace("\n", "").take(12) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = {
                        Text(
                            text = "예: 민지, 큰딸, 요양보호사",
                            fontSize = 15.sp,
                            color = SsudamColors.TextSecondary.copy(alpha = 0.45f),
                        )
                    },
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = SsudamColors.SagePrimary,
                        unfocusedBorderColor = SsudamColors.CardBorder,
                        focusedTextColor = SsudamColors.TextPrimary,
                        unfocusedTextColor = SsudamColors.TextPrimary,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = newAuthorInput.trim().isNotEmpty(),
                    onClick = {
                        val name = newAuthorInput.trim()
                        if (name !in AUTHOR_PRESETS && name !in customAuthors) {
                            val updated = customAuthors + name
                            customAuthors = updated
                            saveCustomAuthors(prefs, updated)
                        }
                        selectedAuthor = name
                        showAddAuthorDialog = false
                    },
                ) {
                    Text(
                        text = "추가",
                        fontWeight = FontWeight.Bold,
                        color = SsudamColors.SagePrimary,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddAuthorDialog = false }) {
                    Text(
                        text = "취소",
                        color = SsudamColors.TextSecondary,
                    )
                }
            },
        )
    }
}

private fun loadCustomAuthors(prefs: SharedPreferences): List<String> =
    prefs.getString(KEY_CUSTOM_AUTHORS, "")
        .orEmpty()
        .split("\n")
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()

private fun saveCustomAuthors(prefs: SharedPreferences, authors: List<String>) {
    prefs.edit().putString(KEY_CUSTOM_AUTHORS, authors.joinToString("\n")).apply()
}

internal fun factCategoryLabel(category: String): String = when (category) {
    "meal" -> "식사"
    "medication" -> "복약"
    "schedule" -> "일정"
    "preference" -> "선호"
    else -> category
}

private val EVENT_AT_INPUT_REGEX = Regex("^\\d{4}-\\d{2}-\\d{2}(?:[ T]\\d{2}:\\d{2})?$")

private data class EventUrgencyBadge(
    val label: String,
    val containerColor: Color,
    val textColor: Color,
)

private fun resolveEventUrgencyBadge(eventAt: String?, status: String): EventUrgencyBadge? {
    if (status != "예정" || eventAt.isNullOrBlank()) return null
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
    val targetDate = runCatching { LocalDate.parse(eventAt.take(10)) }.getOrNull() ?: return null
    val days = ChronoUnit.DAYS.between(LocalDate.now(), targetDate)
    return when {
        days < 0L -> EventUrgencyBadge("일정 지남", Color(0xFFFBECE8), SsudamColors.Terracotta)
        days == 0L -> EventUrgencyBadge("오늘", Color(0xFFFBECE8), SsudamColors.Terracotta)
        days == 1L -> EventUrgencyBadge("내일", Color(0xFFFFF4DF), Color(0xFF9A6A10))
        days <= 7L -> EventUrgencyBadge("D-$days", SsudamColors.SageTint, SsudamColors.SagePrimary)
        else -> EventUrgencyBadge("D-$days", SsudamColors.WallWarm, SsudamColors.TextSecondary)
    }
}

internal fun formatFactEventAt(eventAt: String): String {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val normalized = eventAt.trim().replace(" ", "T")
        val formatted = if (normalized.length > 10) {
            runCatching {
                LocalDateTime.parse(normalized)
                    .format(DateTimeFormatter.ofPattern("M월 d일 (E) a h:mm", Locale.KOREAN))
            }.getOrNull()
        } else {
            runCatching {
                LocalDate.parse(normalized)
                    .format(DateTimeFormatter.ofPattern("M월 d일 (E)", Locale.KOREAN)) + " · 시간 미정"
            }.getOrNull()
        }
        if (formatted != null) return formatted
    }
    return eventAt.replace("T", " ")
}

private fun formatRoutineWeekdays(weekdays: List<Int>): String {
    val sorted = weekdays.distinct().sorted()
    return when {
        sorted == listOf(0, 1, 2, 3, 4, 5, 6) -> "매일"
        sorted == listOf(0, 1, 2, 3, 4) -> "평일"
        sorted == listOf(5, 6) -> "주말"
        else -> sorted.mapNotNull { ROUTINE_WEEKDAY_LABELS.getOrNull(it) }.joinToString("·")
    }
}

private fun isRoutineScheduledToday(weekdays: List<Int>): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
    val todayIndex = LocalDate.now().dayOfWeek.value - 1
    return todayIndex in weekdays
}

@Composable
private fun RoutineCheckCircle(
    checked: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(26.dp)
            .clip(CircleShape)
            .background(if (checked) SsudamColors.SagePrimary else Color.Transparent)
            .border(
                width = if (checked) 0.dp else 1.8.dp,
                color = if (checked) Color.Transparent else Color(0xFFCBC5B8),
                shape = CircleShape,
            )
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (checked) {
            Canvas(modifier = Modifier.size(13.dp)) {
                val path = Path().apply {
                    moveTo(size.width * 0.16f, size.height * 0.52f)
                    lineTo(size.width * 0.42f, size.height * 0.78f)
                    lineTo(size.width * 0.86f, size.height * 0.24f)
                }
                drawPath(
                    path = path,
                    color = Color.White,
                    style = Stroke(
                        width = 2.4.dp.toPx(),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                    ),
                )
            }
        }
    }
}

@Composable
private fun MemoryFactsTab(
    refreshTick: Int,
    selectedCategory: String?,
    onSelectedCategoryChange: (String?) -> Unit,
    selectedPeriod: HistoryPeriodFilter,
    onSelectedPeriodChange: (HistoryPeriodFilter) -> Unit,
    bookmarkedOnly: Boolean,
    onBookmarkedOnlyChange: (Boolean) -> Unit,
    searchInput: String,
    onSearchInputChange: (String) -> Unit,
    appliedQuery: String,
    onAppliedQueryChange: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var facts by remember { mutableStateOf<List<MemoryFactItem>?>(null) }
    var routines by remember { mutableStateOf<List<RoutineItem>?>(null) }
    var factsTotal by remember { mutableStateOf(0) }
    var factsHasMore by remember { mutableStateOf(false) }
    var isLoadingMore by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(false) }
    var loadSeq by remember { mutableIntStateOf(0) }
    var routinesErrorMessage by remember { mutableStateOf<String?>(null) }
    var busyFactId by remember { mutableStateOf<String?>(null) }
    var busyRoutineId by remember { mutableStateOf<String?>(null) }
    var showFactDialog by remember { mutableStateOf(false) }
    var editingFact by remember { mutableStateOf<MemoryFactItem?>(null) }
    var editCategory by remember { mutableStateOf("schedule") }
    var editContent by remember { mutableStateOf("") }
    var editStatus by remember { mutableStateOf("예정") }
    var editDateStr by remember { mutableStateOf("") }
    var editTimeTbd by remember { mutableStateOf(true) }
    var editHourInput by remember { mutableStateOf("10") }
    var editMinuteInput by remember { mutableStateOf("00") }
    var editPlace by remember { mutableStateOf("") }
    var confirmDeleteFact by remember { mutableStateOf<MemoryFactItem?>(null) }
    var showRoutineDialog by remember { mutableStateOf(false) }
    var editingRoutine by remember { mutableStateOf<RoutineItem?>(null) }
    var routineTitleInput by remember { mutableStateOf("") }
    var routineTimeInput by remember { mutableStateOf("아침") }
    var routineWeekdaysInput by remember { mutableStateOf(setOf(0, 1, 2, 3, 4, 5, 6)) }
    var routineEnabledInput by remember { mutableStateOf(true) }
    var confirmDeleteRoutine by remember { mutableStateOf<RoutineItem?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    fun loadFacts(append: Boolean = false) {
        val seq = ++loadSeq
        val requestCategory = selectedCategory
        val requestPeriod = selectedPeriod
        val requestBookmarkedOnly = bookmarkedOnly
        val requestQuery = appliedQuery
        val offset = if (append) facts.orEmpty().size else 0
        if (append) {
            isLoadingMore = true
        } else {
            isLoading = true
            isLoadingMore = false
            routinesErrorMessage = null
        }
        errorMessage = null
        scope.launch {
            val (dateFrom, dateTo) = resolvePeriodDateRange(requestPeriod)
            val loadedFacts = queryMemoryFacts(
                category = requestCategory,
                limit = 20,
                offset = offset,
                dateFrom = dateFrom,
                dateTo = dateTo,
                query = requestQuery,
                bookmarkedOnly = requestBookmarkedOnly,
            )
            val loadedRoutines = if (append) null else fetchRoutines()
            if (seq != loadSeq) return@launch
            if (loadedFacts == null) {
                errorMessage = "안부·일정 기록을 불러오지 못했어요"
            } else {
                facts = if (append) {
                    (facts.orEmpty() + loadedFacts.items).distinctBy { it.factId }
                } else {
                    loadedFacts.items
                }
                factsTotal = loadedFacts.total
                factsHasMore = loadedFacts.hasMore
            }
            if (!append) {
                if (loadedRoutines == null) {
                    routinesErrorMessage = "챙김 루틴을 불러오지 못했어요"
                } else {
                    routines = loadedRoutines
                }
            }
            isLoading = false
            isLoadingMore = false
        }
    }

    LaunchedEffect(refreshTick, selectedCategory, selectedPeriod, bookmarkedOnly, appliedQuery) {
        loadFacts(append = false)
    }

    val filteredFacts = facts.orEmpty()
    val routineList = routines.orEmpty()
    val todayRoutines = routineList.filter { it.enabled && isRoutineScheduledToday(it.weekdays) }
    val todayDoneCount = todayRoutines.count { it.completedToday }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "routines_section") {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                color = SsudamColors.CardSurface,
                border = BorderStroke(1.dp, Color(0xFFE6E2D8)),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "챙김 루틴",
                                fontSize = 17.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = SsudamColors.TextPrimary,
                            )
                            if (todayRoutines.isNotEmpty()) {
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = SsudamColors.SageTint,
                                ) {
                                    Text(
                                        text = "오늘 $todayDoneCount/${todayRoutines.size}",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = SsudamColors.SagePrimary,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    )
                                }
                            }
                        }
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = SsudamColors.SageTint,
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .clickable {
                                    editingRoutine = null
                                    routineTitleInput = ""
                                    routineTimeInput = "아침"
                                    routineWeekdaysInput = setOf(0, 1, 2, 3, 4, 5, 6)
                                    routineEnabledInput = true
                                    showRoutineDialog = true
                                },
                        ) {
                            Text(
                                text = "+ 추가",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = SsudamColors.SagePrimary,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                    }

                    routinesErrorMessage?.let { message ->
                        Text(
                            text = message,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = SsudamColors.Terracotta,
                        )
                    }

                    if (routineList.isEmpty()) {
                        Text(
                            text = "아침 약이나 요일별 일과를 등록하면 말벗이 대화할 때 챙겨 드려요",
                            fontSize = 14.sp,
                            lineHeight = 20.sp,
                            color = SsudamColors.TextSecondary,
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            routineList.forEach { routine ->
                                val scheduledToday = isRoutineScheduledToday(routine.weekdays)
                                val metaText = buildList {
                                    add(formatRoutineWeekdays(routine.weekdays))
                                    add(routine.timeOfDay)
                                    when {
                                        !routine.enabled -> add("일시 중지")
                                        routine.completedToday -> add("오늘 완료")
                                        !scheduledToday -> add("오늘 휴무")
                                    }
                                }.joinToString(" · ")
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(SsudamColors.WallWarm.copy(alpha = 0.65f))
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    RoutineCheckCircle(
                                        checked = routine.completedToday,
                                        enabled = busyRoutineId == null,
                                        onClick = {
                                            scope.launch {
                                                busyRoutineId = routine.routineId
                                                errorMessage = null
                                                val updated = updateRoutine(
                                                    routineId = routine.routineId,
                                                    completedToday = !routine.completedToday,
                                                )
                                                if (updated == null) {
                                                    errorMessage = "루틴 상태를 바꾸지 못했어요"
                                                } else {
                                                    loadFacts()
                                                }
                                                busyRoutineId = null
                                            }
                                        },
                                    )
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable(enabled = busyRoutineId == null) {
                                                editingRoutine = routine
                                                routineTitleInput = routine.title
                                                routineTimeInput = routine.timeOfDay
                                                routineWeekdaysInput = routine.weekdays.toSet()
                                                routineEnabledInput = routine.enabled
                                                showRoutineDialog = true
                                            },
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        Text(
                                            text = routine.title,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            textDecoration = if (routine.completedToday) TextDecoration.LineThrough else TextDecoration.None,
                                            color = if (!routine.enabled || routine.completedToday) {
                                                SsudamColors.TextSecondary
                                            } else {
                                                SsudamColors.TextPrimary
                                            },
                                        )
                                        Text(
                                            text = metaText,
                                            fontSize = 12.sp,
                                            color = if (routine.completedToday) SsudamColors.SagePrimary else SsudamColors.TextSecondary,
                                        )
                                    }
                                    Text(
                                        text = "삭제",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (busyRoutineId == null) SsudamColors.TextSecondary else SsudamColors.TextSecondary.copy(alpha = 0.5f),
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable(enabled = busyRoutineId == null) {
                                                confirmDeleteRoutine = routine
                                            }
                                            .padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        item(key = "facts_header") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "안부·일정 기록",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = SsudamColors.TextSecondary,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = SsudamColors.SageTint,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .clickable(enabled = busyFactId == null) {
                                editingFact = null
                                editCategory = "schedule"
                                editContent = ""
                                editStatus = "예정"
                                editDateStr = LocalDate.now().toString()
                                editTimeTbd = true
                                editHourInput = "10"
                                editMinuteInput = "00"
                                editPlace = ""
                                showFactDialog = true
                            },
                    ) {
                        Text(
                            text = "+ 일정 추가",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = SsudamColors.SagePrimary,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FACT_FILTER_OPTIONS.forEach { (categoryKey, label) ->
                        val active = categoryKey == selectedCategory
                        val chipBg by animateColorAsState(
                            targetValue = if (active) SsudamColors.SagePrimary else SsudamColors.WallWarm,
                            animationSpec = tween(160),
                            label = "factFilterBg",
                        )
                        val chipText by animateColorAsState(
                            targetValue = if (active) Color.White else SsudamColors.TextSecondary,
                            animationSpec = tween(160),
                            label = "factFilterText",
                        )
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = chipBg,
                            border = if (active) null else BorderStroke(1.dp, Color(0xFFE6E2D8)),
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .clickable { onSelectedCategoryChange(categoryKey) },
                        ) {
                            Text(
                                text = label,
                                fontSize = 13.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                color = chipText,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    HistoryPeriodFilter.entries.forEach { period ->
                        val active = period == selectedPeriod
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = if (active) SsudamColors.SageTint else Color.Transparent,
                            border = BorderStroke(
                                1.dp,
                                if (active) SsudamColors.SagePrimary else Color(0xFFE6E2D8),
                            ),
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .clickable { onSelectedPeriodChange(period) },
                        ) {
                            Text(
                                text = period.label,
                                fontSize = 12.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                color = if (active) SsudamColors.SagePrimary else SsudamColors.TextSecondary,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                    }
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = if (bookmarkedOnly) Color(0xFFFFF4DF) else Color.Transparent,
                        border = BorderStroke(
                            1.dp,
                            if (bookmarkedOnly) Color(0xFFD69E2E) else Color(0xFFE6E2D8),
                        ),
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .clickable { onBookmarkedOnlyChange(!bookmarkedOnly) },
                    ) {
                        Text(
                            text = if (bookmarkedOnly) "★ 중요만" else "☆ 중요",
                            fontSize = 12.sp,
                            fontWeight = if (bookmarkedOnly) FontWeight.Bold else FontWeight.Medium,
                            color = if (bookmarkedOnly) Color(0xFF9A6A10) else SsudamColors.TextSecondary,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = searchInput,
                        onValueChange = { onSearchInputChange(it.replace("\n", "")) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        placeholder = {
                            Text(
                                text = "내용·장소 검색",
                                fontSize = 14.sp,
                                color = SsudamColors.TextSecondary.copy(alpha = 0.5f),
                            )
                        },
                        shape = RoundedCornerShape(14.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = SsudamColors.SagePrimary,
                            unfocusedBorderColor = SsudamColors.CardBorder,
                            focusedTextColor = SsudamColors.TextPrimary,
                            unfocusedTextColor = SsudamColors.TextPrimary,
                        ),
                    )
                    HistoryPillButton(
                        label = "검색",
                        containerColor = SsudamColors.SagePrimary,
                        contentColor = Color.White,
                        onClick = { onAppliedQueryChange(searchInput.trim()) },
                    )
                    if (appliedQuery.isNotEmpty() || searchInput.isNotEmpty()) {
                        Text(
                            text = "초기화",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = SsudamColors.TextSecondary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    onSearchInputChange("")
                                    onAppliedQueryChange("")
                                }
                                .padding(horizontal = 6.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        }

        errorMessage?.let { message ->
            item(key = "facts_error") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    color = Color(0xFFFBECE8),
                ) {
                    Text(
                        text = message,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        color = SsudamColors.Terracotta,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
            }
        }

        when {
            isLoading && facts == null -> {
                item(key = "facts_loading") {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp),
                        color = SsudamColors.CardSurface,
                        border = BorderStroke(1.dp, Color(0xFFE6E2D8)),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp, vertical = 32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            SsudamAvatarBadge(size = 48.dp)
                            Text(
                                text = "안부·일정 기록을 불러오고 있어요...",
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Medium,
                                color = SsudamColors.TextSecondary,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
            filteredFacts.isEmpty() -> {
                item(key = "facts_empty") {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp),
                        color = SsudamColors.CardSurface,
                        border = BorderStroke(1.dp, Color(0xFFE6E2D8)),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp, vertical = 32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            SsudamAvatarBadge(size = 48.dp)
                                Text(
                                    text = if (selectedCategory == null && selectedPeriod == HistoryPeriodFilter.ALL && !bookmarkedOnly && appliedQuery.isBlank()) {
                                        "아직 정리된 안부·일정 기억이 없어요\n대화를 나누면 식사·복약·약속이 여기에 정리됩니다"
                                    } else {
                                        "선택한 조건에 해당하는 기록이 없어요"
                                    },
                                fontSize = 16.sp,
                                lineHeight = 24.sp,
                                fontWeight = FontWeight.Medium,
                                color = SsudamColors.TextSecondary,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
            else -> {
                items(filteredFacts, key = { it.factId }) { item ->
                        val statusDotColor = when (item.status) {
                            "완료" -> SsudamColors.StatusConnected
                            "예정" -> SsudamColors.StatusPending
                            else -> SsudamColors.StatusDisconnected
                        }
                        val statusTextColor = when (item.status) {
                            "완료" -> SsudamColors.SagePrimary
                            "예정" -> Color(0xFF9A6A10)
                            else -> SsudamColors.TextSecondary
                        }
                        Surface(
                            modifier = Modifier
                                .animateItem()
                                .fillMaxWidth(),
                            shape = RoundedCornerShape(20.dp),
                            color = SsudamColors.CardSurface,
                            border = BorderStroke(1.dp, Color(0xFFE6E2D8)),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 18.dp, vertical = 16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = if (item.isBookmarked) "★" else "☆",
                                            fontSize = 16.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (item.isBookmarked) Color(0xFFD69E2E) else SsudamColors.TextSecondary.copy(alpha = 0.55f),
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .clickable(enabled = busyFactId == null) {
                                                    scope.launch {
                                                        busyFactId = item.factId
                                                        errorMessage = null
                                                        val updated = setMemoryFactBookmarked(item.factId, !item.isBookmarked)
                                                        if (updated == null) {
                                                            errorMessage = "중요 표시를 바꾸지 못했어요"
                                                        } else if (bookmarkedOnly && !updated.isBookmarked) {
                                                            loadFacts(append = false)
                                                        } else {
                                                            facts = facts.orEmpty().map {
                                                                if (it.factId == updated.factId) updated else it
                                                            }
                                                        }
                                                        busyFactId = null
                                                    }
                                                }
                                                .padding(horizontal = 4.dp, vertical = 2.dp),
                                        )
                                        Text(
                                            text = factCategoryLabel(item.category),
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = SsudamColors.SagePrimary,
                                        )
                                        Text(
                                            text = "·",
                                            fontSize = 13.sp,
                                            color = Color(0xFFB8B3A8),
                                        )
                                        Text(
                                            text = formatSessionTime(item.updatedAt),
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = SsudamColors.TextSecondary,
                                        )
                                    }
                                    val urgencyBadge = resolveEventUrgencyBadge(item.eventAt, item.status)
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        if (urgencyBadge != null) {
                                            Surface(
                                                shape = RoundedCornerShape(50),
                                                color = urgencyBadge.containerColor,
                                            ) {
                                                Text(
                                                    text = urgencyBadge.label,
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = urgencyBadge.textColor,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                                )
                                            }
                                        }
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(6.dp)
                                                    .clip(CircleShape)
                                                    .background(statusDotColor),
                                            )
                                            Text(
                                                text = item.status,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = statusTextColor,
                                            )
                                        }
                                    }
                                }
                                val metaParts = buildList {
                                    item.eventAt?.takeIf { it.isNotBlank() }?.let { add(formatFactEventAt(it)) }
                                    item.place?.takeIf { it.isNotBlank() }?.let { add(it) }
                                }
                                if (metaParts.isNotEmpty()) {
                                    Surface(
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(12.dp),
                                        color = SsudamColors.WallWarm,
                                    ) {
                                        Text(
                                            text = metaParts.joinToString("  ·  "),
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = SsudamColors.TextPrimary,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                        )
                                    }
                                }
                                Text(
                                    text = item.content,
                                    fontSize = 16.sp,
                                    lineHeight = 24.sp,
                                    color = SsudamColors.TextPrimary,
                                )
                                HorizontalDivider(thickness = 1.dp, color = Color(0xFFF1EEE6))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "수정",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (busyFactId == null) SsudamColors.SagePrimary else SsudamColors.TextSecondary.copy(alpha = 0.5f),
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(10.dp))
                                            .clickable(enabled = busyFactId == null) {
                                                editingFact = item
                                                editCategory = item.category
                                                editContent = item.content
                                                editStatus = item.status
                                                val rawEvent = item.eventAt.orEmpty().trim().replace(" ", "T")
                                                editDateStr = rawEvent.take(10)
                                                if (rawEvent.length >= 16) {
                                                    editTimeTbd = false
                                                    editHourInput = rawEvent.substring(11, 13)
                                                    editMinuteInput = rawEvent.substring(14, 16)
                                                } else {
                                                    editTimeTbd = true
                                                    editHourInput = "10"
                                                    editMinuteInput = "00"
                                                }
                                                editPlace = item.place.orEmpty()
                                                showFactDialog = true
                                            }
                                            .padding(horizontal = 10.dp, vertical = 6.dp),
                                    )
                                    Text(
                                        text = "삭제",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (busyFactId == null) SsudamColors.TextSecondary else SsudamColors.TextSecondary.copy(alpha = 0.5f),
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(10.dp))
                                            .clickable(enabled = busyFactId == null) {
                                                confirmDeleteFact = item
                                            }
                                            .padding(horizontal = 10.dp, vertical = 6.dp),
                                    )
                                }
                            }
                        }
                    }
                    if (factsHasMore) {
                        item(key = "facts_load_more") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 4.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                HistoryPillButton(
                                    label = if (isLoadingMore) "불러오는 중..." else "더 보기 (${filteredFacts.size}/$factsTotal)",
                                    containerColor = SsudamColors.CardSurface,
                                    contentColor = SsudamColors.SagePrimary,
                                    elevated = true,
                                    enabled = !isLoadingMore,
                                    onClick = { loadFacts(append = true) },
                                )
                            }
                        }
                    }
                }
            }
        }

    if (showFactDialog) {
        val targetEdit = editingFact
        val context = LocalContext.current
        val parsedHour = editHourInput.toIntOrNull()
        val parsedMin = editMinuteInput.toIntOrNull()
        val isTimeValid = editDateStr.isBlank() || editTimeTbd ||
            (parsedHour != null && parsedHour in 0..23 && parsedMin != null && parsedMin in 0..59)
        val composedEventAt = when {
            editDateStr.isBlank() -> ""
            editTimeTbd -> editDateStr
            parsedHour != null && parsedMin != null ->
                "${editDateStr}T${String.format(Locale.US, "%02d:%02d", parsedHour, parsedMin)}"
            else -> ""
        }
        val isSubmittingFact = busyFactId != null
        AlertDialog(
            onDismissRequest = { if (!isSubmittingFact) { showFactDialog = false; editingFact = null } },
            containerColor = SsudamColors.PaperBg,
            titleContentColor = SsudamColors.TextPrimary,
            textContentColor = SsudamColors.TextSecondary,
            title = {
                Text(
                    text = if (targetEdit == null) "일정·기록 직접 추가" else "${factCategoryLabel(targetEdit.category)} 기록 수정",
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (targetEdit == null) {
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            listOf("schedule" to "일정", "medication" to "복약", "meal" to "식사", "preference" to "선호").forEach { (key, label) ->
                                val active = key == editCategory
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = if (active) SsudamColors.SagePrimary else SsudamColors.WallWarm,
                                    modifier = Modifier.clip(RoundedCornerShape(50)).clickable(enabled = !isSubmittingFact) {
                                        editCategory = key
                                    },
                                ) {
                                    Text(
                                        text = label,
                                        fontSize = 12.sp,
                                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                        color = if (active) Color.White else SsudamColors.TextSecondary,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                    )
                                }
                            }
                        }
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FACT_STATUS_OPTIONS.forEach { option ->
                            val active = option == editStatus
                            val chipBg by animateColorAsState(
                                targetValue = if (active) SsudamColors.SagePrimary else SsudamColors.WallWarm,
                                animationSpec = tween(160),
                                label = "editStatusBg",
                            )
                            val chipText by animateColorAsState(
                                targetValue = if (active) Color.White else SsudamColors.TextSecondary,
                                animationSpec = tween(160),
                                label = "editStatusText",
                            )
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = chipBg,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .clickable(enabled = !isSubmittingFact) { editStatus = option },
                            ) {
                                Text(
                                    text = option,
                                    fontSize = 13.sp,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                    color = chipText,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = editContent,
                        onValueChange = { editContent = it },
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 3,
                        placeholder = {
                            Text(
                                text = "예: 정형외과 물리치료, 동창회 모임",
                                fontSize = 14.sp,
                                color = SsudamColors.TextSecondary.copy(alpha = 0.45f),
                            )
                        },
                        shape = RoundedCornerShape(14.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = SsudamColors.SagePrimary,
                            unfocusedBorderColor = SsudamColors.CardBorder,
                            focusedTextColor = SsudamColors.TextPrimary,
                            unfocusedTextColor = SsudamColors.TextPrimary,
                        ),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = SsudamColors.CardSurface,
                            border = BorderStroke(1.dp, SsudamColors.CardBorder),
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable(enabled = !isSubmittingFact) {
                                    val base = runCatching { LocalDate.parse(editDateStr) }.getOrElse { LocalDate.now() }
                                    DatePickerDialog(
                                        context,
                                        { _, y, m, d ->
                                            editDateStr = String.format(Locale.US, "%04d-%02d-%02d", y, m + 1, d)
                                        },
                                        base.year,
                                        base.monthValue - 1,
                                        base.dayOfMonth,
                                    ).show()
                                },
                        ) {
                            Text(
                                text = if (editDateStr.isBlank()) "날짜 선택 (선택)" else "날짜: $editDateStr",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (editDateStr.isBlank()) SsudamColors.TextSecondary else SsudamColors.TextPrimary,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            )
                        }
                        if (editDateStr.isNotBlank()) {
                            Text(
                                text = "지우기",
                                fontSize = 12.sp,
                                color = SsudamColors.TextSecondary,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable(enabled = !isSubmittingFact) {
                                        editDateStr = ""
                                        editTimeTbd = true
                                    }
                                    .padding(horizontal = 6.dp, vertical = 6.dp),
                            )
                        }
                    }
                    if (editDateStr.isNotBlank()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = if (editTimeTbd) SsudamColors.SagePrimary else SsudamColors.WallWarm,
                                modifier = Modifier.clip(RoundedCornerShape(50)).clickable(enabled = !isSubmittingFact) {
                                    editTimeTbd = true
                                },
                            ) {
                                Text(
                                    text = "시간 미정",
                                    fontSize = 12.sp,
                                    fontWeight = if (editTimeTbd) FontWeight.Bold else FontWeight.Medium,
                                    color = if (editTimeTbd) Color.White else SsudamColors.TextSecondary,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                )
                            }
                            listOf("09" to "00", "12" to "00", "15" to "00", "18" to "00").forEach { (h, m) ->
                                val active = !editTimeTbd && editHourInput == h && editMinuteInput == m
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = if (active) SsudamColors.SageTint else Color.Transparent,
                                    border = BorderStroke(1.dp, if (active) SsudamColors.SagePrimary else SsudamColors.CardBorder),
                                    modifier = Modifier.clip(RoundedCornerShape(50)).clickable(enabled = !isSubmittingFact) {
                                        editTimeTbd = false
                                        editHourInput = h
                                        editMinuteInput = m
                                    },
                                ) {
                                    Text(
                                        text = "$h:$m",
                                        fontSize = 12.sp,
                                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                        color = if (active) SsudamColors.SagePrimary else SsudamColors.TextSecondary,
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                    )
                                }
                            }
                        }
                        if (!editTimeTbd) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                OutlinedTextField(
                                    value = editHourInput,
                                    onValueChange = { editHourInput = it.filter(Char::isDigit).take(2) },
                                    singleLine = true,
                                    modifier = Modifier.width(72.dp),
                                    label = { Text("시(0-23)", fontSize = 11.sp) },
                                    isError = !isTimeValid,
                                    shape = RoundedCornerShape(12.dp),
                                )
                                Text(":", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                                OutlinedTextField(
                                    value = editMinuteInput,
                                    onValueChange = { editMinuteInput = it.filter(Char::isDigit).take(2) },
                                    singleLine = true,
                                    modifier = Modifier.width(72.dp),
                                    label = { Text("분(0-59)", fontSize = 11.sp) },
                                    isError = !isTimeValid,
                                    shape = RoundedCornerShape(12.dp),
                                )
                            }
                        }
                        if (!isTimeValid) {
                            Text(
                                text = "시는 0~23, 분은 0~59 사이로 입력해 주세요",
                                fontSize = 12.sp,
                                color = SsudamColors.Terracotta,
                            )
                        }
                    }
                    OutlinedTextField(
                        value = editPlace,
                        onValueChange = { editPlace = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("장소 (선택)", fontSize = 12.sp) },
                        placeholder = {
                            Text(
                                text = "예: 동네 내과, 주민센터",
                                fontSize = 14.sp,
                                color = SsudamColors.TextSecondary.copy(alpha = 0.45f),
                            )
                        },
                        shape = RoundedCornerShape(14.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = SsudamColors.SagePrimary,
                            unfocusedBorderColor = SsudamColors.CardBorder,
                            focusedTextColor = SsudamColors.TextPrimary,
                            unfocusedTextColor = SsudamColors.TextPrimary,
                        ),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !isSubmittingFact && editContent.trim().isNotEmpty() && isTimeValid,
                    onClick = {
                        val trimmed = editContent.trim()
                        if (trimmed.isEmpty() || !isTimeValid) return@TextButton
                        scope.launch {
                            busyFactId = targetEdit?.factId ?: "__creating__"
                            errorMessage = null
                            val saved = if (targetEdit == null) {
                                createMemoryFact(
                                    category = editCategory,
                                    content = trimmed,
                                    status = editStatus,
                                    eventAt = composedEventAt.ifBlank { null },
                                    place = editPlace.trim().ifBlank { null },
                                )
                            } else {
                                updateMemoryFact(
                                    factId = targetEdit.factId,
                                    content = trimmed,
                                    status = editStatus,
                                    eventAt = composedEventAt,
                                    place = editPlace.trim(),
                                )
                            }
                            if (saved == null) {
                                errorMessage = if (targetEdit == null) "일정을 추가하지 못했어요" else "기록을 수정하지 못했어요"
                            } else {
                                showFactDialog = false
                                editingFact = null
                                loadFacts()
                            }
                            busyFactId = null
                        }
                    },
                ) {
                    Text(
                        text = if (isSubmittingFact) "저장 중..." else if (targetEdit == null) "추가" else "저장",
                        fontWeight = FontWeight.Bold,
                        color = SsudamColors.SagePrimary,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isSubmittingFact,
                    onClick = { showFactDialog = false; editingFact = null },
                ) {
                    Text(
                        text = "취소",
                        color = SsudamColors.TextSecondary,
                    )
                }
            },
        )
    }

    val targetDelete = confirmDeleteFact
    if (targetDelete != null) {
        AlertDialog(
            onDismissRequest = { if (busyFactId == null) confirmDeleteFact = null },
            containerColor = SsudamColors.PaperBg,
            titleContentColor = SsudamColors.TextPrimary,
            textContentColor = SsudamColors.TextSecondary,
            title = {
                Text(
                    text = "이 기록을 지울까요?",
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Text(
                    text = "\"${targetDelete.content}\" 기록이 삭제되며, 이 내용이 언급된 최근 대화 요약도 다음 대화 기억에서 자동으로 제외됩니다.\n(지난 이야기 원본 기록은 유지됩니다.)",
                    fontSize = 15.sp,
                    lineHeight = 22.sp,
                )
            },
            confirmButton = {
                TextButton(
                    enabled = busyFactId == null,
                    onClick = {
                        scope.launch {
                            busyFactId = targetDelete.factId
                            errorMessage = null
                            if (deleteMemoryFact(targetDelete.factId)) {
                                confirmDeleteFact = null
                                loadFacts()
                            } else {
                                confirmDeleteFact = null
                                errorMessage = "기록을 지우지 못했어요"
                            }
                            busyFactId = null
                        }
                    },
                ) {
                    Text(
                        text = "지우기",
                        fontWeight = FontWeight.Bold,
                        color = SsudamColors.Terracotta,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    enabled = busyFactId == null,
                    onClick = { confirmDeleteFact = null },
                ) {
                    Text(
                        text = "취소",
                        color = SsudamColors.TextSecondary,
                    )
                }
            },
        )
    }

    if (showRoutineDialog) {
        val currentEditing = editingRoutine
        val trimmedTitle = routineTitleInput.trim()
        val canSaveRoutine = busyRoutineId == null && trimmedTitle.isNotEmpty() && routineWeekdaysInput.isNotEmpty()
        AlertDialog(
            onDismissRequest = { if (busyRoutineId == null) showRoutineDialog = false },
            containerColor = SsudamColors.PaperBg,
            titleContentColor = SsudamColors.TextPrimary,
            textContentColor = SsudamColors.TextSecondary,
            title = {
                Text(
                    text = if (currentEditing == null) "챙김 루틴 추가" else "챙김 루틴 수정",
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = routineTitleInput,
                        onValueChange = { routineTitleInput = it.replace("\n", "") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("루틴 이름", fontSize = 12.sp) },
                        placeholder = {
                            Text(
                                text = "예: 아침 혈압약 복용, 복지관 노래교실",
                                fontSize = 14.sp,
                                color = SsudamColors.TextSecondary.copy(alpha = 0.45f),
                            )
                        },
                        shape = RoundedCornerShape(14.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = SsudamColors.SagePrimary,
                            unfocusedBorderColor = SsudamColors.CardBorder,
                            focusedTextColor = SsudamColors.TextPrimary,
                            unfocusedTextColor = SsudamColors.TextPrimary,
                        ),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "챙길 시간대",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = SsudamColors.TextSecondary,
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ROUTINE_TIME_OPTIONS.forEach { slot ->
                                val active = slot == routineTimeInput
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = if (active) SsudamColors.SagePrimary else SsudamColors.WallWarm,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(50))
                                        .clickable(enabled = busyRoutineId == null) { routineTimeInput = slot },
                                ) {
                                    Text(
                                        text = slot,
                                        fontSize = 12.sp,
                                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                        color = if (active) Color.White else SsudamColors.TextSecondary,
                                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                                    )
                                }
                            }
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "반복 요일",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = SsudamColors.TextSecondary,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = "매일",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = SsudamColors.SagePrimary,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { routineWeekdaysInput = setOf(0, 1, 2, 3, 4, 5, 6) }
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                                Text(
                                    text = "평일",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = SsudamColors.SagePrimary,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { routineWeekdaysInput = setOf(0, 1, 2, 3, 4) }
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ROUTINE_WEEKDAY_LABELS.forEachIndexed { dayIndex, label ->
                                val selected = dayIndex in routineWeekdaysInput
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background(if (selected) SsudamColors.SagePrimary else SsudamColors.WallWarm)
                                        .clickable(enabled = busyRoutineId == null) {
                                            routineWeekdaysInput = if (selected) {
                                                routineWeekdaysInput - dayIndex
                                            } else {
                                                routineWeekdaysInput + dayIndex
                                            }
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = label,
                                        fontSize = 13.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) Color.White else SsudamColors.TextSecondary,
                                    )
                                }
                            }
                        }
                    }
                    if (currentEditing != null) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "말벗 챙김",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = SsudamColors.TextSecondary,
                            )
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = if (routineEnabledInput) SsudamColors.SageTint else SsudamColors.WallWarm,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .clickable(enabled = busyRoutineId == null) {
                                        routineEnabledInput = !routineEnabledInput
                                    },
                            ) {
                                Text(
                                    text = if (routineEnabledInput) "사용 중" else "일시 중지",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (routineEnabledInput) SsudamColors.SagePrimary else SsudamColors.TextSecondary,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = canSaveRoutine,
                    onClick = {
                        val weekdays = routineWeekdaysInput.sorted()
                        scope.launch {
                            busyRoutineId = currentEditing?.routineId ?: "new"
                            errorMessage = null
                            val saved = if (currentEditing == null) {
                                createRoutine(trimmedTitle, routineTimeInput, weekdays)
                            } else {
                                updateRoutine(
                                    routineId = currentEditing.routineId,
                                    title = trimmedTitle,
                                    timeOfDay = routineTimeInput,
                                    weekdays = weekdays,
                                    enabled = routineEnabledInput,
                                )
                            }
                            if (saved == null) {
                                errorMessage = "루틴을 저장하지 못했어요"
                            } else {
                                showRoutineDialog = false
                                loadFacts()
                            }
                            busyRoutineId = null
                        }
                    },
                ) {
                    Text(
                        text = if (busyRoutineId != null) "저장 중..." else if (currentEditing == null) "추가" else "저장",
                        fontWeight = FontWeight.Bold,
                        color = SsudamColors.SagePrimary,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    enabled = busyRoutineId == null,
                    onClick = { showRoutineDialog = false },
                ) {
                    Text(
                        text = "취소",
                        color = SsudamColors.TextSecondary,
                    )
                }
            },
        )
    }

    val targetDeleteRoutine = confirmDeleteRoutine
    if (targetDeleteRoutine != null) {
        AlertDialog(
            onDismissRequest = { if (busyRoutineId == null) confirmDeleteRoutine = null },
            containerColor = SsudamColors.PaperBg,
            titleContentColor = SsudamColors.TextPrimary,
            textContentColor = SsudamColors.TextSecondary,
            title = {
                Text(
                    text = "이 루틴을 지울까요?",
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Text(
                    text = "\"${targetDeleteRoutine.title}\" 루틴이 삭제됩니다.",
                    fontSize = 15.sp,
                    lineHeight = 22.sp,
                )
            },
            confirmButton = {
                TextButton(
                    enabled = busyRoutineId == null,
                    onClick = {
                        scope.launch {
                            busyRoutineId = targetDeleteRoutine.routineId
                            errorMessage = null
                            if (deleteRoutine(targetDeleteRoutine.routineId)) {
                                confirmDeleteRoutine = null
                                loadFacts()
                            } else {
                                confirmDeleteRoutine = null
                                errorMessage = "루틴을 지우지 못했어요"
                            }
                            busyRoutineId = null
                        }
                    },
                ) {
                    Text(
                        text = "지우기",
                        fontWeight = FontWeight.Bold,
                        color = SsudamColors.Terracotta,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    enabled = busyRoutineId == null,
                    onClick = { confirmDeleteRoutine = null },
                ) {
                    Text(
                        text = "취소",
                        color = SsudamColors.TextSecondary,
                    )
                }
            },
        )
    }
}
