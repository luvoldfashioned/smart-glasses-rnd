package com.example.smartglassescompanion

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

private data class GuidePage(val title: String, val description: String)

private val guidePages = listOf(
    GuidePage("안경을 연결해요", "안경 전원을 켜고 휴대전화의 블루투스 설정에서 W610을 연결해 주세요. 쓰담에서는 화면 위의 안경 연결 상태를 확인할 수 있어요."),
    GuidePage("버튼을 눌러 대화해요", "안경이 연결되면 안경 뒤 버튼이나 화면의 대화 시작을 눌러 주세요. 쓰담이 인사하면 편하게 말씀해 주세요."),
    GuidePage("메모와 일정을 챙겨요", "보호자 화면에서 메모와 약속을 남길 수 있어요. 먼저 전할 메모를 지정하면 쓰담이 다음 대화의 첫인사에서 알려드려요."),
)

@Composable
internal fun FirstRunGuide(onFinish: () -> Unit) {
    val pager = rememberPagerState { guidePages.size }
    val scope = rememberCoroutineScope()
    BackHandler(enabled = pager.currentPage > 0) {
        scope.launch { pager.animateScrollToPage(pager.currentPage - 1) }
    }
    Column(
        modifier = Modifier.fillMaxSize()
            .background(SsudamColors.PaperBg)
            .safeDrawingPadding()
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        TextButton(onClick = onFinish, modifier = Modifier.align(Alignment.End)) {
            Text("건너뛰기", color = SsudamColors.TextSecondary)
        }
        HorizontalPager(state = pager, modifier = Modifier.weight(1f)) { page ->
            val guide = guidePages[page]
            Surface(
                modifier = Modifier.fillMaxSize(),
                shape = RoundedCornerShape(24.dp),
                color = SsudamColors.SageTint,
            ) {
                Column(
                    modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterVertically),
                ) {
                    Text(guide.title, fontSize = 26.sp, fontWeight = FontWeight.Bold, color = SsudamColors.TextPrimary)
                    Text(guide.description, fontSize = 18.sp, lineHeight = 28.sp, color = SsudamColors.TextSecondary)
                }
            }
        }
        Text(
            "${pager.currentPage + 1} / ${guidePages.size}",
            modifier = Modifier.align(Alignment.CenterHorizontally),
            color = SsudamColors.TextSecondary,
        )
        Button(
            onClick = {
                if (pager.currentPage == guidePages.lastIndex) onFinish()
                else scope.launch { pager.animateScrollToPage(pager.currentPage + 1) }
            },
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            colors = ButtonDefaults.buttonColors(containerColor = SsudamColors.SagePrimary),
        ) {
            Text(if (pager.currentPage == guidePages.lastIndex) "쓰담 시작하기" else "다음", fontSize = 17.sp)
        }
    }
}
