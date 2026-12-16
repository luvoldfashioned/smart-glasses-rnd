package com.example.smartglassescompanion

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

internal enum class TranscriptSheetDetent { PEEK, HALF, FULL }

internal enum class ChatSpeaker { USER, ASSISTANT, TURN_LABEL }

internal data class ChatBubbleItem(val speaker: ChatSpeaker, val text: String)

private val turnLabelPattern = Regex("^\\d+턴$")

internal fun parseTranscriptBubbles(raw: String): List<ChatBubbleItem> {
    val items = mutableListOf<ChatBubbleItem>()
    for (rawLine in raw.lines()) {
        val line = rawLine.trim()
        if (line.isEmpty()) continue
        when {
            line.startsWith("나:") -> {
                val body = line.removePrefix("나:").trim()
                if (body.isNotEmpty()) items.add(ChatBubbleItem(ChatSpeaker.USER, body))
            }
            line.startsWith("말벗:") -> {
                val body = line.removePrefix("말벗:").trim()
                if (body.isNotEmpty()) items.add(ChatBubbleItem(ChatSpeaker.ASSISTANT, body))
            }
            turnLabelPattern.matches(line) -> {
                items.add(ChatBubbleItem(ChatSpeaker.TURN_LABEL, line))
            }
            items.isNotEmpty() -> {
                val last = items.removeAt(items.lastIndex)
                items.add(last.copy(text = "${last.text}\n$line"))
            }
            else -> items.add(ChatBubbleItem(ChatSpeaker.ASSISTANT, line))
        }
    }
    return items
}

@Composable
internal fun SsudamAvatarBadge(
    size: Dp = 34.dp,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.size(size),
        shape = CircleShape,
        color = SsudamColors.SagePrimary,
        border = BorderStroke(1.dp, Color(0xFF24493F)),
    ) {
        Image(
            painter = painterResource(id = R.drawable.ic_launcher_foreground),
            contentDescription = "쓰담",
            modifier = Modifier
                .fillMaxSize()
                .scale(1.36f),
        )
    }
}

@Composable
internal fun rememberSmoothText(targetText: String): String {
    var previousTarget by remember { mutableStateOf(targetText) }
    var shownLength by remember { mutableIntStateOf(targetText.length) }

    LaunchedEffect(targetText) {
        if (!targetText.startsWith(previousTarget)) {
            shownLength = minOf(targetText.length, 1)
        }
        previousTarget = targetText
        while (shownLength < targetText.length) {
            val remaining = targetText.length - shownLength
            val step = when {
                remaining > 28 -> 3
                remaining > 14 -> 2
                else -> 1
            }
            shownLength = minOf(targetText.length, shownLength + step)
            delay(if (remaining > 18) 18L else 24L)
        }
    }
    return targetText.take(shownLength)
}

@Composable
internal fun ChatBubbleRow(
    item: ChatBubbleItem,
    showAssistantHeader: Boolean = true,
    smoothReveal: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val displayText = if (smoothReveal) rememberSmoothText(item.text) else item.text
    val bubbleSizeSpec = spring<androidx.compose.ui.unit.IntSize>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMediumLow,
    )
    when (item.speaker) {
        ChatSpeaker.TURN_LABEL -> {
            Row(
                modifier = modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp),
                horizontalArrangement = Arrangement.Center,
            ) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = SsudamColors.WallWarm,
                ) {
                    Text(
                        text = displayText,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = SsudamColors.TextSecondary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                    )
                }
            }
        }
        ChatSpeaker.USER -> {
            Row(
                modifier = modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                Surface(
                    shape = RoundedCornerShape(
                        topStart = 20.dp,
                        topEnd = 6.dp,
                        bottomStart = 20.dp,
                        bottomEnd = 20.dp,
                    ),
                    color = SsudamColors.SagePrimary,
                    modifier = Modifier
                        .widthIn(max = 272.dp)
                        .animateContentSize(animationSpec = bubbleSizeSpec),
                ) {
                    Text(
                        text = displayText,
                        fontSize = 16.sp,
                        lineHeight = 24.sp,
                        letterSpacing = (-0.2).sp,
                        fontWeight = FontWeight.Medium,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 15.dp, vertical = 10.dp),
                    )
                }
            }
        }
        ChatSpeaker.ASSISTANT -> {
            Row(
                modifier = modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.Start),
                verticalAlignment = Alignment.Top,
            ) {
                if (showAssistantHeader) {
                    SsudamAvatarBadge(size = 34.dp)
                } else {
                    Spacer(modifier = Modifier.width(34.dp))
                }
                Column(
                    modifier = Modifier.widthIn(max = 264.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (showAssistantHeader) {
                        Text(
                            text = "쓰담",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.2.sp,
                            color = SsudamColors.SagePrimary,
                            modifier = Modifier.padding(start = 2.dp),
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(
                            topStart = 6.dp,
                            topEnd = 20.dp,
                            bottomStart = 20.dp,
                            bottomEnd = 20.dp,
                        ),
                        color = SsudamColors.CardSurface,
                        border = BorderStroke(1.dp, Color(0xFFE6E2D8)),
                        modifier = Modifier.animateContentSize(animationSpec = bubbleSizeSpec),
                    ) {
                        Text(
                            text = displayText,
                            fontSize = 16.sp,
                            lineHeight = 24.sp,
                            letterSpacing = (-0.2).sp,
                            fontWeight = FontWeight.Normal,
                            color = SsudamColors.TextPrimary,
                            modifier = Modifier.padding(horizontal = 15.dp, vertical = 10.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun LiveTranscriptFeed(
    transcript: String,
    feedHeight: Dp,
    isStreaming: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val bubbles = parseTranscriptBubbles(transcript)
    val scrollState = rememberScrollState()
    LaunchedEffect(transcript, feedHeight, scrollState.maxValue) {
        scrollState.animateScrollTo(scrollState.maxValue)
    }

    Column(modifier = modifier.fillMaxWidth()) {
        HorizontalDivider(thickness = 1.dp, color = Color(0xFFECE8DF))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(feedHeight)
                .verticalScroll(scrollState)
                .padding(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            bubbles.forEachIndexed { index, bubble ->
                val showHeader = index == 0 || bubbles[index - 1].speaker != ChatSpeaker.ASSISTANT
                ChatBubbleRow(
                    item = bubble,
                    showAssistantHeader = showHeader,
                    smoothReveal = isStreaming && index == bubbles.lastIndex,
                )
            }
        }
    }
}

internal fun latestTranscriptLine(transcript: String): Pair<ChatSpeaker, String>? {
    val latest = parseTranscriptBubbles(transcript)
        .lastOrNull { it.speaker != ChatSpeaker.TURN_LABEL } ?: return null
    return latest.speaker to latest.text
}
