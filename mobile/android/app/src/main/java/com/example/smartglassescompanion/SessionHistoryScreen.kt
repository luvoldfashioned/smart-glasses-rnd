package com.example.smartglassescompanion

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch

private fun formatSessionTime(iso: String): String {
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
private fun HistoryPillButton(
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
        shadowElevation = if (elevated && enabled) 1.dp else 0.dp,
        modifier = Modifier.clickable(enabled = enabled, onClick = onClick),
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

@Composable
internal fun SessionHistoryScreen(onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var sessions by remember { mutableStateOf<List<SessionSummaryItem>?>(null) }
    var selectedDetail by remember { mutableStateOf<SessionDetail?>(null) }
    var isLoading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var confirmDeleteId by remember { mutableStateOf<String?>(null) }
    var isDeleting by remember { mutableStateOf(false) }

    fun loadSessions() {
        scope.launch {
            isLoading = true
            errorMessage = null
            val loaded = fetchServerSessions()
            if (loaded == null) {
                errorMessage = "이야기 목록을 불러오지 못했어요"
            } else {
                sessions = loaded
            }
            isLoading = false
        }
    }

    LaunchedEffect(Unit) {
        loadSessions()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        val detail = selectedDetail
        if (detail == null) {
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
                        text = "지난 이야기",
                        fontSize = 24.sp,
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
                        enabled = !isLoading,
                        onClick = { loadSessions() },
                    )
                    HistoryPillButton(
                        label = "닫기",
                        containerColor = SsudamColors.SagePrimary,
                        contentColor = Color.White,
                        onClick = onClose,
                    )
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
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(24.dp),
                        color = SsudamColors.CardSurface,
                        shadowElevation = 1.dp,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp, vertical = 32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            SsudamAvatarBadge(size = 56.dp)
                            Text(
                                text = "이야기를 불러오고 있어요...",
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Medium,
                                color = SsudamColors.TextSecondary,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
                sessions?.isEmpty() == true -> {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(24.dp),
                        color = SsudamColors.CardSurface,
                        shadowElevation = 1.dp,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp, vertical = 32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            SsudamAvatarBadge(size = 56.dp)
                            Text(
                                text = "아직 담긴 이야기가 없어요\n오늘 첫 이야기를 나눠 볼까요?",
                                fontSize = 17.sp,
                                lineHeight = 25.sp,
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
                        items(sessions.orEmpty(), key = { it.sessionId }) { item ->
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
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
                                    },
                                shape = RoundedCornerShape(22.dp),
                                color = SsudamColors.CardSurface,
                                shadowElevation = 1.dp,
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(IntrinsicSize.Min)
                                        .padding(16.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .width(4.dp)
                                            .fillMaxHeight()
                                            .clip(RoundedCornerShape(50))
                                            .background(Color(0xFFA9CBBF))
                                    )
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = formatSessionTime(item.startedAt),
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = SsudamColors.SagePrimary,
                                            )
                                            Text(
                                                text = "대화 ${item.turnCount}번",
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = SsudamColors.TextSecondary,
                                            )
                                        }
                                        Text(
                                            text = item.summary.ifBlank { "요약 없음" },
                                            fontSize = 17.sp,
                                            lineHeight = 26.sp,
                                            fontWeight = FontWeight.Normal,
                                            color = SsudamColors.TextPrimary,
                                        )
                                    }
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
                shape = RoundedCornerShape(22.dp),
                color = SsudamColors.SageTint,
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
                    text = "지우면 목록에서 사라지고 다음 대화 기억에서도 제외됩니다.",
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
}
