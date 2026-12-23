package com.example.smartglassescompanion

import android.os.Build
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch

internal fun formatSessionTime(iso: String): String {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val formatted = runCatching {
            OffsetDateTime.parse(iso)
                .atZoneSameInstant(ZoneId.systemDefault())
                .format(DateTimeFormatter.ofPattern("M월 d일 HH:mm"))
        }.getOrNull()
        if (formatted != null) return formatted
    }
    return iso.take(16).replace("T", " ")
}

@Composable
internal fun HistoryPillButton(
    label: String,
    containerColor: Color,
    contentColor: Color,
    elevated: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = if (enabled) containerColor else containerColor.copy(alpha = 0.55f),
        border = if (elevated) BorderStroke(1.dp, Color(0xFFE6E2D8)) else null,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (enabled) contentColor else contentColor.copy(alpha = 0.6f),
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SessionHistoryScreen(
    onClose: () -> Unit,
    embedded: Boolean = false,
    refreshTick: Int = 0,
    onDetailOpenChange: (Boolean) -> Unit = {},
    selectedDate: LocalDate? = null,
    onSelectedDateChange: ((LocalDate?) -> Unit)? = null,
    selectedPeriod: HistoryPeriodFilter? = null,
    onSelectedPeriodChange: ((HistoryPeriodFilter) -> Unit)? = null,
    bookmarkedOnly: Boolean? = null,
    onBookmarkedOnlyChange: ((Boolean) -> Unit)? = null,
    searchInput: String? = null,
    onSearchInputChange: ((String) -> Unit)? = null,
    appliedQuery: String? = null,
    onAppliedQueryChange: ((String) -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    var localDate by remember { mutableStateOf<LocalDate?>(null) }
    val activeDate = if (onSelectedDateChange != null) selectedDate else localDate
    val updateDate: (LocalDate?) -> Unit = { value ->
        if (onSelectedDateChange != null) onSelectedDateChange(value) else localDate = value
    }
    var periodMenuOpen by remember { mutableStateOf(false) }
    var showCalendar by remember { mutableStateOf(false) }
    var calendarMonth by remember { mutableStateOf(YearMonth.now()) }
    var calendarSummaries by remember { mutableStateOf<Map<String, CalendarDaySummary>>(emptyMap()) }
    var calendarSeq by remember { mutableIntStateOf(0) }
    val monthFormatter = remember { DateTimeFormatter.ofPattern("yyyy-MM") }
    val shortDateFormatter = remember { DateTimeFormatter.ofPattern("M월 d일", Locale.KOREAN) }
    var sessions by remember { mutableStateOf<List<SessionSummaryItem>?>(null) }
    var localPeriod by remember { mutableStateOf(HistoryPeriodFilter.ALL) }
    var localBookmarkedOnly by remember { mutableStateOf(false) }
    var localSearchInput by remember { mutableStateOf("") }
    var localAppliedQuery by remember { mutableStateOf("") }
    val activePeriod = selectedPeriod ?: localPeriod
    val activeBookmarkedOnly = bookmarkedOnly ?: localBookmarkedOnly
    val activeSearchInput = searchInput ?: localSearchInput
    val activeAppliedQuery = appliedQuery ?: localAppliedQuery
    val updatePeriod: (HistoryPeriodFilter) -> Unit = { next ->
        if (onSelectedPeriodChange != null) onSelectedPeriodChange(next) else localPeriod = next
    }
    val updateBookmarkedOnly: (Boolean) -> Unit = { next ->
        if (onBookmarkedOnlyChange != null) onBookmarkedOnlyChange(next) else localBookmarkedOnly = next
    }
    val updateSearchInput: (String) -> Unit = { next ->
        if (onSearchInputChange != null) onSearchInputChange(next) else localSearchInput = next
    }
    val updateAppliedQuery: (String) -> Unit = { next ->
        if (onAppliedQueryChange != null) onAppliedQueryChange(next) else localAppliedQuery = next
    }
    var sessionsTotal by remember { mutableStateOf(0) }
    var sessionsHasMore by remember { mutableStateOf(false) }
    var isLoadingMore by remember { mutableStateOf(false) }
    var loadSeq by remember { mutableIntStateOf(0) }
    var busyBookmarkId by remember { mutableStateOf<String?>(null) }
    var showSearchBar by remember { mutableStateOf(false) }
    var selectedDetail by remember { mutableStateOf<SessionDetail?>(null) }
    var isLoading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var confirmDeleteId by remember { mutableStateOf<String?>(null) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var confirmBatchDelete by remember { mutableStateOf(false) }
    var isDeleting by remember { mutableStateOf(false) }
    val selectionMode = selectedIds.isNotEmpty()

    fun loadSessions(append: Boolean = false) {
        val seq = ++loadSeq
        val requestPeriod = activePeriod
        val requestBookmarkedOnly = activeBookmarkedOnly
        val requestQuery = activeAppliedQuery
        val offset = if (append) sessions.orEmpty().size else 0
        if (append) {
            isLoadingMore = true
        } else {
            isLoading = true
            isLoadingMore = false
        }
        errorMessage = null
        scope.launch {
            val (dateFrom, dateTo) = activeDate?.toString()?.let { it to it } ?: resolvePeriodDateRange(requestPeriod)
            val loaded = queryServerSessions(
                limit = 20,
                offset = offset,
                dateFrom = dateFrom,
                dateTo = dateTo,
                query = requestQuery,
                bookmarkedOnly = requestBookmarkedOnly,
            )
            if (seq != loadSeq) return@launch
            if (loaded == null) {
                errorMessage = "이야기 목록을 불러오지 못했어요"
            } else {
                sessions = if (append) {
                    (sessions.orEmpty() + loaded.items).distinctBy { it.sessionId }
                } else {
                    loaded.items
                }
                sessionsTotal = loaded.total
                sessionsHasMore = loaded.hasMore
            }
            isLoading = false
            isLoadingMore = false
        }
    }

    LaunchedEffect(refreshTick, activePeriod, activeDate, activeBookmarkedOnly, activeAppliedQuery) {
        selectedIds = emptySet()
        loadSessions(append = false)
    }

    LaunchedEffect(calendarMonth, refreshTick) {
        val seq = ++calendarSeq
        val loaded = fetchCalendarMonthSummary(calendarMonth.format(monthFormatter))
        if (seq != calendarSeq) return@LaunchedEffect
        if (loaded != null) {
            calendarSummaries = loaded.associateBy { it.date }
        }
    }

    LaunchedEffect(selectedDetail != null) {
        onDetailOpenChange(selectedDetail != null)
    }

    BackHandler(enabled = selectionMode && selectedDetail == null) {
        selectedIds = emptySet()
    }
    BackHandler(enabled = selectedDetail != null) {
        selectedDetail = null
    }

    val containerModifier = if (embedded) {
        Modifier.fillMaxSize()
    } else {
        Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(horizontal = 20.dp, vertical = 14.dp)
    }

    AnimatedContent(
        targetState = selectedDetail,
        contentKey = { it?.sessionId },
        label = "historyDetail",
        transitionSpec = {
            if (targetState != null) {
                (slideInHorizontally(tween(220)) { it / 6 } + fadeIn(tween(200))) togetherWith
                    fadeOut(tween(150))
            } else {
                fadeIn(tween(180)) togetherWith
                    (slideOutHorizontally(tween(200)) { it / 6 } + fadeOut(tween(150)))
            }
        },
    ) { detail ->
    Column(
        modifier = containerModifier,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (detail == null) {
            if (!embedded) {
                SsudamTopBar(
                    title = "지난 이야기",
                    onBack = onClose,
                ) {
                    SsudamIconButton(
                        contentDescription = "새로고침",
                        enabled = !isLoading,
                        onClick = { loadSessions() },
                    ) {
                        RefreshIcon(tint = SsudamColors.TextPrimary)
                    }
                }
            }

            AnimatedVisibility(visible = selectionMode) {
                val allIds = sessions.orEmpty().map { it.sessionId }.toSet()
                val allSelected = allIds.isNotEmpty() && selectedIds.containsAll(allIds)
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = SsudamColors.SageTint,
                    border = BorderStroke(1.dp, Color(0xFFD2E2DA)),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${selectedIds.size}개 선택됨",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = SsudamColors.SagePrimary,
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = if (allSelected) "선택 해제" else "불러온 항목 선택",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = SsudamColors.SagePrimary,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable(enabled = !isDeleting) {
                                        selectedIds = if (allSelected) emptySet() else allIds
                                    }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                            Text(
                                text = "취소",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = SsudamColors.TextSecondary,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable(enabled = !isDeleting) {
                                        selectedIds = emptySet()
                                    }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                            Text(
                                text = "삭제",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = SsudamColors.Terracotta,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable(enabled = !isDeleting) {
                                        confirmBatchDelete = true
                                    }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
            }

            val hasActiveFilter = activeDate != null ||
                activePeriod != HistoryPeriodFilter.ALL ||
                activeBookmarkedOnly ||
                activeAppliedQuery.isNotEmpty()
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box {
                            val periodLabel = when {
                                activeDate != null -> activeDate.format(shortDateFormatter)
                                activePeriod == HistoryPeriodFilter.ALL -> "전체 기간"
                                else -> activePeriod.label
                            }
                            val periodActive = activeDate != null || activePeriod != HistoryPeriodFilter.ALL
                            Surface(
                                shape = SsudamShapes.Capsule,
                                color = if (periodActive) SsudamColors.SageTint else SsudamColors.CardSurface,
                                border = if (periodActive) BorderStroke(1.dp, SsudamColors.SagePrimary) else BorderStroke(1.dp, SsudamColors.SubtleDivider),
                                modifier = Modifier
                                    .clip(SsudamShapes.Capsule)
                                    .clickable { periodMenuOpen = true },
                            ) {
                                Text(
                                    text = "$periodLabel ▾",
                                    fontSize = 13.sp,
                                    fontWeight = if (periodActive) FontWeight.Bold else FontWeight.Medium,
                                    color = if (periodActive) SsudamColors.SagePrimary else SsudamColors.TextPrimary,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                )
                            }
                            DropdownMenu(expanded = periodMenuOpen, onDismissRequest = { periodMenuOpen = false }) {
                                HistoryPeriodFilter.entries.forEach { period ->
                                    DropdownMenuItem(
                                        text = { Text(if (period == HistoryPeriodFilter.ALL) "전체 기간" else period.label) },
                                        onClick = {
                                            updateDate(null)
                                            updatePeriod(period)
                                            periodMenuOpen = false
                                        },
                                    )
                                }
                            }
                        }
                        SsudamFilterChip(
                            label = if (activeBookmarkedOnly) "★ 중요만" else "★ 중요",
                            selected = activeBookmarkedOnly,
                            accentStyle = SsudamTagStyle(SsudamColors.TagBookmarkBg, SsudamColors.TagBookmarkFg),
                            onClick = { updateBookmarkedOnly(!activeBookmarkedOnly) },
                        )
                        if (hasActiveFilter) {
                            Text(
                                text = "초기화",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = SsudamColors.TextMuted,
                                modifier = Modifier
                                    .clip(SsudamShapes.Tag)
                                    .clickable {
                                        updateDate(null)
                                        updatePeriod(HistoryPeriodFilter.ALL)
                                        updateBookmarkedOnly(false)
                                        updateSearchInput("")
                                        updateAppliedQuery("")
                                    }
                                    .padding(horizontal = 6.dp, vertical = 6.dp),
                            )
                        }
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SsudamIconButton(
                            contentDescription = if (showCalendar) "달력 닫기" else "달력 열기",
                            active = showCalendar,
                            onClick = { showCalendar = !showCalendar },
                        ) {
                            CalendarOutlineIcon(
                                tint = if (showCalendar) {
                                    SsudamColors.SagePrimary
                                } else {
                                    SsudamColors.TextSecondary
                                },
                            )
                        }
                        SsudamIconButton(
                            contentDescription = "검색",
                            active = showSearchBar || activeAppliedQuery.isNotEmpty(),
                            onClick = { showSearchBar = !showSearchBar },
                        ) {
                            SearchIcon(
                                tint = if (showSearchBar || activeAppliedQuery.isNotEmpty()) {
                                    SsudamColors.SagePrimary
                                } else {
                                    SsudamColors.TextSecondary
                                },
                            )
                        }
                    }
                }
                AnimatedVisibility(visible = showCalendar) {
                    InlineCaregiverCalendarCard(
                        currentMonth = calendarMonth,
                        selectedDate = activeDate,
                        daySummaries = calendarSummaries,
                        expanded = true,
                        onMonthChange = { nextMonth ->
                            calendarMonth = nextMonth
                            if (activeDate != null) {
                                updateDate(nextMonth.atDay(activeDate.dayOfMonth.coerceAtMost(nextMonth.lengthOfMonth())))
                            }
                        },
                        onSelectDate = { date ->
                            updateDate(date)
                            if (date != null) {
                                updatePeriod(HistoryPeriodFilter.ALL)
                            }
                        },
                        onToggleExpanded = { showCalendar = false },
                        mode = CalendarDisplayMode.HISTORY,
                    )
                }
                AnimatedVisibility(visible = showSearchBar || activeAppliedQuery.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = activeSearchInput,
                            onValueChange = { updateSearchInput(it.replace("\n", "")) },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                            placeholder = {
                                Text(
                                    text = "대화 요약 검색",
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
                            onClick = { updateAppliedQuery(activeSearchInput.trim()) },
                        )
                        if (activeAppliedQuery.isNotEmpty() || activeSearchInput.isNotEmpty()) {
                            Text(
                                text = "초기화",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = SsudamColors.TextSecondary,
                                modifier = Modifier
                                    .clip(SsudamShapes.Tag)
                                    .clickable {
                                        updateSearchInput("")
                                        updateAppliedQuery("")
                                    }
                                    .padding(horizontal = 6.dp, vertical = 6.dp),
                            )
                        }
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

            when {
                isLoading && sessions == null -> {
                    SsudamEmptyState(title = "이야기를 불러오고 있어요...")
                }
                sessions?.isEmpty() == true -> {
                    SsudamEmptyState(
                        title = if (activeDate == null && activePeriod == HistoryPeriodFilter.ALL && !activeBookmarkedOnly && activeAppliedQuery.isBlank()) {
                            "아직 담긴 이야기가 없어요"
                        } else {
                            "선택한 조건의 이야기가 없어요"
                        },
                        subtitle = if (activeDate == null && activePeriod == HistoryPeriodFilter.ALL && !activeBookmarkedOnly && activeAppliedQuery.isBlank()) {
                            "오늘 첫 이야기를 나눠 볼까요?"
                        } else null,
                    )
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        sessions.orEmpty().groupBy { session ->
                            formatSessionTime(session.startedAt).substringBeforeLast(" ")
                        }.forEach { (date, dailySessions) ->
                            item(key = "history_day_$date") {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 6.dp, start = 2.dp, end = 2.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = date,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = SsudamColors.TextPrimary,
                                    )
                                    Text(
                                        text = "${dailySessions.size}건",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = SsudamColors.TextMuted,
                                    )
                                }
                            }
                            items(dailySessions, key = { it.sessionId }) { item ->
                            val isSelected = item.sessionId in selectedIds
                            val cardBg by animateColorAsState(
                                targetValue = if (isSelected) SsudamColors.SageTint else SsudamColors.CardSurface,
                                animationSpec = tween(160),
                                label = "historyCardBg",
                            )
                            val cardBorder by animateColorAsState(
                                targetValue = if (isSelected) SsudamColors.SagePrimary else Color(0xFFE6E2D8),
                                animationSpec = tween(160),
                                label = "historyCardBorder",
                            )
                            Surface(
                                modifier = Modifier
                                    .animateItem()
                                    .fillMaxWidth()
                                    .clip(SsudamShapes.ItemCard)
                                    .combinedClickable(
                                        enabled = !isDeleting,
                                        onLongClick = {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            selectedIds = if (isSelected) {
                                                selectedIds - item.sessionId
                                            } else {
                                                selectedIds + item.sessionId
                                            }
                                        },
                                        onClick = {
                                            if (selectionMode) {
                                                selectedIds = if (isSelected) {
                                                    selectedIds - item.sessionId
                                                } else {
                                                    selectedIds + item.sessionId
                                                }
                                            } else {
                                                scope.launch {
                                                    isLoading = true
                                                    errorMessage = null
                                                    val loaded = fetchServerSessionDetail(item.sessionId)
                                                    if (loaded == null) {
                                                        errorMessage = "이야기 상세를 불러오지 못했어요"
                                                    } else {
                                                        selectedDetail = loaded
                                                    }
                                                    isLoading = false
                                                }
                                            }
                                        },
                                    ),
                                shape = SsudamShapes.ItemCard,
                                color = cardBg,
                                border = when {
                                    isSelected -> BorderStroke(1.5.dp, SsudamColors.SagePrimary)
                                    item.isBookmarked -> BorderStroke(1.dp, Color(0xFFEDD99B))
                                    else -> null
                                },
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.Top,
                                ) {
                                    AnimatedVisibility(visible = selectionMode) {
                                        Box(
                                            modifier = Modifier
                                                .padding(top = 2.dp)
                                                .size(20.dp)
                                                .clip(CircleShape)
                                                .then(
                                                    if (isSelected) {
                                                        Modifier.background(SsudamColors.SagePrimary)
                                                    } else {
                                                        Modifier.border(1.5.dp, Color(0xFFC5C0B5), CircleShape)
                                                    }
                                                ),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            if (isSelected) {
                                                Canvas(modifier = Modifier.size(11.dp)) {
                                                    val path = Path().apply {
                                                        moveTo(size.width * 0.14f, size.height * 0.52f)
                                                        lineTo(size.width * 0.42f, size.height * 0.80f)
                                                        lineTo(size.width * 0.88f, size.height * 0.24f)
                                                    }
                                                    drawPath(
                                                        path = path,
                                                        color = Color.White,
                                                        style = Stroke(
                                                            width = 1.9.dp.toPx(),
                                                            cap = StrokeCap.Round,
                                                            join = StrokeJoin.Round,
                                                        ),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            val hasSummary = item.summary.isNotBlank()
                                            Row(
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .clip(SsudamShapes.Circle)
                                                        .clickable(enabled = !selectionMode && !isDeleting && busyBookmarkId == null) {
                                                            scope.launch {
                                                                busyBookmarkId = item.sessionId
                                                                errorMessage = null
                                                                val updated = setSessionBookmarked(item.sessionId, !item.isBookmarked)
                                                                if (updated == null) {
                                                                    errorMessage = "중요 표시를 바꾸지 못했어요"
                                                                } else if (activeBookmarkedOnly && !updated.isBookmarked) {
                                                                    loadSessions(append = false)
                                                                } else {
                                                                    sessions = sessions.orEmpty().map {
                                                                        if (it.sessionId == updated.sessionId) updated else it
                                                                    }
                                                                }
                                                                busyBookmarkId = null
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
                                                    label = formatSessionTime(item.startedAt).substringAfterLast(" "),
                                                    style = if (hasSummary) {
                                                        SsudamTagStyle(SsudamColors.SageTint, SsudamColors.SagePrimary)
                                                    } else {
                                                        SsudamTagStyle(SsudamColors.TagNeutralBg, SsudamColors.TagNeutralFg)
                                                    },
                                                )
                                                SsudamTag(
                                                    label = if (item.turnCount > 0) "대화 ${item.turnCount}번" else "응답 없음",
                                                    style = SsudamTagStyle(SsudamColors.TagNeutralBg, SsudamColors.TextSecondary),
                                                )
                                            }
                                            Text(
                                                text = "›",
                                                fontSize = 18.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = SsudamColors.TextMuted,
                                            )
                                        }
                                        Text(
                                            text = item.summary.ifBlank { if (item.turnCount == 0) "응답 없이 종료됨" else "대화 요약 없음" },
                                            fontSize = if (item.summary.isNotBlank()) 15.5.sp else 14.sp,
                                            lineHeight = if (item.summary.isNotBlank()) 23.sp else 20.sp,
                                            fontWeight = if (item.summary.isNotBlank()) FontWeight.Medium else FontWeight.Normal,
                                            color = if (item.summary.isNotBlank()) SsudamColors.TextPrimary else SsudamColors.TextMuted,
                                        )
                                    }
                                }
                            }
                        }
                        }
                        if (sessionsHasMore) {
                            item(key = "sessions_load_more") {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 4.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    HistoryPillButton(
                                        label = if (isLoadingMore) "불러오는 중..." else "더 보기 (${sessions.orEmpty().size}/$sessionsTotal)",
                                        containerColor = SsudamColors.CardSurface,
                                        contentColor = SsudamColors.SagePrimary,
                                        elevated = true,
                                        enabled = !isLoadingMore,
                                        onClick = { loadSessions(append = true) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HistoryPillButton(
                    label = "← 목록으로",
                    containerColor = SsudamColors.CardSurface,
                    contentColor = SsudamColors.TextPrimary,
                    elevated = true,
                    enabled = !isDeleting,
                    onClick = { selectedDetail = null },
                )
                HistoryPillButton(
                    label = if (isDeleting) "삭제 중..." else "삭제",
                    containerColor = Color(0xFFFBECE8),
                    contentColor = SsudamColors.Terracotta,
                    enabled = !isDeleting,
                    onClick = { confirmDeleteId = detail.sessionId },
                )
            }

            AnimatedVisibility(visible = selectionMode) {
                val allIds = sessions.orEmpty().map { it.sessionId }.toSet()
                val allSelected = allIds.isNotEmpty() && selectedIds.containsAll(allIds)
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = SsudamColors.SageTint,
                    border = BorderStroke(1.dp, Color(0xFFD2E2DA)),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${selectedIds.size}개 선택됨",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = SsudamColors.SagePrimary,
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = if (allSelected) "전체 해제" else "전체 선택",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = SsudamColors.SagePrimary,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable(enabled = !isDeleting) {
                                        selectedIds = if (allSelected) emptySet() else allIds
                                    }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                            Text(
                                text = "취소",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = SsudamColors.TextSecondary,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable(enabled = !isDeleting) {
                                        selectedIds = emptySet()
                                    }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                            Text(
                                text = "삭제",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = SsudamColors.Terracotta,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable(enabled = !isDeleting) {
                                        confirmBatchDelete = true
                                    }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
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

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                color = SsudamColors.SageTint,
                border = BorderStroke(1.dp, Color(0xFFD2E2DA)),
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = formatSessionTime(detail.startedAt),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = SsudamColors.SagePrimary,
                    )
                    Text(
                        text = detail.summary.ifBlank { "요약 없음" },
                        fontSize = 17.sp,
                        lineHeight = 26.sp,
                        fontWeight = FontWeight.Medium,
                        color = SsudamColors.TextPrimary,
                    )
                }
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = 4.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                items(detail.turns, key = { it.turnNo }) { turn ->
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (turn.userText.isNotEmpty()) {
                            ChatBubbleRow(
                                item = ChatBubbleItem(ChatSpeaker.USER, turn.userText),
                            )
                        }
                        if (turn.assistantText.isNotEmpty()) {
                            ChatBubbleRow(
                                item = ChatBubbleItem(ChatSpeaker.ASSISTANT, turn.assistantText),
                            )
                        }
                    }
                }
            }
        }
    }
    }

    val targetDeleteId = confirmDeleteId
    if (targetDeleteId != null) {
        AlertDialog(
            onDismissRequest = { if (!isDeleting) confirmDeleteId = null },
            containerColor = SsudamColors.PaperBg,
            titleContentColor = SsudamColors.TextPrimary,
            textContentColor = SsudamColors.TextSecondary,
            title = {
                Text(
                    text = "이 이야기를 지울까요?",
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Text(
                    text = "이 이야기에서 저장된 안부·일정 기록도 함께 삭제되며 다음 대화 기억에서도 제외됩니다.",
                    fontSize = 15.sp,
                    lineHeight = 22.sp,
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !isDeleting,
                    onClick = {
                        scope.launch {
                            isDeleting = true
                            errorMessage = null
                            if (deleteServerSession(targetDeleteId)) {
                                selectedDetail = null
                                confirmDeleteId = null
                                loadSessions()
                            } else {
                                confirmDeleteId = null
                                errorMessage = "이야기를 지우지 못했어요"
                            }
                            isDeleting = false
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
                    enabled = !isDeleting,
                    onClick = { confirmDeleteId = null },
                ) {
                    Text(
                        text = "취소",
                        color = SsudamColors.TextSecondary,
                    )
                }
            },
        )
    }

    if (confirmBatchDelete && selectedIds.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { if (!isDeleting) confirmBatchDelete = false },
            containerColor = SsudamColors.PaperBg,
            titleContentColor = SsudamColors.TextPrimary,
            textContentColor = SsudamColors.TextSecondary,
            title = {
                Text(
                    text = "선택한 이야기 ${selectedIds.size}개를 지울까요?",
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Text(
                    text = "지우면 목록에서 사라지고 연결된 안부·일정 기억도 함께 정리됩니다.",
                    fontSize = 15.sp,
                    lineHeight = 22.sp,
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !isDeleting,
                    onClick = {
                        val targets = selectedIds.toList()
                        scope.launch {
                            isDeleting = true
                            errorMessage = null
                            var failed = 0
                            for (id in targets) {
                                if (!deleteServerSession(id)) failed += 1
                            }
                            if (failed > 0) {
                                errorMessage = "${failed}개의 이야기를 지우지 못했어요"
                            }
                            selectedIds = emptySet()
                            confirmBatchDelete = false
                            loadSessions()
                            isDeleting = false
                        }
                    },
                ) {
                    Text(
                        text = if (isDeleting) "삭제 중..." else "지우기",
                        fontWeight = FontWeight.Bold,
                        color = SsudamColors.Terracotta,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isDeleting,
                    onClick = { confirmBatchDelete = false },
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
