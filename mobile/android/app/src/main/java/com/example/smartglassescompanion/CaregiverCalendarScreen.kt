package com.example.smartglassescompanion

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

private val WEEKDAY_HEADERS = listOf("일", "월", "화", "수", "목", "금", "토")

@Composable
internal fun CaregiverCalendarScreen(onClose: () -> Unit) {
    val today = remember { LocalDate.now() }
    var currentMonth by remember { mutableStateOf(YearMonth.from(today)) }
    var selectedDate by remember { mutableStateOf(today) }
    var daySummaries by remember { mutableStateOf<Map<String, CalendarDaySummary>>(emptyMap()) }
    var dayDetail by remember { mutableStateOf<CalendarDayDetail?>(null) }
    var monthError by remember { mutableStateOf<String?>(null) }
    var dayError by remember { mutableStateOf<String?>(null) }
    var isLoadingDay by remember { mutableStateOf(false) }
    var monthSeq by remember { mutableIntStateOf(0) }
    var daySeq by remember { mutableIntStateOf(0) }
    val monthFormatter = remember { DateTimeFormatter.ofPattern("yyyy-MM") }
    val dateFormatter = remember { DateTimeFormatter.ofPattern("yyyy-MM-dd") }
    val headerDateFormatter = remember { DateTimeFormatter.ofPattern("M월 d일 (E)", Locale.KOREAN) }

    BackHandler { onClose() }

    LaunchedEffect(currentMonth) {
        val seq = ++monthSeq
        monthError = null
        val loaded = fetchCalendarMonthSummary(currentMonth.format(monthFormatter))
        if (seq != monthSeq) return@LaunchedEffect
        if (loaded == null) {
            monthError = "월간 달력 요약을 불러오지 못했어요"
        } else {
            daySummaries = loaded.associateBy { it.date }
        }
    }

    LaunchedEffect(selectedDate) {
        val seq = ++daySeq
        isLoadingDay = true
        dayError = null
        val loaded = fetchCalendarDayDetail(selectedDate.format(dateFormatter))
        if (seq != daySeq) return@LaunchedEffect
        if (loaded == null) {
            dayError = "선택한 날짜의 기록을 불러오지 못했어요"
            dayDetail = null
        } else {
            dayDetail = loaded
        }
        isLoadingDay = false
    }

    val firstDayOfMonth = currentMonth.atDay(1)
    val leadingBlanks = firstDayOfMonth.dayOfWeek.value % 7
    val totalDays = currentMonth.lengthOfMonth()
    val cells = buildList<LocalDate?> {
        repeat(leadingBlanks) { add(null) }
        for (d in 1..totalDays) add(currentMonth.atDay(d))
        while (size % 7 != 0) add(null)
    }
    val weeks = cells.chunked(7)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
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
                    text = "월간 달력",
                    fontSize = 23.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = SsudamColors.SagePrimary,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HistoryPillButton(
                    label = "오늘",
                    containerColor = SsudamColors.CardSurface,
                    contentColor = SsudamColors.TextPrimary,
                    elevated = true,
                    onClick = {
                        currentMonth = YearMonth.from(today)
                        selectedDate = today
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

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "calendar_card") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(22.dp),
                    color = SsudamColors.CardSurface,
                    border = BorderStroke(1.dp, Color(0xFFE6E2D8)),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "‹",
                                fontSize = 22.sp,
                                fontWeight = FontWeight.Bold,
                                color = SsudamColors.SagePrimary,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .clickable { currentMonth = currentMonth.minusMonths(1) }
                                    .padding(horizontal = 14.dp, vertical = 4.dp),
                            )
                            Text(
                                text = "${currentMonth.year}년 ${currentMonth.monthValue}월",
                                fontSize = 18.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = SsudamColors.TextPrimary,
                            )
                            Text(
                                text = "›",
                                fontSize = 22.sp,
                                fontWeight = FontWeight.Bold,
                                color = SsudamColors.SagePrimary,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .clickable { currentMonth = currentMonth.plusMonths(1) }
                                    .padding(horizontal = 14.dp, vertical = 4.dp),
                            )
                        }

                        Row(modifier = Modifier.fillMaxWidth()) {
                            WEEKDAY_HEADERS.forEachIndexed { idx, label ->
                                Text(
                                    text = label,
                                    modifier = Modifier.weight(1f),
                                    textAlign = TextAlign.Center,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = when (idx) {
                                        0 -> SsudamColors.Terracotta
                                        6 -> Color(0xFF4A6FA5)
                                        else -> SsudamColors.TextSecondary
                                    },
                                )
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            weeks.forEach { week ->
                                Row(modifier = Modifier.fillMaxWidth()) {
                                    week.forEachIndexed { idx, cellDate ->
                                        if (cellDate == null) {
                                            Box(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .height(48.dp),
                                            )
                                        } else {
                                            val key = cellDate.format(dateFormatter)
                                            val summary = daySummaries[key]
                                            val isSelected = cellDate == selectedDate
                                            val isToday = cellDate == today
                                            Column(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .height(48.dp)
                                                    .clip(RoundedCornerShape(12.dp))
                                                    .background(
                                                        when {
                                                            isSelected -> SsudamColors.SagePrimary
                                                            isToday -> SsudamColors.SageTint
                                                            else -> Color.Transparent
                                                        }
                                                    )
                                                    .clickable { selectedDate = cellDate }
                                                    .padding(top = 6.dp, bottom = 4.dp),
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                                verticalArrangement = Arrangement.SpaceBetween,
                                            ) {
                                                Text(
                                                    text = cellDate.dayOfMonth.toString(),
                                                    fontSize = 14.sp,
                                                    fontWeight = if (isSelected || isToday) FontWeight.ExtraBold else FontWeight.Medium,
                                                    color = when {
                                                        isSelected -> Color.White
                                                        idx == 0 -> SsudamColors.Terracotta
                                                        idx == 6 -> Color(0xFF4A6FA5)
                                                        else -> SsudamColors.TextPrimary
                                                    },
                                                )
                                                Row(
                                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    if (summary != null && summary.sessionCount > 0) {
                                                        Box(
                                                            modifier = Modifier
                                                                .size(5.dp)
                                                                .clip(CircleShape)
                                                                .background(if (isSelected) Color.White else SsudamColors.SagePrimary),
                                                        )
                                                    }
                                                    if (summary != null && summary.factCount > 0) {
                                                        Box(
                                                            modifier = Modifier
                                                                .size(5.dp)
                                                                .clip(CircleShape)
                                                                .background(if (isSelected) Color(0xFFFFD6C9) else SsudamColors.Terracotta),
                                                        )
                                                    }
                                                    if (summary != null && summary.hasBookmarked) {
                                                        Box(
                                                            modifier = Modifier
                                                                .size(5.dp)
                                                                .clip(CircleShape)
                                                                .background(Color(0xFFD69E2E)),
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CalendarLegendDot(SsudamColors.SagePrimary, "대화")
                            CalendarLegendDot(SsudamColors.Terracotta, "안부·일정")
                            CalendarLegendDot(Color(0xFFD69E2E), "중요")
                        }
                    }
                }
            }

            monthError?.let { msg ->
                item(key = "month_error") {
                    Text(msg, fontSize = 14.sp, color = SsudamColors.Terracotta)
                }
            }

            item(key = "selected_day_header") {
                Text(
                    text = selectedDate.format(headerDateFormatter),
                    fontSize = 17.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = SsudamColors.TextPrimary,
                    modifier = Modifier.padding(top = 4.dp, start = 4.dp),
                )
            }

            when {
                dayError != null -> {
                    item(key = "day_error") {
                        Text(dayError.orEmpty(), fontSize = 14.sp, color = SsudamColors.Terracotta)
                    }
                }
                isLoadingDay -> {
                    item(key = "day_loading") {
                        Text(
                            text = "기록을 불러오고 있어요...",
                            fontSize = 14.sp,
                            color = SsudamColors.TextSecondary,
                            modifier = Modifier.padding(start = 4.dp),
                        )
                    }
                }
                dayDetail != null &&
                    dayDetail!!.facts.isEmpty() &&
                    dayDetail!!.sessions.isEmpty() &&
                    dayDetail!!.routineLogs.isEmpty() -> {
                    item(key = "day_empty") {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(18.dp),
                            color = SsudamColors.CardSurface,
                            border = BorderStroke(1.dp, Color(0xFFE6E2D8)),
                        ) {
                            Text(
                                text = "이 날짜에 기록된 일정·대화·일과가 없어요",
                                fontSize = 14.sp,
                                color = SsudamColors.TextSecondary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                            )
                        }
                    }
                }
                dayDetail != null -> {
                    val detail = dayDetail!!
                    if (detail.facts.isNotEmpty()) {
                        item(key = "day_facts_title") {
                            Text(
                                text = "안부·일정 (${detail.facts.size})",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = SsudamColors.TextSecondary,
                                modifier = Modifier.padding(start = 4.dp),
                            )
                        }
                        items(detail.facts, key = { "f_${it.factId}" }) { fact ->
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(18.dp),
                                color = SsudamColors.CardSurface,
                                border = BorderStroke(1.dp, Color(0xFFE6E2D8)),
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        if (fact.isBookmarked) {
                                            Text("★", fontSize = 13.sp, color = Color(0xFFD69E2E))
                                        }
                                        Text(
                                            text = factCategoryLabel(fact.category),
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = SsudamColors.SagePrimary,
                                        )
                                        Text(
                                            text = "· ${fact.status}",
                                            fontSize = 12.sp,
                                            color = SsudamColors.TextSecondary,
                                        )
                                    }
                                    Text(
                                        text = fact.content,
                                        fontSize = 15.sp,
                                        color = SsudamColors.TextPrimary,
                                    )
                                    val meta = listOfNotNull(
                                        fact.eventAt?.let { formatFactEventAt(it) },
                                        fact.place,
                                    ).joinToString(" · ")
                                    if (meta.isNotEmpty()) {
                                        Text(meta, fontSize = 12.sp, color = SsudamColors.TextSecondary)
                                    }
                                }
                            }
                        }
                    }

                    if (detail.routineLogs.isNotEmpty()) {
                        item(key = "day_routines_title") {
                            Text(
                                text = "완료한 챙김 루틴 (${detail.routineLogs.size})",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = SsudamColors.TextSecondary,
                                modifier = Modifier.padding(top = 4.dp, start = 4.dp),
                            )
                        }
                        items(detail.routineLogs, key = { "r_${it.routineId}_${it.completedDate}" }) { log ->
                            val sourceLabel = when (log.source) {
                                "voice" -> "대화 확인"
                                "caregiver" -> "보호자 체크"
                                else -> "기록"
                            }
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(16.dp),
                                color = SsudamColors.SageTint,
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "✓ ${log.title}",
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = SsudamColors.SagePrimary,
                                    )
                                    Text(
                                        text = "${log.timeOfDay} · $sourceLabel",
                                        fontSize = 12.sp,
                                        color = SsudamColors.TextSecondary,
                                    )
                                }
                            }
                        }
                    }

                    if (detail.sessions.isNotEmpty()) {
                        item(key = "day_sessions_title") {
                            Text(
                                text = "지난 이야기 (${detail.sessions.size})",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = SsudamColors.TextSecondary,
                                modifier = Modifier.padding(top = 4.dp, start = 4.dp),
                            )
                        }
                        items(detail.sessions, key = { "s_${it.sessionId}" }) { session ->
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(18.dp),
                                color = SsudamColors.CardSurface,
                                border = BorderStroke(1.dp, Color(0xFFE6E2D8)),
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                            if (session.isBookmarked) {
                                                Text("★", fontSize = 13.sp, color = Color(0xFFD69E2E))
                                            }
                                            Text(
                                                text = formatSessionTime(session.startedAt),
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = SsudamColors.SagePrimary,
                                            )
                                        }
                                        Text(
                                            text = "대화 ${session.turnCount}번",
                                            fontSize = 12.sp,
                                            color = SsudamColors.TextSecondary,
                                        )
                                    }
                                    Text(
                                        text = session.summary.ifBlank { "요약 없음" },
                                        fontSize = 14.sp,
                                        lineHeight = 20.sp,
                                        color = SsudamColors.TextPrimary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

internal enum class CalendarDisplayMode {
    FACTS,
    HISTORY,
}

@Composable
internal fun InlineCaregiverCalendarCard(
    currentMonth: YearMonth,
    selectedDate: LocalDate?,
    daySummaries: Map<String, CalendarDaySummary>,
    expanded: Boolean,
    onMonthChange: (YearMonth) -> Unit,
    onSelectDate: (LocalDate?) -> Unit,
    onToggleExpanded: () -> Unit,
    modifier: Modifier = Modifier,
    mode: CalendarDisplayMode = CalendarDisplayMode.FACTS,
    showCollapseAction: Boolean = false,
) {
    val today = remember { LocalDate.now() }
    val dateFormatter = remember { DateTimeFormatter.ofPattern("yyyy-MM-dd") }
    val selectedLabelFormatter = remember { DateTimeFormatter.ofPattern("M월 d일 (E)", Locale.KOREAN) }
    var showMonthPicker by remember { mutableStateOf(false) }
    var pickerYear by remember(currentMonth.year) { mutableIntStateOf(currentMonth.year) }
    val swipeThresholdPx = with(LocalDensity.current) { 52.dp.toPx() }

    SsudamSectionCard(
        modifier = modifier,
        padding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (expanded && !showMonthPicker) {
                        Text(
                            text = "‹",
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = SsudamColors.TextSecondary,
                            modifier = Modifier
                                .clip(SsudamShapes.Circle)
                                .clickable { onMonthChange(currentMonth.minusMonths(1)) }
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                    Row(
                        modifier = Modifier
                            .clip(SsudamShapes.SecondaryButton)
                            .clickable {
                                if (!expanded) {
                                    onToggleExpanded()
                                } else {
                                    pickerYear = currentMonth.year
                                    showMonthPicker = !showMonthPicker
                                }
                            }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${currentMonth.year}년 ${currentMonth.monthValue}월",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = if (showMonthPicker) SsudamColors.SagePrimary else SsudamColors.TextPrimary,
                        )
                        ChevronIcon(
                            expanded = showMonthPicker,
                            tint = SsudamColors.TextSecondary,
                            size = 13.dp,
                        )
                    }
                    if (expanded && !showMonthPicker) {
                        Text(
                            text = "›",
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = SsudamColors.TextSecondary,
                            modifier = Modifier
                                .clip(SsudamShapes.Circle)
                                .clickable { onMonthChange(currentMonth.plusMonths(1)) }
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (selectedDate != null) {
                        Text(
                            text = "전체 보기",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = SsudamColors.SagePrimary,
                            modifier = Modifier
                                .clip(SsudamShapes.SecondaryButton)
                                .clickable { onSelectDate(null) }
                                .padding(horizontal = 8.dp, vertical = 5.dp),
                        )
                    } else {
                        Text(
                            text = "오늘",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = SsudamColors.SagePrimary,
                            modifier = Modifier
                                .clip(SsudamShapes.SecondaryButton)
                                .clickable {
                                    showMonthPicker = false
                                    onMonthChange(YearMonth.from(today))
                                    onSelectDate(today)
                                }
                                .padding(horizontal = 8.dp, vertical = 5.dp),
                        )
                    }
                    if (showCollapseAction) {
                        Text(
                            text = if (expanded) "접기" else "펼치기",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = SsudamColors.TextMuted,
                            modifier = Modifier
                                .clip(SsudamShapes.SecondaryButton)
                                .clickable {
                                    showMonthPicker = false
                                    onToggleExpanded()
                                }
                                .padding(horizontal = 6.dp, vertical = 5.dp),
                        )
                    }
                }
            }

            AnimatedVisibility(visible = expanded) {
                if (showMonthPicker) {
                    var yearDragX by remember(pickerYear) { mutableFloatStateOf(0f) }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .pointerInput(pickerYear) {
                                detectHorizontalDragGestures(
                                    onDragStart = { yearDragX = 0f },
                                    onDragEnd = {
                                        if (yearDragX < -swipeThresholdPx) {
                                            pickerYear += 1
                                        } else if (yearDragX > swipeThresholdPx) {
                                            pickerYear -= 1
                                        }
                                        yearDragX = 0f
                                    },
                                    onDragCancel = { yearDragX = 0f },
                                    onHorizontalDrag = { change, dragAmount ->
                                        change.consume()
                                        yearDragX += dragAmount
                                    },
                                )
                            },
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "‹ ${pickerYear - 1}년",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = SsudamColors.TextSecondary,
                                modifier = Modifier
                                    .clip(SsudamShapes.SecondaryButton)
                                    .clickable { pickerYear -= 1 }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                            Text(
                                text = "${pickerYear}년",
                                fontSize = 16.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = SsudamColors.TextPrimary,
                            )
                            Text(
                                text = "${pickerYear + 1}년 ›",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = SsudamColors.TextSecondary,
                                modifier = Modifier
                                    .clip(SsudamShapes.SecondaryButton)
                                    .clickable { pickerYear += 1 }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                        AnimatedContent(
                            targetState = pickerYear,
                            label = "calendarYearSlide",
                            transitionSpec = {
                                val forward = targetState > initialState
                                val enter = slideInHorizontally(tween(180)) { if (forward) it / 4 else -it / 4 } + fadeIn(tween(150))
                                val exit = slideOutHorizontally(tween(160)) { if (forward) -it / 4 else it / 4 } + fadeOut(tween(120))
                                enter togetherWith exit
                            },
                        ) { targetYear ->
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                (1..12).chunked(4).forEach { rowMonths ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        rowMonths.forEach { monthNum ->
                                            val isCurrent = targetYear == currentMonth.year && monthNum == currentMonth.monthValue
                                            val isThisMonth = targetYear == today.year && monthNum == today.monthValue
                                            Surface(
                                                shape = SsudamShapes.SecondaryButton,
                                                color = when {
                                                    isCurrent -> SsudamColors.SagePrimary
                                                    isThisMonth -> SsudamColors.SageTint
                                                    else -> SsudamColors.CaregiverBg
                                                },
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .clip(SsudamShapes.SecondaryButton)
                                                    .clickable {
                                                        onMonthChange(YearMonth.of(targetYear, monthNum))
                                                        showMonthPicker = false
                                                    },
                                            ) {
                                                Text(
                                                    text = "${monthNum}월",
                                                    fontSize = 14.sp,
                                                    fontWeight = if (isCurrent || isThisMonth) FontWeight.Bold else FontWeight.Medium,
                                                    color = when {
                                                        isCurrent -> Color.White
                                                        isThisMonth -> SsudamColors.SagePrimary
                                                        else -> SsudamColors.TextPrimary
                                                    },
                                                    textAlign = TextAlign.Center,
                                                    modifier = Modifier.padding(vertical = 11.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    var dragDeltaX by remember(currentMonth) { mutableFloatStateOf(0f) }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .pointerInput(currentMonth) {
                                detectHorizontalDragGestures(
                                    onDragStart = { dragDeltaX = 0f },
                                    onDragEnd = {
                                        if (dragDeltaX < -swipeThresholdPx) {
                                            onMonthChange(currentMonth.plusMonths(1))
                                        } else if (dragDeltaX > swipeThresholdPx) {
                                            onMonthChange(currentMonth.minusMonths(1))
                                        }
                                        dragDeltaX = 0f
                                    },
                                    onDragCancel = { dragDeltaX = 0f },
                                    onHorizontalDrag = { change, dragAmount ->
                                        change.consume()
                                        dragDeltaX += dragAmount
                                    },
                                )
                            },
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(modifier = Modifier.fillMaxWidth()) {
                            WEEKDAY_HEADERS.forEachIndexed { idx, label ->
                                Text(
                                    text = label,
                                    modifier = Modifier.weight(1f),
                                    textAlign = TextAlign.Center,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = when (idx) {
                                        0 -> SsudamColors.Terracotta
                                        6 -> SsudamColors.TagPreferenceFg
                                        else -> SsudamColors.TextMuted
                                    },
                                )
                            }
                        }

                        AnimatedContent(
                            targetState = currentMonth,
                            label = "calendarMonthSlide",
                            transitionSpec = {
                                val forward = targetState.isAfter(initialState)
                                val enter = slideInHorizontally(tween(190)) { if (forward) it / 4 else -it / 4 } + fadeIn(tween(160))
                                val exit = slideOutHorizontally(tween(170)) { if (forward) -it / 4 else it / 4 } + fadeOut(tween(130))
                                enter togetherWith exit
                            },
                        ) { targetMonth ->
                            val firstDay = targetMonth.atDay(1)
                            val leading = firstDay.dayOfWeek.value % 7
                            val daysInMonth = targetMonth.lengthOfMonth()
                            val monthCells = buildList<LocalDate?> {
                                repeat(leading) { add(null) }
                                for (d in 1..daysInMonth) add(targetMonth.atDay(d))
                                while (size % 7 != 0) add(null)
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                monthCells.chunked(7).forEach { week ->
                                    Row(modifier = Modifier.fillMaxWidth()) {
                                        week.forEachIndexed { idx, cellDate ->
                                            if (cellDate == null) {
                                                Box(
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .height(44.dp),
                                                )
                                            } else {
                                                val key = cellDate.format(dateFormatter)
                                                val summary = daySummaries[key]
                                                val isSelected = cellDate == selectedDate
                                                val isToday = cellDate == today
                                                Column(
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .height(44.dp)
                                                        .clip(RoundedCornerShape(11.dp))
                                                        .background(
                                                            when {
                                                                isSelected -> SsudamColors.SagePrimary
                                                                isToday -> SsudamColors.SageTint
                                                                else -> Color.Transparent
                                                            }
                                                        )
                                                        .clickable {
                                                            onSelectDate(if (isSelected) null else cellDate)
                                                        }
                                                        .padding(top = 5.dp, bottom = 4.dp),
                                                    horizontalAlignment = Alignment.CenterHorizontally,
                                                    verticalArrangement = Arrangement.SpaceBetween,
                                                ) {
                                                    Text(
                                                        text = cellDate.dayOfMonth.toString(),
                                                        fontSize = 13.5.sp,
                                                        fontWeight = if (isSelected || isToday) FontWeight.ExtraBold else FontWeight.Medium,
                                                        color = when {
                                                            isSelected -> Color.White
                                                            idx == 0 -> SsudamColors.Terracotta
                                                            idx == 6 -> SsudamColors.TagPreferenceFg
                                                            else -> SsudamColors.TextPrimary
                                                        },
                                                    )
                                                    Row(
                                                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                    ) {
                                                        if (mode == CalendarDisplayMode.HISTORY) {
                                                            if (summary != null && summary.sessionCount > 0) {
                                                                Box(
                                                                    modifier = Modifier
                                                                        .size(4.5.dp)
                                                                        .clip(CircleShape)
                                                                        .background(if (isSelected) Color.White else SsudamColors.SagePrimary),
                                                                )
                                                            }
                                                        } else {
                                                            if (summary != null && summary.factCount > 0) {
                                                                Box(
                                                                    modifier = Modifier
                                                                        .size(4.5.dp)
                                                                        .clip(CircleShape)
                                                                        .background(if (isSelected) Color(0xFFFFD6C9) else SsudamColors.Terracotta),
                                                                )
                                                            }
                                                            if (summary != null && summary.routineCount > 0) {
                                                                Box(
                                                                    modifier = Modifier
                                                                        .size(4.5.dp)
                                                                        .clip(CircleShape)
                                                                        .background(if (isSelected) Color.White else SsudamColors.SagePrimary),
                                                                )
                                                            }
                                                        }
                                                        val showStar = if (mode == CalendarDisplayMode.HISTORY) {
                                                            summary != null && summary.hasBookmarkedSession
                                                        } else {
                                                            summary != null && summary.hasBookmarkedFact
                                                        }
                                                        if (showStar) {
                                                            StarIcon(
                                                                filled = true,
                                                                tint = if (isSelected) Color(0xFFFFE599) else SsudamColors.TagBookmarkFg,
                                                                size = 8.dp,
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (mode == CalendarDisplayMode.HISTORY) {
                                CalendarLegendDot(SsudamColors.SagePrimary, "지난 이야기")
                            } else {
                                CalendarLegendDot(SsudamColors.Terracotta, "일정·안부")
                                CalendarLegendDot(SsudamColors.SagePrimary, "루틴 완료")
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                StarIcon(
                                    filled = true,
                                    tint = SsudamColors.TagBookmarkFg,
                                    size = 9.dp,
                                )
                                Text(
                                    text = "중요",
                                    fontSize = 11.sp,
                                    color = SsudamColors.TextSecondary,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CalendarLegendDot(color: Color, label: String) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(color),
        )
        Text(
            text = label,
            fontSize = 11.sp,
            color = SsudamColors.TextSecondary,
        )
    }
}
