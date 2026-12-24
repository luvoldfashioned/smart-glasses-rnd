package com.example.smartglassescompanion

import android.app.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import java.util.Calendar
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.activity.compose.BackHandler
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.async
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
internal fun CaregiverDashboardScreen(onClose: () -> Unit, onSignOut: (() -> Unit)? = null) {
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(initialPage = 0) { CaregiverTab.entries.size }
    val selectedTab = CaregiverTab.entries[pagerState.currentPage]
    var isHistoryDetailOpen by remember { mutableStateOf(false) }
    var notesRefreshTick by remember { mutableIntStateOf(0) }
    var factsRefreshTick by remember { mutableIntStateOf(0) }
    var historyRefreshTick by remember { mutableIntStateOf(0) }
    var notesStatusFilter by remember { mutableStateOf(FamilyNoteStatusFilter.ALL) }
    var factsCategory by remember { mutableStateOf<String?>(null) }
    var factsPeriod by remember { mutableStateOf(HistoryPeriodFilter.ALL) }
    var factsSelectedDate by remember { mutableStateOf<LocalDate?>(null) }
    var factsCalendarMonth by remember { mutableStateOf(YearMonth.now()) }
    var factsCalendarExpanded by remember { mutableStateOf(false) }
    var showTutorial by remember { mutableStateOf(false) }
    var factsBookmarkedOnly by remember { mutableStateOf(false) }
    var factsSearchInput by remember { mutableStateOf("") }
    var factsAppliedQuery by remember { mutableStateOf("") }
    var historyDate by remember { mutableStateOf<LocalDate?>(null) }
    var historyPeriod by remember { mutableStateOf(HistoryPeriodFilter.ALL) }
    var historyBookmarkedOnly by remember { mutableStateOf(false) }
    var historySearchInput by remember { mutableStateOf("") }
    var historyAppliedQuery by remember { mutableStateOf("") }

    BackHandler {
        onClose()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SsudamColors.CaregiverBg)
            .safeDrawingPadding()
            .padding(horizontal = SsudamSpacing.ScreenHorizontal, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SsudamTopBar(
            title = "보호자 관리",
            onBack = onClose,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onSignOut != null) {
                    androidx.compose.material3.TextButton(onClick = onSignOut) {
                        Text("로그아웃")
                    }
                }
                SsudamIconButton(
                    contentDescription = "사용 안내",
                    active = showTutorial,
                    onClick = { showTutorial = true },
                ) {
                    HelpCircleIcon(
                        tint = if (showTutorial) SsudamColors.SagePrimary else SsudamColors.TextSecondary,
                    )
                }
                SsudamIconButton(
                    contentDescription = "새로고침",
                    onClick = {
                        when (selectedTab) {
                            CaregiverTab.NOTES -> notesRefreshTick += 1
                            CaregiverTab.FACTS -> factsRefreshTick += 1
                            CaregiverTab.HISTORY -> historyRefreshTick += 1
                        }
                    },
                ) {
                    RefreshIcon(tint = SsudamColors.TextPrimary)
                }
            }
        }

        SsudamUnderlineTabs(
            labels = CaregiverTab.entries.map { it.label },
            selectedIndex = pagerState.currentPage,
            pageFraction = pagerState.currentPage + pagerState.currentPageOffsetFraction,
            onSelect = { targetIndex ->
                scope.launch {
                    pagerState.animateScrollToPage(
                        page = targetIndex,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessMediumLow,
                        ),
                    )
                }
            },
        )

        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            beyondViewportPageCount = CaregiverTab.entries.size - 1,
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
                    selectedDate = factsSelectedDate,
                    onSelectedDateChange = { factsSelectedDate = it; factsPeriod = HistoryPeriodFilter.ALL },
                    onOpenHistory = { date ->
                        historyDate = date
                        historyBookmarkedOnly = false
                        historySearchInput = ""
                        historyAppliedQuery = ""
                        scope.launch { pagerState.animateScrollToPage(CaregiverTab.HISTORY.ordinal) }
                    },
                    calendarMonth = factsCalendarMonth,
                    onCalendarMonthChange = { month ->
                        factsSelectedDate = factsSelectedDate?.let { date ->
                            month.atDay(date.dayOfMonth.coerceAtMost(month.lengthOfMonth()))
                        }
                        factsCalendarMonth = month
                    },
                    calendarExpanded = factsCalendarExpanded,
                    onCalendarExpandedChange = { factsCalendarExpanded = it },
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
                    selectedDate = historyDate,
                    onSelectedDateChange = { historyDate = it },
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

    if (showTutorial) {
        CaregiverTutorialDialog(
            initialPage = selectedTab.ordinal + 1,
            onDismiss = { showTutorial = false },
        )
    }
}

@Composable
private fun DeadlineSelector(selected: NoteDeadline?, onSelect: (NoteDeadline) -> Unit) {
    val context = LocalContext.current
    var showCustomDialog by remember { mutableStateOf(false) }
    var customDate by remember { mutableStateOf(LocalDate.now().plusDays(1)) }
    var customHour by remember { mutableStateOf("18") }
    var customMinute by remember { mutableStateOf("00") }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FamilyNoteExpiryOption.entries.forEach { option ->
                val active = selected?.option == option
                Surface(
                    shape = SsudamShapes.SecondaryButton,
                    color = if (active) SsudamColors.SageTint else SsudamColors.CardSurface,
                    border = if (active) BorderStroke(1.dp, SsudamColors.SagePrimary) else BorderStroke(1.dp, SsudamColors.SubtleDivider),
                    modifier = Modifier
                        .weight(1f)
                        .clip(SsudamShapes.SecondaryButton)
                        .clickable {
                            if (option == FamilyNoteExpiryOption.CUSTOM) {
                                showCustomDialog = true
                            } else {
                                onSelect(NoteDeadline(option))
                            }
                        },
                ) {
                    Text(
                        text = option.label,
                        fontSize = 12.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        color = if (active) SsudamColors.SagePrimary else SsudamColors.TextSecondary,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                    )
                }
            }
        }
        if (selected?.option == FamilyNoteExpiryOption.CUSTOM) {
            val label = selected.iso()?.take(16)?.replace('T', ' ')
            Text("전달 기한: 한국 시간 ${label}까지", fontSize = 12.sp, color = SsudamColors.TextSecondary)
        }
    }

    if (showCustomDialog) {
        val hInt = customHour.toIntOrNull()
        val mInt = customMinute.toIntOrNull()
        val timeValid = hInt != null && hInt in 0..23 && mInt != null && mInt in 0..59
        AlertDialog(
            onDismissRequest = { showCustomDialog = false },
            containerColor = SsudamColors.PaperBg,
            titleContentColor = SsudamColors.TextPrimary,
            textContentColor = SsudamColors.TextSecondary,
            title = { Text("전달 기한 직접 선택", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Surface(
                        shape = SsudamShapes.SecondaryButton,
                        color = SsudamColors.CardSurface,
                        border = BorderStroke(1.dp, SsudamColors.SubtleDivider),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(SsudamShapes.SecondaryButton)
                            .clickable {
                                DatePickerDialog(
                                    context,
                                    { _, y, m, d -> customDate = LocalDate.of(y, m + 1, d) },
                                    customDate.year,
                                    customDate.monthValue - 1,
                                    customDate.dayOfMonth,
                                ).show()
                            },
                    ) {
                        Text(
                            text = "날짜: $customDate",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = SsudamColors.TextPrimary,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        listOf("09" to "00", "12" to "00", "18" to "00", "21" to "00").forEach { (h, m) ->
                            val active = customHour == h && customMinute == m
                            SsudamFilterChip(
                                label = "$h:$m",
                                selected = active,
                                accentStyle = SsudamTagStyle(SsudamColors.SageTint, SsudamColors.SagePrimary),
                                onClick = {
                                    customHour = h
                                    customMinute = m
                                },
                            )
                        }
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = customHour,
                            onValueChange = { customHour = it.filter(Char::isDigit).take(2) },
                            singleLine = true,
                            modifier = Modifier.width(76.dp),
                            label = { Text("시(0-23)", fontSize = 11.sp) },
                            isError = !timeValid,
                            shape = SsudamShapes.Input,
                        )
                        Text(":", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        OutlinedTextField(
                            value = customMinute,
                            onValueChange = { customMinute = it.filter(Char::isDigit).take(2) },
                            singleLine = true,
                            modifier = Modifier.width(76.dp),
                            label = { Text("분(0-59)", fontSize = 11.sp) },
                            isError = !timeValid,
                            shape = SsudamShapes.Input,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = timeValid,
                    onClick = {
                        val cal = Calendar.getInstance(java.util.TimeZone.getTimeZone("Asia/Seoul"))
                        cal.clear()
                        cal.set(customDate.year, customDate.monthValue - 1, customDate.dayOfMonth, hInt ?: 0, mInt ?: 0)
                        if (cal.timeInMillis <= System.currentTimeMillis()) {
                            android.widget.Toast.makeText(
                                context,
                                "현재보다 늦은 시각을 선택해 주세요.",
                                android.widget.Toast.LENGTH_SHORT,
                            ).show()
                        } else {
                            onSelect(NoteDeadline(FamilyNoteExpiryOption.CUSTOM, cal.timeInMillis))
                            showCustomDialog = false
                        }
                    },
                ) {
                    Text("확인", fontWeight = FontWeight.Bold, color = SsudamColors.SagePrimary)
                }
            },
            dismissButton = {
                TextButton(onClick = { showCustomDialog = false }) {
                    Text("취소", color = SsudamColors.TextSecondary)
                }
            },
        )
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
            var page = queryFamilyNotes(status = "pending", limit = 100, offset = 0)
            val firstVersion = page?.queueVersion
            val items = page?.items.orEmpty().toMutableList()
            while (page?.hasMore == true) {
                val next = queryFamilyNotes(status = "pending", limit = 100, offset = items.size)
                if (next == null || next.queueVersion != firstVersion ||
                    next.items.isEmpty() || next.items.any { item -> items.any { it.noteId == item.noteId } }
                ) {
                    page = null
                    break
                }
                items.addAll(next.items)
                page = next
            }
            if (page == null) {
                errorMessage = "대기 메모를 불러오지 못했어요"
            } else {
                reorderDraft = items
                reorderVersion = page.queueVersion
                originalGreetingId = items.firstOrNull { it.deliverOnGreeting }?.noteId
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

    var showDeliveryOptions by remember { mutableStateOf(false) }
    var draggedNoteId by remember { mutableStateOf<String?>(null) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    val dragThresholdPx = with(LocalDensity.current) { 54.dp.toPx() }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SsudamSectionCard(
            padding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val allAuthors = AUTHOR_PRESETS + customAuthors.filterNot { it in AUTHOR_PRESETS }
                    allAuthors.forEach { author ->
                        val active = author == selectedAuthor
                        val isCustom = author !in AUTHOR_PRESETS
                        val authorStyle = authorTagStyle(author)
                        Surface(
                            shape = SsudamShapes.Tag,
                            color = if (active) authorStyle.containerColor else SsudamColors.WallWarm,
                            modifier = Modifier
                                .clip(SsudamShapes.Tag)
                                .clickable { selectedAuthor = author },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = author,
                                    fontSize = 12.5.sp,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                    color = if (active) authorStyle.contentColor else SsudamColors.TextSecondary,
                                )
                                if (active && isCustom) {
                                    Text(
                                        text = "×",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = authorStyle.contentColor,
                                        modifier = Modifier
                                            .clip(SsudamShapes.Circle)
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
                        shape = SsudamShapes.Tag,
                        color = SsudamColors.SageTint,
                        modifier = Modifier
                            .clip(SsudamShapes.Tag)
                            .clickable {
                                newAuthorInput = ""
                                showAddAuthorDialog = true
                            },
                    ) {
                        Text(
                            text = "+ 작성자",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = SsudamColors.SagePrimary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                }
                OutlinedTextField(
                    value = contentInput,
                    onValueChange = { contentInput = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = {
                        Text(
                            text = "다음 대화에서 전해 드릴 소식을 적어 주세요",
                            fontSize = 14.5.sp,
                            color = SsudamColors.TextMuted,
                        )
                    },
                    maxLines = 3,
                    shape = SsudamShapes.Input,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = SsudamColors.SagePrimary,
                        unfocusedBorderColor = SsudamColors.SubtleDivider,
                        focusedTextColor = SsudamColors.TextPrimary,
                        unfocusedTextColor = SsudamColors.TextPrimary,
                    ),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val hasCustomOption = deliverOnGreeting || selectedExpiry.option != FamilyNoteExpiryOption.NONE
                    Row(
                        modifier = Modifier
                            .clip(SsudamShapes.SecondaryButton)
                            .clickable { showDeliveryOptions = !showDeliveryOptions }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "전달 설정",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (hasCustomOption) SsudamColors.SagePrimary else SsudamColors.TextSecondary,
                        )
                        if (deliverOnGreeting) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(5.dp)
                                        .clip(CircleShape)
                                        .background(SsudamColors.Terracotta),
                                )
                                Text(
                                    text = "첫인사",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = SsudamColors.Terracotta,
                                )
                            }
                        }
                        if (selectedExpiry.option != FamilyNoteExpiryOption.NONE) {
                            SsudamTag(
                                label = selectedExpiry.option.label,
                                style = SsudamTagStyle(SsudamColors.SageTint, SsudamColors.SagePrimary),
                            )
                        }
                        ChevronIcon(
                            expanded = showDeliveryOptions,
                            tint = SsudamColors.TextSecondary,
                            size = 13.dp,
                        )
                    }
                    SsudamSmallActionButton(
                        label = if (isSubmitting) "등록 중..." else "남기기",
                        primary = true,
                        enabled = !isSubmitting && contentInput.isNotBlank(),
                        onClick = {
                            val trimmed = contentInput.trim()
                            if (trimmed.isEmpty()) return@SsudamSmallActionButton
                            submitNote(selectedAuthor, trimmed, deliverOnGreeting, selectedExpiry.iso())
                        },
                    )
                }
                AnimatedVisibility(visible = showDeliveryOptions) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(SsudamShapes.SecondaryButton)
                            .background(SsudamColors.PaperBg)
                            .padding(12.dp),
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
                                SsudamFilterChip(
                                    label = "대화 중 자연스럽게",
                                    selected = !deliverOnGreeting,
                                    accentStyle = SsudamTagStyle(SsudamColors.SageTint, SsudamColors.SagePrimary),
                                    onClick = { deliverOnGreeting = false },
                                )
                                SsudamFilterChip(
                                    label = "첫인사에 전하기",
                                    selected = deliverOnGreeting,
                                    accentStyle = SsudamTagStyle(SsudamColors.TagMedicationBg, SsudamColors.TagMedicationFg),
                                    onClick = { deliverOnGreeting = true },
                                )
                            }
                            Text(
                                text = "ⓘ 안내",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = SsudamColors.TextSecondary,
                                modifier = Modifier
                                    .clip(SsudamShapes.Tag)
                                    .clickable { showDeliveryHelpDialog = true }
                                    .padding(horizontal = 6.dp, vertical = 4.dp),
                            )
                        }
                        DeadlineSelector(selectedExpiry) { selectedExpiry = it }
                    }
                }
            }
        }

        errorMessage?.let { message ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = SsudamShapes.SecondaryButton,
                color = SsudamColors.TagMedicationBg,
            ) {
                Text(
                    text = message,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = SsudamColors.Terracotta,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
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
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (isReorderMode) {
                    Text(
                        text = "손잡이(≡)를 끌어 순서를 바꿔 주세요",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = SsudamColors.SagePrimary,
                    )
                } else {
                    FamilyNoteStatusFilter.entries.forEach { filter ->
                        SsudamFilterChip(
                            label = filter.label,
                            selected = filter == selectedStatus,
                            onClick = { onSelectedStatusChange(filter) },
                        )
                    }
                }
            }
            if (isReorderMode) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SsudamSmallActionButton(
                        label = "취소",
                        enabled = !isSavingOrder,
                        onClick = { isReorderMode = false },
                    )
                    SsudamSmallActionButton(
                        label = if (isSavingOrder) "저장 중..." else "저장",
                        primary = true,
                        enabled = !isSavingOrder && reorderDraft.isNotEmpty(),
                        onClick = {
                            val headId = reorderDraft.firstOrNull()?.noteId
                            if (originalGreetingId != null && headId != originalGreetingId) {
                                confirmDemoteGreeting = true
                            } else {
                                saveOrder(originalGreetingId)
                            }
                        },
                    )
                }
            } else if (selectedStatus == FamilyNoteStatusFilter.ALL || selectedStatus == FamilyNoteStatusFilter.PENDING) {
                SsudamSmallActionButton(
                    label = "⇅ 순서 변경",
                    enabled = !isLoading,
                    onClick = { enterReorderMode() },
                )
            }
        }

        if (isReorderMode) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(reorderDraft, key = { it.noteId }) { item ->
                    val idx = reorderDraft.indexOfFirst { it.noteId == item.noteId }
                    val isDragging = draggedNoteId == item.noteId
                    Surface(
                        modifier = Modifier
                            .zIndex(if (isDragging) 4f else 0f)
                            .graphicsLayer {
                                translationY = if (isDragging) dragOffsetY else 0f
                                shadowElevation = if (isDragging) 14f else 0f
                            }
                            .fillMaxWidth(),
                        shape = SsudamShapes.ItemCard,
                        color = if (isDragging) SsudamColors.SageTint else SsudamColors.CardSurface,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .pointerInput(item.noteId) {
                                        detectDragGestures(
                                            onDragStart = {
                                                if (!isSavingOrder) {
                                                    draggedNoteId = item.noteId
                                                    dragOffsetY = 0f
                                                }
                                            },
                                            onDragEnd = {
                                                draggedNoteId = null
                                                dragOffsetY = 0f
                                            },
                                            onDragCancel = {
                                                draggedNoteId = null
                                                dragOffsetY = 0f
                                            },
                                            onDrag = { change, dragAmount ->
                                                change.consume()
                                                if (isSavingOrder) return@detectDragGestures
                                                dragOffsetY += dragAmount.y
                                                val currentIdx = reorderDraft.indexOfFirst { it.noteId == item.noteId }
                                                if (currentIdx == -1) return@detectDragGestures
                                                if (dragOffsetY > dragThresholdPx && currentIdx < reorderDraft.lastIndex) {
                                                    val next = reorderDraft.toMutableList()
                                                    val moved = next.removeAt(currentIdx)
                                                    next.add(currentIdx + 1, moved)
                                                    reorderDraft = next
                                                    dragOffsetY -= dragThresholdPx
                                                } else if (dragOffsetY < -dragThresholdPx && currentIdx > 0) {
                                                    val next = reorderDraft.toMutableList()
                                                    val moved = next.removeAt(currentIdx)
                                                    next.add(currentIdx - 1, moved)
                                                    reorderDraft = next
                                                    dragOffsetY += dragThresholdPx
                                                }
                                            },
                                        )
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                DragHandleIcon(tint = SsudamColors.TextSecondary)
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "${idx + 1}",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = SsudamColors.SagePrimary,
                                    )
                                    SsudamTag(
                                        label = item.author,
                                        style = authorTagStyle(item.author),
                                    )
                                    if (item.noteId == originalGreetingId) {
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(5.dp)
                                                    .clip(CircleShape)
                                                    .background(SsudamColors.Terracotta),
                                            )
                                            Text(
                                                text = if (idx == 0) "첫인사 유지" else "해제 예정",
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = SsudamColors.Terracotta,
                                            )
                                        }
                                    }
                                }
                                Text(
                                    text = item.content,
                                    fontSize = 14.5.sp,
                                    maxLines = 2,
                                    color = SsudamColors.TextPrimary,
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "↑",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (idx > 0) SsudamColors.TextSecondary else SsudamColors.TextMuted.copy(alpha = 0.35f),
                                    modifier = Modifier
                                        .clip(SsudamShapes.Tag)
                                        .clickable(enabled = idx > 0 && !isSavingOrder) {
                                            val next = reorderDraft.toMutableList()
                                            val tmp = next[idx - 1]
                                            next[idx - 1] = next[idx]
                                            next[idx] = tmp
                                            reorderDraft = next
                                        }
                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                )
                                Text(
                                    text = "↓",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (idx < reorderDraft.lastIndex) SsudamColors.TextSecondary else SsudamColors.TextMuted.copy(alpha = 0.35f),
                                    modifier = Modifier
                                        .clip(SsudamShapes.Tag)
                                        .clickable(enabled = idx < reorderDraft.lastIndex && !isSavingOrder) {
                                            val next = reorderDraft.toMutableList()
                                            val tmp = next[idx + 1]
                                            next[idx + 1] = next[idx]
                                            next[idx] = tmp
                                            reorderDraft = next
                                        }
                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                )
                            }
                        }
                    }
                }
            }
        } else when {
            isLoading && notes == null -> {
                SsudamEmptyState(title = "소식을 불러오고 있어요...")
            }
            notes?.isEmpty() == true -> {
                SsudamEmptyState(
                    title = if (selectedStatus == FamilyNoteStatusFilter.ALL) "아직 남긴 소식이 없어요" else "선택한 상태의 소식이 없어요",
                    subtitle = if (selectedStatus == FamilyNoteStatusFilter.ALL) "다음 대화에서 전해 드릴 소식을 적어 주세요" else null,
                )
            }
            else -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(notes.orEmpty(), key = { it.noteId }) { item ->
                        val pending = item.status == "pending"
                        val isExpired = item.status == "expired"
                        val isGreetingPending = item.deliverOnGreeting && pending
                        Surface(
                            modifier = Modifier
                                .animateItem()
                                .fillMaxWidth(),
                            shape = SsudamShapes.ItemCard,
                            color = SsudamColors.CardSurface,
                            border = if (isGreetingPending) BorderStroke(1.dp, Color(0xFFF0D4CD)) else null,
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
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
                                        SsudamTag(
                                            label = item.author,
                                            style = authorTagStyle(item.author),
                                        )
                                        Text(
                                            text = formatNoteCreatedLabel(item.createdAt),
                                            fontSize = 12.sp,
                                            color = SsudamColors.TextMuted,
                                        )
                                    }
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
                                                        isGreetingPending -> SsudamColors.Terracotta
                                                        pending -> SsudamColors.StatusPending
                                                        else -> SsudamColors.StatusConnected
                                                    }
                                                ),
                                        )
                                        Text(
                                            text = when {
                                                isExpired -> "만료됨"
                                                isGreetingPending -> "첫인사 전달"
                                                pending -> "전달 대기"
                                                else -> "전달 완료"
                                            },
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = when {
                                                isExpired -> SsudamColors.TextMuted
                                                isGreetingPending -> SsudamColors.Terracotta
                                                pending -> SsudamColors.TagMealFg
                                                else -> SsudamColors.SagePrimary
                                            },
                                        )
                                    }
                                }
                                Text(
                                    text = item.content,
                                    fontSize = 15.5.sp,
                                    lineHeight = 23.sp,
                                    color = SsudamColors.TextPrimary,
                                )
                                val noteBottomMeta = when {
                                    isExpired -> item.expiresAt?.let { "${formatSessionTime(it)} 만료" } ?: "기한 만료"
                                    pending -> item.expiresAt?.let { "${formatSessionTime(it)}까지 전달" } ?: "전달 기한 없음"
                                    else -> item.deliveredAt?.let { "${formatSessionTime(it)} 전달" } ?: "전달 완료"
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = noteBottomMeta,
                                        fontSize = 11.5.sp,
                                        fontWeight = if (pending && item.expiresAt != null) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (pending && item.expiresAt != null) SsudamColors.SagePrimary else SsudamColors.TextMuted,
                                    )
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        if (!pending) {
                                            Text(
                                                text = "다시 전달",
                                                fontSize = 12.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (busyNoteId == null) SsudamColors.SagePrimary else SsudamColors.TextMuted,
                                                modifier = Modifier
                                                    .clip(SsudamShapes.Tag)
                                                    .clickable(enabled = busyNoteId == null) { resendTarget = item }
                                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                            )
                                        }
                                        Text(
                                            text = "삭제",
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = SsudamColors.TextMuted,
                                            modifier = Modifier
                                                .clip(SsudamShapes.Tag)
                                                .clickable(enabled = busyNoteId == null) { confirmDeleteNote = item }
                                                .padding(horizontal = 8.dp, vertical = 4.dp),
                                        )
                                    }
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
                                SsudamSmallActionButton(
                                    label = if (isLoadingMore) "불러오는 중..." else "더 보기 (${notes.orEmpty().size}/$notesTotal)",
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
                    "첫인사 소식이 맨 위에서 벗어나면 첫인사 지정이 해제되고, 새 맨 위 소식은 대화 중 자연스럽게 전해집니다.",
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

private fun formatRelativeDayLabel(targetDate: LocalDate, today: LocalDate = LocalDate.now()): String {
    val days = ChronoUnit.DAYS.between(today, targetDate)
    return when {
        days == 0L -> "오늘"
        days == -1L -> "어제"
        days in -6L..-2L -> "${-days}일 전"
        days in -13L..-7L -> "지난주"
        days in -29L..-14L -> "${-days / 7}주 전"
        days in -364L..-30L -> "${-days / 30}달 전"
        days <= -365L -> "${-days / 365}년 전"
        days == 1L -> "내일"
        days == 2L -> "모레"
        days in 3L..6L -> "${days}일 뒤"
        days in 7L..13L -> "다음 주"
        else -> "${days / 7}주 뒤"
    }
}

private fun formatNoteCreatedLabel(iso: String): String {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val zoned = runCatching {
            java.time.OffsetDateTime.parse(iso)
                .atZoneSameInstant(java.time.ZoneId.systemDefault())
        }.getOrNull()
        if (zoned != null) {
            val today = LocalDate.now()
            val targetDate = zoned.toLocalDate()
            val timePart = zoned.format(DateTimeFormatter.ofPattern("HH:mm"))
            val days = ChronoUnit.DAYS.between(today, targetDate)
            return when (days) {
                0L -> "오늘 $timePart 등록"
                -1L -> "어제 $timePart 등록"
                else -> "${zoned.format(DateTimeFormatter.ofPattern("M월 d일 HH:mm"))} 등록"
            }
        }
    }
    return "${formatSessionTime(iso)} 등록"
}

private fun formatFactRecordedTime(iso: String): String {
    val base = formatSessionTime(iso)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val localDate = runCatching {
            java.time.OffsetDateTime.parse(iso)
                .atZoneSameInstant(java.time.ZoneId.systemDefault())
                .toLocalDate()
        }.getOrNull() ?: runCatching { LocalDate.parse(iso.take(10)) }.getOrNull()
        if (localDate != null) {
            return "${formatRelativeDayLabel(localDate)} · $base"
        }
    }
    return base
}

internal fun formatFactEventAt(eventAt: String, includeRelative: Boolean = false): String {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val normalized = eventAt.trim().replace(" ", "T")
        val targetDate = runCatching { LocalDate.parse(normalized.take(10)) }.getOrNull()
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
        if (formatted != null) {
            return if (includeRelative && targetDate != null) {
                "${formatRelativeDayLabel(targetDate)} · $formatted"
            } else {
                formatted
            }
        }
    }
    return eventAt.replace("T", " ")
}

private val ROUTINE_WEEKDAY_STYLES = listOf(
    SsudamTagStyle(Color(0xFFE8EEFA), Color(0xFF395591)),
    SsudamTagStyle(Color(0xFFFCECE8), Color(0xFFB84C35)),
    SsudamTagStyle(Color(0xFFE4F2EC), Color(0xFF266352)),
    SsudamTagStyle(Color(0xFFFDF2DC), Color(0xFF9C6812)),
    SsudamTagStyle(Color(0xFFF1EAFA), Color(0xFF684499)),
    SsudamTagStyle(Color(0xFFE5F3FB), Color(0xFF226B94)),
    SsudamTagStyle(Color(0xFFFDEAF0), Color(0xFFB23D60)),
)

private val CENTERED_BADGE_TEXT_STYLE = TextStyle(
    platformStyle = PlatformTextStyle(includeFontPadding = false),
    lineHeightStyle = LineHeightStyle(
        alignment = LineHeightStyle.Alignment.Center,
        trim = LineHeightStyle.Trim.Both,
    ),
)

private fun routineWeekdayStyle(dayIndex: Int): SsudamTagStyle =
    ROUTINE_WEEKDAY_STYLES.getOrElse(dayIndex) { SsudamTagStyle(SsudamColors.TagNeutralBg, SsudamColors.TagNeutralFg) }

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
    selectedDate: LocalDate?,
    onSelectedDateChange: (LocalDate?) -> Unit,
    onOpenHistory: (LocalDate) -> Unit,
    calendarMonth: YearMonth,
    onCalendarMonthChange: (YearMonth) -> Unit,
    calendarExpanded: Boolean,
    onCalendarExpandedChange: (Boolean) -> Unit,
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
    var dayRoutineLogs by remember { mutableStateOf<List<RoutineLogItem>>(emptyList()) }
    var dayRoutineLogsDate by remember { mutableStateOf<LocalDate?>(null) }
    var calendarSummaries by remember { mutableStateOf<Map<String, CalendarDaySummary>>(emptyMap()) }
    var factsTotal by remember { mutableStateOf(0) }
    var factsHasMore by remember { mutableStateOf(false) }
    var isLoadingMore by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(false) }
    var showSearchBar by remember { mutableStateOf(false) }
    var loadSeq by remember { mutableIntStateOf(0) }
    var calendarSeq by remember { mutableIntStateOf(0) }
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
    val monthFormatter = remember { DateTimeFormatter.ofPattern("yyyy-MM") }
    val selectedDateFormatter = remember { DateTimeFormatter.ofPattern("M월 d일 (E)", Locale.KOREAN) }

    fun refreshCalendarMonth() {
        val seq = ++calendarSeq
        val targetMonth = calendarMonth.format(monthFormatter)
        scope.launch {
            val loaded = fetchCalendarMonthSummary(targetMonth)
            if (seq != calendarSeq) return@launch
            if (loaded != null) {
                calendarSummaries = loaded.associateBy { it.date }
            }
        }
    }

    fun loadFacts(append: Boolean = false) {
        val seq = ++loadSeq
        val requestCategory = selectedCategory
        val requestPeriod = selectedPeriod
        val requestDate = selectedDate
        val requestBookmarkedOnly = bookmarkedOnly
        val requestQuery = appliedQuery
        val offset = if (append) facts.orEmpty().size else 0
        if (append) {
            isLoadingMore = true
        } else {
            isLoading = true
            isLoadingMore = false
            routinesErrorMessage = null
            if (requestDate != dayRoutineLogsDate) {
                dayRoutineLogs = emptyList()
                dayRoutineLogsDate = null
            }
        }
        errorMessage = null
        scope.launch {
            val (dateFrom, dateTo) = if (requestDate != null) {
                val iso = requestDate.toString()
                iso to iso
            } else {
                resolvePeriodDateRange(requestPeriod)
            }
            val routinesRequest = if (!append) async { fetchRoutines() } else null
            val dayRequest = if (!append && requestDate != null) {
                async { fetchCalendarDayDetail(requestDate.toString()) }
            } else null
            val loadedFacts = queryMemoryFacts(
                category = requestCategory,
                limit = 20,
                offset = offset,
                dateFrom = dateFrom,
                dateTo = dateTo,
                query = requestQuery,
                bookmarkedOnly = requestBookmarkedOnly,
            )
            val loadedRoutines = routinesRequest?.await()
            val loadedDayDetail = dayRequest?.await()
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
                dayRoutineLogs = loadedDayDetail?.routineLogs.orEmpty()
                dayRoutineLogsDate = if (loadedDayDetail != null) requestDate else null
                refreshCalendarMonth()
            }
            isLoading = false
            isLoadingMore = false
        }
    }

    var lastCalendarMonth by remember { mutableStateOf<YearMonth?>(null) }
    LaunchedEffect(calendarMonth) {
        if (lastCalendarMonth == null) {
            lastCalendarMonth = calendarMonth
            return@LaunchedEffect
        }
        lastCalendarMonth = calendarMonth
        refreshCalendarMonth()
    }

    LaunchedEffect(refreshTick, selectedCategory, selectedPeriod, selectedDate, bookmarkedOnly, appliedQuery) {
        loadFacts(append = false)
    }

    val filteredFacts = facts.orEmpty()
    val routineList = routines.orEmpty()
    val todayRoutines = routineList.filter { it.enabled && isRoutineScheduledToday(it.weekdays) }
    val todayDoneCount = todayRoutines.count { it.completedToday }
    val todayWeekdayLabel = remember {
        val idx = (LocalDate.now().dayOfWeek.value - 1).coerceIn(0, ROUTINE_WEEKDAY_LABELS.lastIndex)
        ROUTINE_WEEKDAY_LABELS[idx]
    }
    var showAllRoutines by remember { mutableStateOf(false) }
    var periodMenuOpen by remember { mutableStateOf(false) }
    val displayedRoutines = if (showAllRoutines) routineList else todayRoutines.take(3)

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "routines_section") {
            SsudamSectionCard(
                padding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .animateContentSize(
                            animationSpec = spring(
                                dampingRatio = Spring.DampingRatioNoBouncy,
                                stiffness = Spring.StiffnessMediumLow,
                            ),
                        ),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = if (showAllRoutines) "모든 루틴" else "${todayWeekdayLabel}요일의 루틴",
                                fontSize = 16.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = SsudamColors.TextPrimary,
                            )
                            if (todayRoutines.isNotEmpty()) {
                                Text(
                                    text = "$todayDoneCount/${todayRoutines.size}",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = SsudamColors.SagePrimary,
                                )
                            }
                        }
                        Text(
                            text = "+ 루틴",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = SsudamColors.SagePrimary,
                            modifier = Modifier
                                .clip(SsudamShapes.SecondaryButton)
                                .clickable {
                                    editingRoutine = null
                                    routineTitleInput = ""
                                    routineTimeInput = "아침"
                                    routineWeekdaysInput = setOf(0, 1, 2, 3, 4, 5, 6)
                                    routineEnabledInput = true
                                    showRoutineDialog = true
                                }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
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
                            text = "아침 약이나 요일별 일과를 등록하면 대화할 때 챙겨 드려요",
                            fontSize = 13.5.sp,
                            lineHeight = 19.sp,
                            color = SsudamColors.TextMuted,
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            displayedRoutines.forEach { routine ->
                                val scheduledToday = isRoutineScheduledToday(routine.weekdays)
                                val weekdayLabel = formatRoutineWeekdays(routine.weekdays)
                                val isEveryDay = routine.weekdays.distinct().size == 7
                                val statusLabel = when {
                                    !routine.enabled -> "일시 중지"
                                    routine.completedToday -> "오늘 완료"
                                    !scheduledToday -> "오늘 아님"
                                    else -> null
                                }
                                val statusColor = when {
                                    !routine.enabled || !scheduledToday -> SsudamColors.Terracotta
                                    routine.completedToday -> SsudamColors.SagePrimary
                                    else -> SsudamColors.TextMuted
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 9.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    RoutineCheckCircle(
                                        checked = routine.completedToday,
                                        enabled = busyRoutineId == null && routine.enabled && scheduledToday,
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
                                            .clip(SsudamShapes.Tag)
                                            .clickable(enabled = busyRoutineId == null) {
                                                editingRoutine = routine
                                                routineTitleInput = routine.title
                                                routineTimeInput = routine.timeOfDay
                                                routineWeekdaysInput = routine.weekdays.toSet()
                                                routineEnabledInput = routine.enabled
                                                showRoutineDialog = true
                                            },
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Text(
                                            text = routine.title,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            textDecoration = if (routine.completedToday) TextDecoration.LineThrough else TextDecoration.None,
                                            color = if (!routine.enabled || routine.completedToday) {
                                                SsudamColors.TextMuted
                                            } else {
                                                SsudamColors.TextPrimary
                                            },
                                        )
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            val sortedDays = routine.weekdays.distinct().sorted()
                                            if (isEveryDay) {
                                                SsudamTag(
                                                    label = "매일",
                                                    style = SsudamTagStyle(SsudamColors.SageTint, SsudamColors.SagePrimary),
                                                )
                                            } else {
                                                Row(
                                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    sortedDays.forEach { dayIdx ->
                                                        val dayLabel = ROUTINE_WEEKDAY_LABELS.getOrNull(dayIdx) ?: return@forEach
                                                        val style = routineWeekdayStyle(dayIdx)
                                                        Box(
                                                            modifier = Modifier
                                                                .size(21.dp)
                                                                .clip(CircleShape)
                                                                .background(style.containerColor),
                                                            contentAlignment = Alignment.Center,
                                                        ) {
                                                            Text(
                                                                text = dayLabel,
                                                                fontSize = 10.5.sp,
                                                                lineHeight = 10.5.sp,
                                                                fontWeight = FontWeight.Bold,
                                                                color = style.contentColor,
                                                                textAlign = TextAlign.Center,
                                                                style = CENTERED_BADGE_TEXT_STYLE,
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                            Text(
                                                text = routine.timeOfDay,
                                                fontSize = 12.sp,
                                                color = SsudamColors.TextMuted,
                                            )
                                            if (statusLabel != null) {
                                                Text(
                                                    text = "·",
                                                    fontSize = 12.sp,
                                                    color = SsudamColors.TextMuted,
                                                )
                                                Text(
                                                    text = statusLabel,
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = statusColor,
                                                )
                                            }
                                        }
                                    }
                                    Text(
                                        text = "삭제",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = SsudamColors.TextMuted,
                                        modifier = Modifier
                                            .clip(SsudamShapes.Tag)
                                            .clickable(enabled = busyRoutineId == null) {
                                                confirmDeleteRoutine = routine
                                            }
                                            .padding(horizontal = 6.dp, vertical = 4.dp),
                                    )
                                }
                            }
                        }
                    }
                    if (routineList.size > todayRoutines.size) {
                        Text(
                            text = if (showAllRoutines) "${todayWeekdayLabel}요일만 보기" else "모든 루틴 ${routineList.size}개 보기 ›",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = SsudamColors.TextSecondary,
                            modifier = Modifier
                                .clip(SsudamShapes.Tag)
                                .clickable { showAllRoutines = !showAllRoutines }
                                .padding(vertical = 4.dp),
                        )
                    }
                }
            }
        }

        item(key = "facts_header") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (selectedDate != null) {
                            selectedDate.format(selectedDateFormatter)
                        } else {
                            "일정·안부 기록"
                        },
                        fontSize = 16.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = SsudamColors.TextPrimary,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 2.dp),
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SsudamIconButton(
                            contentDescription = if (calendarExpanded) "달력 닫기" else "달력 열기",
                            active = calendarExpanded,
                            onClick = { onCalendarExpandedChange(!calendarExpanded) },
                        ) {
                            CalendarOutlineIcon(
                                tint = if (calendarExpanded) {
                                    SsudamColors.SagePrimary
                                } else {
                                    SsudamColors.TextSecondary
                                },
                            )
                        }
                        SsudamIconButton(
                            contentDescription = "중요만 보기",
                            active = bookmarkedOnly,
                            onClick = { onBookmarkedOnlyChange(!bookmarkedOnly) },
                        ) {
                            StarIcon(
                                filled = bookmarkedOnly,
                                tint = if (bookmarkedOnly) SsudamColors.TagBookmarkFg else SsudamColors.TextSecondary,
                            )
                        }
                        SsudamIconButton(
                            contentDescription = "검색",
                            active = showSearchBar || appliedQuery.isNotEmpty(),
                            onClick = { showSearchBar = !showSearchBar },
                        ) {
                            SearchIcon(
                                tint = if (showSearchBar || appliedQuery.isNotEmpty()) {
                                    SsudamColors.SagePrimary
                                } else {
                                    SsudamColors.TextSecondary
                                },
                            )
                        }
                        SsudamSmallActionButton(
                            label = "+ 일정",
                            enabled = busyFactId == null,
                            onClick = {
                                editingFact = null
                                editCategory = "schedule"
                                editContent = ""
                                editStatus = "예정"
                                editDateStr = (selectedDate ?: if (calendarMonth == YearMonth.now()) LocalDate.now() else calendarMonth.atDay(1)).toString()
                                editTimeTbd = true
                                editHourInput = "10"
                                editMinuteInput = "00"
                                editPlace = ""
                                showFactDialog = true
                            },
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FACT_FILTER_OPTIONS.forEach { (categoryKey, label) ->
                        SsudamFilterChip(
                            label = label,
                            selected = categoryKey == selectedCategory,
                            accentStyle = categoryKey?.let { categoryTagStyle(it) },
                            onClick = { onSelectedCategoryChange(categoryKey) },
                        )
                    }
                    if ((selectedDate != null && !calendarExpanded) || selectedPeriod != HistoryPeriodFilter.ALL || bookmarkedOnly || appliedQuery.isNotEmpty()) {
                        Text(
                            text = "초기화",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = SsudamColors.TextMuted,
                            modifier = Modifier
                                .clip(SsudamShapes.Tag)
                                .clickable {
                                    onSelectedDateChange(null)
                                    onSelectedPeriodChange(HistoryPeriodFilter.ALL)
                                    onBookmarkedOnlyChange(false)
                                    onSelectedCategoryChange(null)
                                    onSearchInputChange("")
                                    onAppliedQueryChange("")
                                }
                                .padding(horizontal = 6.dp, vertical = 6.dp),
                        )
                    }
                }
                AnimatedVisibility(visible = calendarExpanded) {
                    InlineCaregiverCalendarCard(
                        currentMonth = calendarMonth,
                        selectedDate = selectedDate,
                        daySummaries = calendarSummaries,
                        expanded = true,
                        onMonthChange = onCalendarMonthChange,
                        onSelectDate = onSelectedDateChange,
                        onToggleExpanded = { onCalendarExpandedChange(false) },
                        mode = CalendarDisplayMode.FACTS,
                    )
                }
                AnimatedVisibility(visible = showSearchBar || appliedQuery.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                                        color = SsudamColors.TextMuted,
                                    )
                                },
                                shape = SsudamShapes.Input,
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = SsudamColors.SagePrimary,
                                    unfocusedBorderColor = SsudamColors.SubtleDivider,
                                    focusedContainerColor = SsudamColors.CardSurface,
                                    unfocusedContainerColor = SsudamColors.CardSurface,
                                    focusedTextColor = SsudamColors.TextPrimary,
                                    unfocusedTextColor = SsudamColors.TextPrimary,
                                ),
                            )
                            SsudamSmallActionButton(
                                label = "검색",
                                primary = true,
                                onClick = { onAppliedQueryChange(searchInput.trim()) },
                            )
                            if (appliedQuery.isNotEmpty() || searchInput.isNotEmpty()) {
                                Text(
                                    text = "초기화",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = SsudamColors.TextSecondary,
                                    modifier = Modifier
                                        .clip(SsudamShapes.Tag)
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
            }
        }

        if (selectedDate != null && selectedDate != LocalDate.now() && dayRoutineLogsDate == selectedDate && dayRoutineLogs.isNotEmpty()) {
            item(key = "selected_day_routine_logs") {
                SsudamSectionCard(
                    padding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "${selectedDate.format(selectedDateFormatter)} 완료한 루틴",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = SsudamColors.TextPrimary,
                        )
                        dayRoutineLogs.forEach { log ->
                            val sourceLabel = when (log.source) {
                                "voice" -> "대화 확인"
                                "caregiver" -> "보호자 체크"
                                else -> "기록"
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "✓ ${log.title}",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = SsudamColors.SagePrimary,
                                )
                                SsudamTag(
                                    label = "${log.timeOfDay} · $sourceLabel",
                                    style = SsudamTagStyle(SsudamColors.SageTint, SsudamColors.SagePrimary),
                                )
                            }
                        }
                    }
                }
            }
        }

        errorMessage?.let { message ->
            item(key = "facts_error") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = SsudamShapes.SecondaryButton,
                    color = SsudamColors.TagMedicationBg,
                ) {
                    Text(
                        text = message,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = SsudamColors.Terracotta,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                }
            }
        }

        when {
            isLoading && facts == null -> {
                item(key = "facts_loading") {
                    SsudamEmptyState(title = "기록을 불러오고 있어요...")
                }
            }
            filteredFacts.isEmpty() -> {
                item(key = "facts_empty") {
                    val isUnfiltered = selectedCategory == null && selectedDate == null &&
                        selectedPeriod == HistoryPeriodFilter.ALL && !bookmarkedOnly && appliedQuery.isBlank()
                    SsudamEmptyState(
                        title = if (isUnfiltered) "아직 정리된 일정·안부가 없어요" else "선택한 조건의 기록이 없어요",
                        subtitle = if (isUnfiltered) "대화를 나누거나 '+ 일정 추가'로 직접 등록해 보세요" else null,
                    )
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
                        "예정" -> SsudamColors.TagMealFg
                        else -> SsudamColors.TextMuted
                    }
                    val urgencyBadge = resolveEventUrgencyBadge(item.eventAt, item.status)
                    Surface(
                        modifier = Modifier
                            .animateItem()
                            .fillMaxWidth(),
                        shape = SsudamShapes.ItemCard,
                        color = SsudamColors.CardSurface,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .clip(SsudamShapes.Circle)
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
                                                        refreshCalendarMonth()
                                                    }
                                                    busyFactId = null
                                                }
                                            }
                                            .padding(3.dp),
                                    ) {
                                        StarIcon(
                                            filled = item.isBookmarked,
                                            tint = if (item.isBookmarked) SsudamColors.TagBookmarkFg else SsudamColors.TextMuted,
                                            size = 17.dp,
                                        )
                                    }
                                    SsudamTag(
                                        label = factCategoryLabel(item.category),
                                        style = categoryTagStyle(item.category),
                                    )
                                    if (urgencyBadge != null) {
                                        SsudamTag(
                                            label = urgencyBadge.label,
                                            style = SsudamTagStyle(urgencyBadge.containerColor, urgencyBadge.textColor),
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
                            Text(
                                text = item.content,
                                fontSize = 15.5.sp,
                                lineHeight = 23.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = SsudamColors.TextPrimary,
                            )
                            val metaParts = buildList {
                                item.eventAt?.takeIf { it.isNotBlank() }?.let {
                                    add(formatFactEventAt(it, includeRelative = urgencyBadge == null))
                                }
                                item.place?.takeIf { it.isNotBlank() }?.let { add(it) }
                            }
                            if (metaParts.isNotEmpty()) {
                                Text(
                                    text = metaParts.joinToString(" · "),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = SsudamColors.SagePrimary,
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = formatFactRecordedTime(item.updatedAt),
                                    fontSize = 11.5.sp,
                                    color = SsudamColors.TextMuted,
                                )
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "수정",
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (busyFactId == null) SsudamColors.SagePrimary else SsudamColors.TextMuted,
                                        modifier = Modifier
                                            .clip(SsudamShapes.Tag)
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
                                            .padding(horizontal = 6.dp, vertical = 4.dp),
                                    )
                                    Text(
                                        text = "삭제",
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = SsudamColors.TextMuted,
                                        modifier = Modifier
                                            .clip(SsudamShapes.Tag)
                                            .clickable(enabled = busyFactId == null) {
                                                confirmDeleteFact = item
                                            }
                                            .padding(horizontal = 6.dp, vertical = 4.dp),
                                    )
                                }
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
                            SsudamSmallActionButton(
                                label = if (isLoadingMore) "불러오는 중..." else "더 보기 (${filteredFacts.size}/$factsTotal)",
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
                                val dayStyle = routineWeekdayStyle(dayIndex)
                                Surface(
                                    modifier = Modifier
                                        .size(30.dp)
                                        .clip(CircleShape)
                                        .clickable(enabled = busyRoutineId == null) {
                                            routineWeekdaysInput = if (selected) {
                                                routineWeekdaysInput - dayIndex
                                            } else {
                                                routineWeekdaysInput + dayIndex
                                            }
                                        },
                                    shape = CircleShape,
                                    color = if (selected) dayStyle.contentColor else dayStyle.containerColor.copy(alpha = 0.55f),
                                    border = if (selected) null else BorderStroke(1.dp, dayStyle.contentColor.copy(alpha = 0.22f)),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            text = label,
                                            fontSize = 12.sp,
                                            lineHeight = 12.sp,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                                            color = if (selected) Color.White else dayStyle.contentColor,
                                            textAlign = TextAlign.Center,
                                            style = CENTERED_BADGE_TEXT_STYLE,
                                        )
                                    }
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
                    text = "\"${targetDeleteRoutine.title}\" 루틴과 과거 완료 이력이 함께 삭제됩니다.",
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

private data class TutorialSlide(
    val sectionLabel: String,
    val title: String,
    val description: String,
)

private val CAREGIVER_TUTORIAL_SLIDES = listOf(
    TutorialSlide(
        sectionLabel = "메인 화면",
        title = "안경으로 편하게 말해요",
        description = "안경 옆을 두 번 톡톡 누르거나 화면의 말걸기 버튼으로 바로 대화를 시작해요.",
    ),
    TutorialSlide(
        sectionLabel = "메모 탭",
        title = "가족 메모를 대신 전해요",
        description = "남겨 둔 메모는 다음 대화에서 쓰담이 자연스럽게 안내해요. 기한과 순서도 정할 수 있어요.",
    ),
    TutorialSlide(
        sectionLabel = "안부·일정 탭",
        title = "하루 일과와 일정을 챙겨요",
        description = "매일 챙길 약과 루틴은 위에서 바로 체크하고, 달력을 열어 날짜별 일정을 확인해요.",
    ),
    TutorialSlide(
        sectionLabel = "지난 이야기 탭",
        title = "지난 이야기를 모아봐요",
        description = "대화가 끝나면 한 줄 요약으로 정리돼요. 중요한 대화는 별표로 따로 모아볼 수 있어요.",
    ),
)

@Composable
private fun CaregiverTutorialDialog(
    initialPage: Int = 0,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val startPage = initialPage.coerceIn(0, CAREGIVER_TUTORIAL_SLIDES.lastIndex)
    val pagerState = rememberPagerState(initialPage = startPage) { CAREGIVER_TUTORIAL_SLIDES.size }
    val isLast = pagerState.currentPage == CAREGIVER_TUTORIAL_SLIDES.lastIndex
    val currentSlide = CAREGIVER_TUTORIAL_SLIDES[pagerState.currentPage]

    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            shape = RoundedCornerShape(28.dp),
            color = SsudamColors.CardSurface,
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 22.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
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
                            text = currentSlide.sectionLabel,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = SsudamColors.SagePrimary,
                        )
                        Text(
                            text = "${pagerState.currentPage + 1}/${CAREGIVER_TUTORIAL_SLIDES.size}",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = SsudamColors.TextMuted,
                        )
                    }
                    Text(
                        text = "닫기",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = SsudamColors.TextSecondary,
                        modifier = Modifier
                            .clip(SsudamShapes.Tag)
                            .clickable(onClick = onDismiss)
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                    )
                }

                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier.fillMaxWidth(),
                    pageSpacing = 14.dp,
                ) { page ->
                    val slide = CAREGIVER_TUTORIAL_SLIDES[page]
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(152.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .background(SsudamColors.CaregiverBg)
                                .padding(16.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            TutorialVisualPreview(page = page)
                        }
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = slide.title,
                                fontSize = 19.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = SsudamColors.TextPrimary,
                                textAlign = TextAlign.Center,
                            )
                            Text(
                                text = slide.description,
                                fontSize = 14.sp,
                                lineHeight = 21.sp,
                                color = SsudamColors.TextSecondary,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        CAREGIVER_TUTORIAL_SLIDES.indices.forEach { idx ->
                            val selected = idx == pagerState.currentPage
                            Box(
                                modifier = Modifier
                                    .size(width = if (selected) 20.dp else 6.dp, height = 6.dp)
                                    .clip(CircleShape)
                                    .background(if (selected) SsudamColors.SagePrimary else SsudamColors.SubtleDivider),
                            )
                        }
                    }
                }

                Surface(
                    shape = SsudamShapes.PrimaryButton,
                    color = SsudamColors.SagePrimary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(SsudamShapes.PrimaryButton)
                        .clickable {
                            if (isLast) {
                                onDismiss()
                            } else {
                                scope.launch {
                                    pagerState.animateScrollToPage(pagerState.currentPage + 1)
                                }
                            }
                        },
                ) {
                    Text(
                        text = if (isLast) "시작하기" else "다음",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(vertical = 13.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun TutorialVisualPreview(page: Int) {
    when (page) {
        0 -> {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SsudamAvatarBadge(size = 54.dp)
                Surface(
                    shape = SsudamShapes.Capsule,
                    color = SsudamColors.CardSurface,
                ) {
                    Text(
                        text = "\"오늘 아침 약은 드셨어요?\"",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = SsudamColors.TextPrimary,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
            }
        }
        1 -> {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = SsudamShapes.ItemCard,
                    color = SsudamColors.CardSurface,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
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
                                SsudamTag(
                                    label = "딸",
                                    style = SsudamTagStyle(SsudamColors.AuthorDaughterBg, SsudamColors.AuthorDaughterFg),
                                )
                                SsudamTag(
                                    label = "오늘까지",
                                    style = SsudamTagStyle(SsudamColors.SageTint, SsudamColors.SagePrimary),
                                )
                            }
                            Text(
                                text = "저녁에 7시쯤 들를게요",
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = SsudamColors.TextPrimary,
                            )
                        }
                        DragHandleIcon(tint = SsudamColors.TextMuted, size = 16.dp)
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    SsudamTag(
                        label = "다음 대화에서 자동 전달",
                        style = SsudamTagStyle(SsudamColors.SageTint, SsudamColors.SagePrimary),
                    )
                }
            }
        }
        2 -> {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = SsudamShapes.ItemCard,
                    color = SsudamColors.CardSurface,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RoutineCheckCircle(checked = true, enabled = false, onClick = {})
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "아침 혈압약",
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = SsudamColors.TextMuted,
                                textDecoration = TextDecoration.LineThrough,
                            )
                            Text(
                                text = "매일 · 아침 · 오늘 완료",
                                fontSize = 11.5.sp,
                                color = SsudamColors.SagePrimary,
                            )
                        }
                    }
                }
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = SsudamShapes.ItemCard,
                    color = SsudamColors.CardSurface,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            SsudamTag(
                                label = "일정",
                                style = categoryTagStyle("schedule"),
                            )
                            Text(
                                text = "오전 10시 내과 진료",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = SsudamColors.TextPrimary,
                            )
                        }
                        CalendarOutlineIcon(tint = SsudamColors.SagePrimary, size = 16.dp)
                    }
                }
            }
        }
        else -> {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = SsudamShapes.ItemCard,
                color = SsudamColors.CardSurface,
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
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
                            StarIcon(filled = true, tint = SsudamColors.TagBookmarkFg, size = 15.dp)
                            Text(
                                text = "14:07",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = SsudamColors.TextSecondary,
                            )
                        }
                        Text(
                            text = "대화 3번",
                            fontSize = 11.5.sp,
                            color = SsudamColors.TextMuted,
                        )
                    }
                    Text(
                        text = "점심으로 된장찌개를 드셨고, 내일 병원 일정도 잘 기억하고 계셨어요.",
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = SsudamColors.TextPrimary,
                    )
                }
            }
        }
    }
}
