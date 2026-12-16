package com.example.smartglassescompanion

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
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
import androidx.compose.ui.text.font.FontWeight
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
                errorMessage = "지난 대화 목록을 불러오지 못했어요"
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
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val detail = selectedDetail
        if (detail == null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "지난 대화",
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(enabled = !isLoading, onClick = { loadSessions() }) {
                    Text("새로고침")
                }
                Button(onClick = onClose) {
                    Text("닫기")
                }
            }

            errorMessage?.let { Text(it, fontSize = 16.sp) }

            when {
                isLoading && sessions == null -> {
                    Text("불러오는 중...", fontSize = 18.sp)
                }
                sessions?.isEmpty() == true -> {
                    Text("저장된 지난 대화가 없어요", fontSize = 18.sp)
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(sessions.orEmpty(), key = { it.sessionId }) { item ->
                            OutlinedCard(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    scope.launch {
                                        isLoading = true
                                        errorMessage = null
                                        val loaded = fetchServerSessionDetail(item.sessionId)
                                        if (loaded == null) {
                                            errorMessage = "대화 상세를 불러오지 못했어요"
                                        } else {
                                            selectedDetail = loaded
                                        }
                                        isLoading = false
                                    }
                                },
                            ) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = "${formatSessionTime(item.startedAt)} · ${item.turnCount}턴",
                                        fontSize = 14.sp,
                                    )
                                    Text(
                                        text = item.summary.ifBlank { "요약 없음" },
                                        fontSize = 18.sp,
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
                OutlinedButton(enabled = !isDeleting, onClick = { selectedDetail = null }) {
                    Text("목록으로")
                }
                Button(
                    enabled = !isDeleting,
                    onClick = { confirmDeleteId = detail.sessionId },
                ) {
                    Text(if (isDeleting) "삭제 중..." else "이 대화 삭제")
                }
            }

            errorMessage?.let { Text(it, fontSize = 16.sp) }

            OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = formatSessionTime(detail.startedAt),
                        fontSize = 14.sp,
                    )
                    Text(
                        text = detail.summary.ifBlank { "요약 없음" },
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(detail.turns, key = { it.turnNo }) { turn ->
                    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text("${turn.turnNo}턴", fontSize = 14.sp)
                            if (turn.userText.isNotEmpty()) {
                                Text("나: ${turn.userText}", fontSize = 18.sp)
                            }
                            if (turn.assistantText.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(2.dp))
                                Text("말벗: ${turn.assistantText}", fontSize = 18.sp)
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
            title = { Text("이 대화를 삭제할까요?") },
            text = { Text("삭제하면 목록에서 사라지고 다음 대화 기억에서도 제외됩니다.") },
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
                                errorMessage = "대화를 삭제하지 못했어요"
                            }
                            isDeleting = false
                        }
                    },
                ) {
                    Text("삭제")
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isDeleting,
                    onClick = { confirmDeleteId = null },
                ) {
                    Text("취소")
                }
            },
        )
    }
}
