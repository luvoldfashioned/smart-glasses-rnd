package com.example.smartglassescompanion

import android.content.Context
import android.content.SharedPreferences
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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
private const val CAREGIVER_PREFS_NAME = "ssudam_caregiver"
private const val KEY_CUSTOM_AUTHORS = "custom_authors"

@Composable
internal fun CaregiverDashboardScreen(onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(initialPage = 0) { CaregiverTab.entries.size }
    val selectedTab = CaregiverTab.entries[pagerState.currentPage]
    var isHistoryDetailOpen by remember { mutableStateOf(false) }
    var notesRefreshTick by remember { mutableIntStateOf(0) }
    var factsRefreshTick by remember { mutableIntStateOf(0) }
    var historyRefreshTick by remember { mutableIntStateOf(0) }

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
                CaregiverTab.NOTES -> FamilyNotesTab(refreshTick = notesRefreshTick)
                CaregiverTab.FACTS -> MemoryFactsTab(refreshTick = factsRefreshTick)
                CaregiverTab.HISTORY -> SessionHistoryScreen(
                    onClose = onClose,
                    embedded = true,
                    refreshTick = historyRefreshTick,
                    onDetailOpenChange = { isHistoryDetailOpen = it },
                )
            }
        }
    }
}

@Composable
private fun FamilyNotesTab(refreshTick: Int) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val prefs = remember(context) {
        context.getSharedPreferences(CAREGIVER_PREFS_NAME, Context.MODE_PRIVATE)
    }
    var customAuthors by remember { mutableStateOf(loadCustomAuthors(prefs)) }
    var showAddAuthorDialog by remember { mutableStateOf(false) }
    var newAuthorInput by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf<List<FamilyNoteItem>?>(null) }
    var selectedAuthor by remember { mutableStateOf(AUTHOR_PRESETS.first()) }
    var contentInput by remember { mutableStateOf("") }
    var isLoading by remember { mutableStateOf(false) }
    var isSubmitting by remember { mutableStateOf(false) }
    var busyNoteId by remember { mutableStateOf<String?>(null) }
    var confirmDeleteNote by remember { mutableStateOf<FamilyNoteItem?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    fun loadNotes() {
        scope.launch {
            isLoading = true
            errorMessage = null
            val loaded = fetchFamilyNotes(includeDelivered = true)
            if (loaded == null) {
                errorMessage = "메모를 불러오지 못했어요"
            } else {
                notes = loaded
            }
            isLoading = false
        }
    }

    LaunchedEffect(refreshTick) {
        loadNotes()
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    HistoryPillButton(
                        label = if (isSubmitting) "등록 중..." else "메모 남기기",
                        containerColor = SsudamColors.SagePrimary,
                        contentColor = Color.White,
                        enabled = !isSubmitting && contentInput.isNotBlank(),
                        onClick = {
                            val trimmed = contentInput.trim()
                            if (trimmed.isEmpty()) return@HistoryPillButton
                            scope.launch {
                                isSubmitting = true
                                errorMessage = null
                                val created = createFamilyNote(selectedAuthor, trimmed)
                                if (created == null) {
                                    errorMessage = "메모를 등록하지 못했어요"
                                } else {
                                    contentInput = ""
                                    loadNotes()
                                }
                                isSubmitting = false
                            }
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

        when {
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
                            text = "아직 남긴 메모가 없어요\n다음 대화 첫인사에서 전해 드릴 내용을 적어 주세요",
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
                        val pending = item.deliveredAt == null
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
                                                    if (pending) SsudamColors.StatusPending else SsudamColors.StatusConnected
                                                ),
                                        )
                                        Text(
                                            text = if (pending) "전달 대기" else "전달 완료",
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (pending) Color(0xFF9A6A10) else SsudamColors.SagePrimary,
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
                                                    scope.launch {
                                                        busyNoteId = item.noteId
                                                        errorMessage = null
                                                        if (resendFamilyNote(item.noteId) == null) {
                                                            errorMessage = "메모 재전달 설정에 실패했어요"
                                                        } else {
                                                            loadNotes()
                                                        }
                                                        busyNoteId = null
                                                    }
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
                }
            }
        }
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

private fun factCategoryLabel(category: String): String = when (category) {
    "meal" -> "식사"
    "medication" -> "복약"
    "schedule" -> "일정"
    "preference" -> "선호"
    else -> category
}

@Composable
private fun MemoryFactsTab(refreshTick: Int) {
    val scope = rememberCoroutineScope()
    var facts by remember { mutableStateOf<List<MemoryFactItem>?>(null) }
    var selectedCategory by remember { mutableStateOf<String?>(null) }
    var isLoading by remember { mutableStateOf(false) }
    var busyFactId by remember { mutableStateOf<String?>(null) }
    var editingFact by remember { mutableStateOf<MemoryFactItem?>(null) }
    var editContent by remember { mutableStateOf("") }
    var editStatus by remember { mutableStateOf("미확인") }
    var confirmDeleteFact by remember { mutableStateOf<MemoryFactItem?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    fun loadFacts() {
        scope.launch {
            isLoading = true
            errorMessage = null
            val loaded = fetchMemoryFacts()
            if (loaded == null) {
                errorMessage = "안부·일정 기록을 불러오지 못했어요"
            } else {
                facts = loaded
            }
            isLoading = false
        }
    }

    LaunchedEffect(refreshTick) {
        loadFacts()
    }

    val filteredFacts = facts.orEmpty().filter { fact ->
        selectedCategory == null || fact.category == selectedCategory
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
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
                        .clickable { selectedCategory = categoryKey },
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
            isLoading && facts == null -> {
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
            filteredFacts.isEmpty() -> {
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
                            text = if (selectedCategory == null) {
                                "아직 정리된 안부·일정 기억이 없어요\n대화를 나누면 식사·복약·약속이 여기에 정리됩니다"
                            } else {
                                "선택한 항목에 해당하는 기록이 아직 없어요"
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
                                                editContent = item.content
                                                editStatus = item.status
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
                }
            }
        }
    }

    val targetEdit = editingFact
    if (targetEdit != null) {
        AlertDialog(
            onDismissRequest = { if (busyFactId == null) editingFact = null },
            containerColor = SsudamColors.PaperBg,
            titleContentColor = SsudamColors.TextPrimary,
            textContentColor = SsudamColors.TextSecondary,
            title = {
                Text(
                    text = "${factCategoryLabel(targetEdit.category)} 기록 수정",
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
                                    .clickable(enabled = busyFactId == null) { editStatus = option },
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
                    enabled = busyFactId == null && editContent.trim().isNotEmpty(),
                    onClick = {
                        val trimmed = editContent.trim()
                        if (trimmed.isEmpty()) return@TextButton
                        scope.launch {
                            busyFactId = targetEdit.factId
                            errorMessage = null
                            val updated = updateMemoryFact(targetEdit.factId, trimmed, editStatus)
                            if (updated == null) {
                                errorMessage = "기록을 수정하지 못했어요"
                            } else {
                                editingFact = null
                                loadFacts()
                            }
                            busyFactId = null
                        }
                    },
                ) {
                    Text(
                        text = if (busyFactId == targetEdit.factId) "저장 중..." else "저장",
                        fontWeight = FontWeight.Bold,
                        color = SsudamColors.SagePrimary,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    enabled = busyFactId == null,
                    onClick = { editingFact = null },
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
                    text = "\"${targetDelete.content}\" 기록이 다음 대화 기억에서도 삭제됩니다.",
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
}
