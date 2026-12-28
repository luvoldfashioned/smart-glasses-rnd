package com.example.smartglassescompanion

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.delay

internal const val STAGE_UNIT_HEIGHT_CAP = 0.54f
internal const val POT_BOTTOM_OFFSET_FACTOR = 0.085f
internal const val SPROUT_HEIGHT_FACTOR = 0.66f

internal data class StageLayoutSpec(
    val tableTopRatio: Float,
    val winHeightFactor: Float,
    val sproutScale: Float,
    val bubbleAlpha: Float,
    val dimAlpha: Float,
)

internal fun resolveStageLayout(sheetDetent: TranscriptSheetDetent?): StageLayoutSpec =
    when (sheetDetent) {
        null -> StageLayoutSpec(0.65f, 0.84f, 1.00f, 1.0f, 0.00f)
        TranscriptSheetDetent.PEEK -> StageLayoutSpec(0.64f, 0.82f, 0.98f, 1.0f, 0.00f)
        TranscriptSheetDetent.HALF -> StageLayoutSpec(0.50f, 0.58f, 0.82f, 1.0f, 0.00f)
        TranscriptSheetDetent.FULL -> StageLayoutSpec(0.36f, 0.44f, 0.62f, 0.0f, 0.14f)
    }

internal enum class SproutMood { IDLE, CONNECTING, LISTENING, SPEAKING, STOPPING }

internal fun resolveSproutMood(
    active: Boolean,
    starting: Boolean,
    stopping: Boolean,
    statusText: String,
): SproutMood {
    if (stopping) return SproutMood.STOPPING
    if (starting) return SproutMood.CONNECTING
    if (!active) return SproutMood.IDLE
    if (statusText.contains("말씀하세요")) return SproutMood.LISTENING
    if (
        statusText.contains("인사하는 중") ||
        statusText.contains("답변 듣는 중") ||
        statusText.contains("재생")
    ) {
        return SproutMood.SPEAKING
    }
    return SproutMood.CONNECTING
}

internal fun moodSummaryLabel(mood: SproutMood, statusHint: String): String =
    when (mood) {
        SproutMood.IDLE -> "대화 기록"
        SproutMood.LISTENING -> "편하게 말씀해 주세요"
        SproutMood.SPEAKING -> "말씀드리고 있어요"
        SproutMood.STOPPING -> "대화를 정리하고 있어요"
        SproutMood.CONNECTING -> if (statusHint.contains("준비")) "잠깐 생각하고 있어요" else "연결하고 있어요"
    }

private val idlePrompts = listOf(
    "안녕하세요, 오늘 하루는 어떠셨어요?",
    "오늘 있었던 일을 들려주세요",
    "잠깐 이야기 나눌까요?",
    "궁금한 게 있으면 편하게 말씀해 주세요",
)

@Composable
internal fun SsudamSpeechBubble(
    mood: SproutMood,
    statusHint: String,
    liveSpeech: String = "",
    modifier: Modifier = Modifier,
) {
    var idlePromptIndex by remember { mutableIntStateOf(0) }

    LaunchedEffect(mood) {
        if (mood != SproutMood.IDLE) return@LaunchedEffect
        while (true) {
            delay(5_500)
            idlePromptIndex = (idlePromptIndex + 1) % idlePrompts.size
        }
    }

    val bubbleText = when (mood) {
        SproutMood.IDLE -> idlePrompts[idlePromptIndex]
        SproutMood.LISTENING -> "네, 편하게 말씀해 주세요"
        SproutMood.SPEAKING -> "말씀드리고 있어요"
        SproutMood.STOPPING -> "대화를 정리하고 있어요..."
        SproutMood.CONNECTING -> {
            if (statusHint.contains("준비")) "잠깐 생각하고 있어요..." else "잠시만요, 준비하고 있어요..."
        }
    }

    val smoothLiveSpeech = rememberSmoothText(if (mood == SproutMood.SPEAKING) liveSpeech else "")

    val shadowPaint = remember {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.FILL
            color = SsudamColors.CardSurface.toArgb()
        }
    }

    Box(
        modifier = modifier
            .animateContentSize(
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
            )
            .drawBehind {
                val w = size.width
                val tailH = 9.dp.toPx()
                val tailW = 16.dp.toPx()
                val boxH = (size.height - tailH).coerceAtLeast(1f)
                val r = minOf(22.dp.toPx(), boxH * 0.5f, w * 0.5f)
                val cx = w * 0.5f
                val tipHalf = (tailW * 0.5f).coerceAtMost((cx - r).coerceAtLeast(2f))
                val tipCurve = 2.dp.toPx()

                val bubblePath = Path().apply {
                    moveTo(r, 0f)
                    lineTo(w - r, 0f)
                    quadraticTo(w, 0f, w, r)
                    lineTo(w, boxH - r)
                    quadraticTo(w, boxH, w - r, boxH)
                    lineTo(cx + tipHalf, boxH)
                    lineTo(cx + tipCurve, size.height - 1.5.dp.toPx())
                    quadraticTo(cx, size.height, cx - tipCurve, size.height - 1.5.dp.toPx())
                    lineTo(cx - tipHalf, boxH)
                    lineTo(r, boxH)
                    quadraticTo(0f, boxH, 0f, boxH - r)
                    lineTo(0f, r)
                    quadraticTo(0f, 0f, r, 0f)
                    close()
                }
                shadowPaint.setShadowLayer(8.dp.toPx(), 0f, 3.dp.toPx(), 0x26000000)
                drawContext.canvas.nativeCanvas.drawPath(bubblePath.asAndroidPath(), shadowPaint)
                drawPath(
                    path = bubblePath,
                    color = Color(0x18000000),
                    style = Stroke(width = 1.dp.toPx(), join = StrokeJoin.Round),
                )
            }
            .padding(bottom = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (mood == SproutMood.SPEAKING && smoothLiveSpeech.isNotBlank()) {
            Text(
                text = smoothLiveSpeech,
                fontSize = 16.sp,
                lineHeight = 23.sp,
                fontWeight = FontWeight.Medium,
                color = SsudamColors.TextPrimary,
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 11.dp),
            )
        } else {
            AnimatedContent(
                targetState = bubbleText,
                transitionSpec = {
                    fadeIn(tween(240)) togetherWith fadeOut(tween(180))
                },
                label = "speechBubble",
            ) { text ->
                Text(
                    text = text,
                    fontSize = 16.sp,
                    lineHeight = 23.sp,
                    fontWeight = FontWeight.Medium,
                    color = SsudamColors.TextPrimary,
                    textAlign = TextAlign.Center,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 11.dp),
                )
            }
        }
    }
}

@Composable
internal fun SsudamSproutBackdrop(
    mood: SproutMood,
    sheetDetent: TranscriptSheetDetent?,
    tapBounceTrigger: Int,
    environment: WindowEnvironment = WindowEnvironment(),
    modifier: Modifier = Modifier,
) {
    var isBlinking by remember { mutableStateOf(false) }
    var tapPressed by remember { mutableStateOf(false) }

    LaunchedEffect(tapBounceTrigger) {
        if (tapBounceTrigger == 0) return@LaunchedEffect
        tapPressed = true
        delay(110)
        tapPressed = false
    }

    LaunchedEffect(mood) {
        isBlinking = false
        if (mood == SproutMood.SPEAKING || mood == SproutMood.STOPPING) return@LaunchedEffect
        val blinkIntervals = longArrayOf(3_400L, 4_200L, 3_800L, 4_500L)
        var step = 0
        while (true) {
            delay(blinkIntervals[step % blinkIntervals.size])
            isBlinking = true
            delay(130L)
            isBlinking = false
            step += 1
        }
    }

    val infiniteTransition = rememberInfiniteTransition(label = "sproutBackdrop")
    val swayPhase by infiniteTransition.animateFloat(
        initialValue = -1f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2_400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "swayPhase",
    )
    val breathPhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2_600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "breathPhase",
    )
    val cloudDrift by infiniteTransition.animateFloat(
        initialValue = -0.06f,
        targetValue = 0.06f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 7_500, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "cloudDrift",
    )
    val listenPulse by infiniteTransition.animateFloat(
        initialValue = 0.25f,
        targetValue = 0.95f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 750, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "listenPulse",
    )
    val speakMouthPhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 360, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "speakMouth",
    )
    val wingFlap by infiniteTransition.animateFloat(
        initialValue = -1f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 420, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "wingFlap",
    )
    val precipPhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1_800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "precipPhase",
    )
    val starTwinkle by infiniteTransition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2_400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "starTwinkle",
    )

    val birdProgress = remember { Animatable(-0.18f) }
    LaunchedEffect(Unit) {
        delay(5_000L)
        val intervals = longArrayOf(24_000L, 32_000L, 28_000L)
        var step = 0
        while (true) {
            birdProgress.snapTo(-0.18f)
            birdProgress.animateTo(
                targetValue = 1.18f,
                animationSpec = tween(durationMillis = 6_000, easing = LinearEasing),
            )
            delay(intervals[step % intervals.size])
            step += 1
        }
    }

    val flowerScale by animateFloatAsState(
        targetValue = if (mood == SproutMood.SPEAKING) 1f else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "flowerScale",
    )
    val tapScale by animateFloatAsState(
        targetValue = if (tapPressed) 0.95f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "tapScale",
    )

    val layoutSpec = resolveStageLayout(sheetDetent)
    val sheetAnimSpec = spring<Float>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMediumLow,
    )
    val tableTopRatio by animateFloatAsState(layoutSpec.tableTopRatio, sheetAnimSpec, label = "tableTopRatio")
    val sproutScaleFactor by animateFloatAsState(layoutSpec.sproutScale, sheetAnimSpec, label = "sproutScale")
    val dimAlpha by animateFloatAsState(layoutSpec.dimAlpha, sheetAnimSpec, label = "dimAlpha")

    val swayDegrees = when (mood) {
        SproutMood.LISTENING, SproutMood.SPEAKING -> swayPhase * 6.5f
        SproutMood.CONNECTING -> swayPhase * 4.5f
        else -> swayPhase * 3.0f
    }
    val totalScale = (1.0f + breathPhase * 0.018f) * tapScale * sproutScaleFactor

    Canvas(modifier = modifier.fillMaxSize()) {
        val u = minOf(size.width, size.height * STAGE_UNIT_HEIGHT_CAP)
        val tableTopY = size.height * tableTopRatio

        drawRect(color = SsudamColors.WallWarm)
        drawFullBackdropWindow(
            u = u,
            tableTopY = tableTopY,
            cloudDrift = cloudDrift,
            birdProgress = birdProgress.value,
            wingFlap = wingFlap,
            precipPhase = precipPhase,
            starTwinkle = starTwinkle,
            environment = environment,
        )
        drawFullTabletop(
            u = u,
            tableTopY = tableTopY,
            propScale = sproutScaleFactor,
        )
        drawFullPottedSprout(
            u = u,
            tableTopY = tableTopY,
            mood = mood,
            swayDegrees = swayDegrees,
            totalScale = totalScale,
            isBlinking = isBlinking,
            flowerScale = flowerScale,
            listenPulse = listenPulse,
            speakMouthPhase = speakMouthPhase,
        )
        if (dimAlpha > 0.005f) {
            drawRect(color = Color.Black.copy(alpha = dimAlpha))
        }
    }
}

private fun DrawScope.drawFullBackdropWindow(
    u: Float,
    tableTopY: Float,
    cloudDrift: Float,
    birdProgress: Float,
    wingFlap: Float,
    precipPhase: Float,
    starTwinkle: Float,
    environment: WindowEnvironment,
) {
    val w = size.width
    val beamColor = when (environment.timeOfDay) {
        WindowTimeOfDay.DAY -> when (environment.condition) {
            WindowWeatherCondition.SUNNY -> Color(0xFFF4F1E8)
            WindowWeatherCondition.CLOUDY, WindowWeatherCondition.SNOW -> Color(0xFFF1EFE8)
            WindowWeatherCondition.RAIN -> Color(0xFFEEECE5)
        }
        WindowTimeOfDay.SUNSET -> Color(0xFFF6EBDD)
        WindowTimeOfDay.NIGHT -> Color(0xFFEAE7DF)
    }
    val sunBeam = Path().apply {
        moveTo(w * 0.14f, 0f)
        lineTo(w * 0.72f, 0f)
        lineTo(w * 0.92f, tableTopY)
        lineTo(w * 0.28f, tableTopY)
        close()
    }
    drawPath(sunBeam, color = beamColor)

    val winWidth = u * 0.84f
    val winBottom = tableTopY - u * 0.045f
    val winTop = maxOf(size.height * 0.145f, 112.dp.toPx())
        .coerceAtMost(winBottom - u * 0.34f)
    val winHeight = (winBottom - winTop).coerceAtLeast(u * 0.34f)
    val winLeft = (w - winWidth) * 0.5f
    val framePad = u * 0.026f

    drawRoundRect(
        color = SsudamColors.WindowFrame,
        topLeft = Offset(winLeft, winTop),
        size = Size(winWidth, winHeight),
        cornerRadius = CornerRadius(36.dp.toPx(), 36.dp.toPx()),
    )
    drawRoundRect(
        color = SsudamColors.CardBorder,
        topLeft = Offset(winLeft, winTop),
        size = Size(winWidth, winHeight),
        cornerRadius = CornerRadius(36.dp.toPx(), 36.dp.toPx()),
        style = Stroke(width = 1.5.dp.toPx()),
    )

    val paneLeft = winLeft + framePad
    val paneTop = winTop + framePad
    val paneWidth = winWidth - framePad * 2f
    val paneHeight = winHeight - framePad * 2f
    val paneBottom = paneTop + paneHeight
    val panePath = Path().apply {
        addRoundRect(
            RoundRect(
                left = paneLeft,
                top = paneTop,
                right = paneLeft + paneWidth,
                bottom = paneBottom,
                cornerRadius = CornerRadius(26.dp.toPx(), 26.dp.toPx()),
            ),
        )
    }

    val isNight = environment.timeOfDay == WindowTimeOfDay.NIGHT
    val isSunset = environment.timeOfDay == WindowTimeOfDay.SUNSET
    val isRain = environment.condition == WindowWeatherCondition.RAIN
    val isSnow = environment.condition == WindowWeatherCondition.SNOW
    val isCloudy = environment.condition == WindowWeatherCondition.CLOUDY

    clipPath(panePath) {
        when (environment.timeOfDay) {
            WindowTimeOfDay.DAY -> {
                val skyColor = when (environment.condition) {
                    WindowWeatherCondition.SUNNY -> SsudamColors.WindowSky
                    WindowWeatherCondition.CLOUDY -> Color(0xFFD2DFDE)
                    WindowWeatherCondition.RAIN -> Color(0xFFC4D4D6)
                    WindowWeatherCondition.SNOW -> Color(0xFFD9E4E8)
                }
                drawRect(
                    color = skyColor,
                    topLeft = Offset(paneLeft, paneTop),
                    size = Size(paneWidth, paneHeight),
                )
            }
            WindowTimeOfDay.SUNSET -> {
                val topSky = if (isRain || isCloudy) Color(0xFFD9BBAE) else Color(0xFFE8BFA5)
                val midSky = if (isRain || isCloudy) Color(0xFFECD5C2) else Color(0xFFF6D9BA)
                val botSky = Color(0xFFFAE8CC)
                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(topSky, midSky, botSky),
                        startY = paneTop,
                        endY = paneBottom,
                    ),
                    topLeft = Offset(paneLeft, paneTop),
                    size = Size(paneWidth, paneHeight),
                )
            }
            WindowTimeOfDay.NIGHT -> {
                val topSky = if (isRain) Color(0xFF23323B) else Color(0xFF283B45)
                val botSky = if (isRain) Color(0xFF344750) else Color(0xFF3A525C)
                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(topSky, botSky),
                        startY = paneTop,
                        endY = paneBottom,
                    ),
                    topLeft = Offset(paneLeft, paneTop),
                    size = Size(paneWidth, paneHeight),
                )
            }
        }

        if (isNight) {
            val stars = listOf(
                Triple(0.16f, 0.14f, 0.011f),
                Triple(0.32f, 0.24f, 0.008f),
                Triple(0.45f, 0.11f, 0.010f),
                Triple(0.60f, 0.22f, 0.007f),
                Triple(0.84f, 0.16f, 0.011f),
                Triple(0.24f, 0.38f, 0.008f),
                Triple(0.68f, 0.34f, 0.009f),
            )
            val starDim = if (isRain || isCloudy) 0.4f else 1f
            stars.forEachIndexed { idx, (sx, sy, sr) ->
                val twinkle = if (idx % 2 == 0) starTwinkle else (1.45f - starTwinkle)
                drawCircle(
                    color = Color(0xFFF6EFC8).copy(alpha = (0.75f * twinkle * starDim).coerceIn(0.15f, 0.95f)),
                    radius = paneWidth * sr,
                    center = Offset(paneLeft + paneWidth * sx, paneTop + paneHeight * sy),
                )
            }
            if (!isRain) {
                val moonCenter = Offset(paneLeft + paneWidth * 0.23f, paneTop + paneHeight * 0.17f)
                val moonRadius = paneWidth * 0.088f
                drawCircle(
                    color = Color(0xFFF6E8B8),
                    radius = moonRadius,
                    center = moonCenter,
                )
                drawCircle(
                    color = Color(0xFF2D424D),
                    radius = moonRadius * 0.84f,
                    center = Offset(moonCenter.x + moonRadius * 0.42f, moonCenter.y - moonRadius * 0.24f),
                )
            }
        } else if (isSunset && !isRain) {
            drawCircle(
                color = Color(0xFFF5C784).copy(alpha = if (isCloudy) 0.72f else 0.95f),
                radius = paneWidth * 0.115f,
                center = Offset(paneLeft + paneWidth * 0.24f, paneTop + paneHeight * 0.56f),
            )
        } else if (environment.condition == WindowWeatherCondition.SUNNY) {
            drawCircle(
                color = Color(0xFFF7E5A8),
                radius = paneWidth * 0.105f,
                center = Offset(paneLeft + paneWidth * 0.21f, paneTop + paneHeight * 0.15f),
            )
        }

        val cloudOffsetX = paneWidth * cloudDrift
        val cloudColor = when {
            isNight -> Color(0xFF4F6670).copy(alpha = if (isRain) 0.88f else 0.68f)
            isSunset -> Color(0xFFF6E3D2).copy(alpha = 0.88f)
            isRain -> Color(0xFFE7EEEF)
            isCloudy -> Color(0xFFF1F5F4)
            else -> Color(0xFFF7FAF8)
        }
        fun drawCloudCluster(centerXFactor: Float, centerYFactor: Float, scale: Float, driftMultiplier: Float) {
            val cx = paneLeft + paneWidth * centerXFactor + cloudOffsetX * driftMultiplier
            val cy = paneTop + paneHeight * centerYFactor
            drawCircle(cloudColor, radius = paneWidth * 0.08f * scale, center = Offset(cx - paneWidth * 0.065f * scale, cy))
            drawCircle(cloudColor, radius = paneWidth * 0.10f * scale, center = Offset(cx, cy - paneHeight * 0.028f * scale))
            drawCircle(cloudColor, radius = paneWidth * 0.072f * scale, center = Offset(cx + paneWidth * 0.075f * scale, cy))
        }
        drawCloudCluster(0.70f, 0.17f, 1.0f, 1.0f)
        if (isCloudy || isRain || isSnow) {
            drawCloudCluster(0.34f, 0.24f, 0.86f, -0.7f)
        }

        val backHillColor = when {
            isNight -> Color(0xFF425B58)
            isSunset -> Color(0xFFB5BEAE)
            isSnow -> Color(0xFFD6E3DF)
            isRain -> Color(0xFFB0C6C0)
            else -> Color(0xFFC5DDD3)
        }
        val frontHillColor = when {
            isNight -> Color(0xFF334A47)
            isSunset -> Color(0xFF93A89A)
            isSnow -> Color(0xFFC5D8D2)
            isRain -> Color(0xFF96B2AB)
            else -> Color(0xFFAACBBF)
        }

        val backHill = Path().apply {
            moveTo(paneLeft, paneBottom)
            lineTo(paneLeft, paneBottom - paneHeight * 0.28f)
            cubicTo(
                paneLeft + paneWidth * 0.25f, paneBottom - paneHeight * 0.37f,
                paneLeft + paneWidth * 0.50f, paneBottom - paneHeight * 0.22f,
                paneLeft + paneWidth * 0.76f, paneBottom - paneHeight * 0.33f,
            )
            quadraticTo(
                paneLeft + paneWidth * 0.90f, paneBottom - paneHeight * 0.38f,
                paneLeft + paneWidth, paneBottom - paneHeight * 0.30f,
            )
            lineTo(paneLeft + paneWidth, paneBottom)
            close()
        }
        drawPath(backHill, color = backHillColor)

        val frontHill = Path().apply {
            moveTo(paneLeft, paneBottom)
            lineTo(paneLeft, paneBottom - paneHeight * 0.17f)
            cubicTo(
                paneLeft + paneWidth * 0.28f, paneBottom - paneHeight * 0.23f,
                paneLeft + paneWidth * 0.62f, paneBottom - paneHeight * 0.13f,
                paneLeft + paneWidth, paneBottom - paneHeight * 0.22f,
            )
            lineTo(paneLeft + paneWidth, paneBottom)
            close()
        }
        drawPath(frontHill, color = frontHillColor)

        val trunkColor = if (isNight) Color(0xFF2B3D39) else Color(0xFF6D877E)
        val treeLight = when {
            isNight -> Color(0xFF46645B)
            isSunset -> Color(0xFF7D9C89)
            isSnow -> Color(0xFF93B3A8)
            else -> Color(0xFF7FA898)
        }
        val treeDark = when {
            isNight -> Color(0xFF38534B)
            isSunset -> Color(0xFF6B8A78)
            isSnow -> Color(0xFF83A498)
            else -> Color(0xFF6E9888)
        }

        fun drawMiniTree(xFactor: Float, groundY: Float, scale: Float, canopyColor: Color) {
            val tx = paneLeft + paneWidth * xFactor
            val trunkH = paneWidth * 0.045f * scale
            drawLine(
                color = trunkColor,
                start = Offset(tx, groundY + trunkH * 0.2f),
                end = Offset(tx, groundY - trunkH),
                strokeWidth = 2.6.dp.toPx() * scale,
                cap = StrokeCap.Round,
            )
            drawCircle(
                color = canopyColor,
                radius = paneWidth * 0.042f * scale,
                center = Offset(tx, groundY - trunkH - paneWidth * 0.025f * scale),
            )
        }
        drawMiniTree(0.13f, paneBottom - paneHeight * 0.22f, 1.0f, treeLight)
        drawMiniTree(0.21f, paneBottom - paneHeight * 0.21f, 0.78f, treeDark)
        drawMiniTree(0.86f, paneBottom - paneHeight * 0.23f, 0.94f, treeLight)

        if (!isNight && !isRain && birdProgress in -0.15f..1.15f) {
            val bx = paneLeft + paneWidth * birdProgress
            val by = paneTop + paneHeight * 0.29f + sin(birdProgress * 4.0 * PI).toFloat() * paneHeight * 0.012f
            val span = paneWidth * 0.052f

            val backWing = Path().apply {
                moveTo(bx + span * 0.05f, by - span * 0.14f)
                quadraticTo(
                    bx - span * 0.06f, by - span * (0.52f + 0.28f * wingFlap),
                    bx - span * 0.34f, by - span * (0.64f + 0.32f * wingFlap),
                )
                quadraticTo(
                    bx - span * 0.28f, by - span * 0.22f,
                    bx - span * 0.14f, by - span * 0.04f,
                )
                close()
            }
            drawPath(backWing, color = Color(0xFF47665B))

            val tail = Path().apply {
                moveTo(bx - span * 0.30f, by + span * 0.04f)
                lineTo(bx - span * 0.96f, by + span * 0.10f)
                lineTo(bx - span * 0.84f, by + span * 0.24f)
                lineTo(bx - span * 0.24f, by + span * 0.18f)
                close()
            }
            drawPath(tail, color = Color(0xFF47665B))

            val body = Path().apply {
                moveTo(bx - span * 0.40f, by + span * 0.08f)
                quadraticTo(bx, by - span * 0.30f, bx + span * 0.38f, by - span * 0.14f)
                quadraticTo(bx + span * 0.46f, by + span * 0.26f, bx - span * 0.02f, by + span * 0.30f)
                quadraticTo(bx - span * 0.28f, by + span * 0.28f, bx - span * 0.40f, by + span * 0.08f)
                close()
            }
            drawPath(body, color = Color(0xFF5E8074))

            val belly = Path().apply {
                moveTo(bx - span * 0.14f, by + span * 0.26f)
                quadraticTo(bx + span * 0.22f, by + span * 0.30f, bx + span * 0.38f, by + span * 0.04f)
                quadraticTo(bx + span * 0.16f, by + span * 0.12f, bx - span * 0.14f, by + span * 0.26f)
                close()
            }
            drawPath(belly, color = Color(0xFFF2ECE0))

            val headCenter = Offset(bx + span * 0.42f, by - span * 0.18f)
            val headR = span * 0.27f
            drawCircle(color = Color(0xFF5E8074), radius = headR, center = headCenter)

            val beak = Path().apply {
                moveTo(headCenter.x + headR * 0.82f, headCenter.y - headR * 0.20f)
                lineTo(headCenter.x + headR * 1.48f, headCenter.y + headR * 0.04f)
                lineTo(headCenter.x + headR * 0.78f, headCenter.y + headR * 0.26f)
                close()
            }
            drawPath(beak, color = Color(0xFFE0A458))
            drawCircle(
                color = SsudamColors.TextPrimary,
                radius = headR * 0.19f,
                center = Offset(headCenter.x + headR * 0.34f, headCenter.y - headR * 0.10f),
            )

            val frontWing = Path().apply {
                moveTo(bx + span * 0.10f, by - span * 0.02f)
                quadraticTo(
                    bx - span * 0.06f, by - span * (0.20f + 0.68f * wingFlap) * 0.55f,
                    bx - span * 0.36f, by - span * (0.20f + 0.68f * wingFlap),
                )
                quadraticTo(
                    bx - span * 0.24f, by + span * 0.12f,
                    bx - span * 0.08f, by + span * 0.08f,
                )
                close()
            }
            drawPath(frontWing, color = Color(0xFF7CA495))
        }

        if (isRain) {
            val dropColor = if (isNight) Color(0xAA9FC4D0) else Color(0x99EEF6F8)
            val dropStroke = 1.6.dp.toPx()
            val dropCount = 14
            for (i in 0 until dropCount) {
                val baseX = ((i * 0.19f + 0.07f) % 1.0f)
                val fall = ((precipPhase * 1.4f + i * 0.23f) % 1.0f)
                val rx = paneLeft + paneWidth * baseX - fall * paneWidth * 0.06f
                val ry = paneTop + paneHeight * (fall * 1.08f - 0.06f)
                drawLine(
                    color = dropColor,
                    start = Offset(rx, ry),
                    end = Offset(rx - paneWidth * 0.018f, ry + paneHeight * 0.055f),
                    strokeWidth = dropStroke,
                    cap = StrokeCap.Round,
                )
            }
        } else if (isSnow) {
            val flakeColor = if (isNight) Color(0xCCF2F7F9) else Color(0xE6FFFFFF)
            val flakeCount = 14
            for (i in 0 until flakeCount) {
                val baseX = ((i * 0.21f + 0.05f) % 1.0f)
                val fall = ((precipPhase + i * 0.17f) % 1.0f)
                val sway = sin((fall * 2.0 * PI + i).toFloat()).toFloat() * paneWidth * 0.018f
                val fx = paneLeft + paneWidth * baseX + sway
                val fy = paneTop + paneHeight * (fall * 1.05f - 0.04f)
                val radius = paneWidth * if (i % 3 == 0) 0.012f else 0.0085f
                drawCircle(
                    color = flakeColor,
                    radius = radius,
                    center = Offset(fx, fy),
                )
            }
        }
    }

    val muntinWidth = framePad * 0.72f
    drawRect(
        color = SsudamColors.WindowFrame,
        topLeft = Offset(winLeft + winWidth * 0.5f - muntinWidth * 0.5f, paneTop),
        size = Size(muntinWidth, paneHeight),
    )
    drawRect(
        color = SsudamColors.WindowFrame,
        topLeft = Offset(paneLeft, winTop + winHeight * 0.56f - muntinWidth * 0.5f),
        size = Size(paneWidth, muntinWidth),
    )
}

private fun DrawScope.drawFullTabletop(u: Float, tableTopY: Float, propScale: Float) {
    val w = size.width
    val h = size.height
    val centerX = w * 0.5f
    val bevelY = tableTopY + u * 0.145f

    drawRect(
        color = SsudamColors.WoodTop,
        topLeft = Offset(0f, tableTopY),
        size = Size(w, bevelY - tableTopY),
    )
    drawRect(
        color = SsudamColors.WoodFront,
        topLeft = Offset(0f, bevelY),
        size = Size(w, (h - bevelY).coerceAtLeast(0f)),
    )
    drawLine(
        color = Color(0xFFCBB08A),
        start = Offset(0f, bevelY),
        end = Offset(w, bevelY),
        strokeWidth = 1.5.dp.toPx(),
    )
    drawRect(
        color = Color(0x16000000),
        topLeft = Offset(0f, bevelY),
        size = Size(w, 10.dp.toPx()),
    )

    val propBaseY = tableTopY + u * 0.075f
    val mugCenterX = centerX - u * 0.36f
    withTransform({
        scale(propScale, propScale, pivot = Offset(mugCenterX, propBaseY))
    }) {
        val mugW = u * 0.095f
        val mugH = u * 0.088f
        drawOval(
            color = Color(0x1A000000),
            topLeft = Offset(mugCenterX - mugW * 0.62f, propBaseY - u * 0.012f),
            size = Size(mugW * 1.24f, u * 0.026f),
        )
        drawArc(
            color = Color(0xFFE6E0D3),
            startAngle = -90f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(mugCenterX + mugW * 0.25f, propBaseY - mugH * 0.78f),
            size = Size(mugW * 0.45f, mugH * 0.52f),
            style = Stroke(width = 3.2.dp.toPx(), cap = StrokeCap.Round),
        )
        drawRoundRect(
            color = Color(0xFFFAF8F2),
            topLeft = Offset(mugCenterX - mugW * 0.5f, propBaseY - mugH),
            size = Size(mugW, mugH),
            cornerRadius = CornerRadius(7.dp.toPx(), 7.dp.toPx()),
        )
        drawRoundRect(
            color = SsudamColors.CardBorder,
            topLeft = Offset(mugCenterX - mugW * 0.5f, propBaseY - mugH),
            size = Size(mugW, mugH),
            cornerRadius = CornerRadius(7.dp.toPx(), 7.dp.toPx()),
            style = Stroke(width = 1.2.dp.toPx()),
        )
        val steamStroke = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
        for (dx in floatArrayOf(-mugW * 0.18f, mugW * 0.16f)) {
            val sx = mugCenterX + dx
            val sy = propBaseY - mugH - u * 0.015f
            val steam = Path().apply {
                moveTo(sx, sy)
                quadraticTo(sx - u * 0.014f, sy - u * 0.024f, sx, sy - u * 0.048f)
            }
            drawPath(steam, color = Color(0x88FFFFFF), style = steamStroke)
        }
    }

    val bookCenterX = centerX + u * 0.36f
    withTransform({
        scale(propScale, propScale, pivot = Offset(bookCenterX, propBaseY))
    }) {
        val bottomW = u * 0.155f
        val bookH = u * 0.032f
        drawOval(
            color = Color(0x1A000000),
            topLeft = Offset(bookCenterX - bottomW * 0.55f, propBaseY - u * 0.012f),
            size = Size(bottomW * 1.1f, u * 0.026f),
        )
        drawRoundRect(
            color = Color(0xFF4E7B6B),
            topLeft = Offset(bookCenterX - bottomW * 0.5f, propBaseY - bookH),
            size = Size(bottomW, bookH),
            cornerRadius = CornerRadius(5.dp.toPx(), 5.dp.toPx()),
        )
        drawRoundRect(
            color = Color(0xFFF3ECE0),
            topLeft = Offset(bookCenterX - bottomW * 0.44f, propBaseY - bookH * 2.02f),
            size = Size(bottomW * 0.88f, bookH * 0.94f),
            cornerRadius = CornerRadius(5.dp.toPx(), 5.dp.toPx()),
        )
        drawRoundRect(
            color = SsudamColors.Terracotta,
            topLeft = Offset(bookCenterX - bottomW * 0.44f, propBaseY - bookH * 2.02f),
            size = Size(u * 0.022f, bookH * 0.94f),
            cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
        )
    }
}

private fun DrawScope.drawFullPottedSprout(
    u: Float,
    tableTopY: Float,
    mood: SproutMood,
    swayDegrees: Float,
    totalScale: Float,
    isBlinking: Boolean,
    flowerScale: Float,
    listenPulse: Float,
    speakMouthPhase: Float,
) {
    val centerX = size.width * 0.5f
    val potBottomY = tableTopY + u * POT_BOTTOM_OFFSET_FACTOR

    drawOval(
        color = Color(0x22000000),
        topLeft = Offset(centerX - u * 0.21f * totalScale, potBottomY - u * 0.03f * totalScale),
        size = Size(u * 0.42f * totalScale, u * 0.06f * totalScale),
    )

    withTransform({
        scale(totalScale, totalScale, pivot = Offset(centerX, potBottomY))
    }) {
        val potHeight = u * 0.36f
        val rimHeight = u * 0.088f
        val rimTopY = potBottomY - potHeight
        val rimBottomY = rimTopY + rimHeight
        val potTopHalfW = u * 0.18f
        val potBotHalfW = u * 0.135f
        val rimHalfW = u * 0.21f

        withTransform({
            rotate(degrees = swayDegrees, pivot = Offset(centerX, rimTopY))
        }) {
            val stemBottomY = rimTopY + u * 0.014f
            val stemTopY = rimTopY - u * 0.095f
            drawLine(
                color = SsudamColors.SagePrimary,
                start = Offset(centerX, stemBottomY),
                end = Offset(centerX, stemTopY),
                strokeWidth = 5.2.dp.toPx(),
                cap = StrokeCap.Round,
            )

            val leftLeaf = Path().apply {
                moveTo(centerX, stemTopY + u * 0.02f)
                cubicTo(
                    centerX - u * 0.08f, stemTopY - u * 0.12f,
                    centerX - u * 0.22f, stemTopY - u * 0.12f,
                    centerX - u * 0.21f, stemTopY - u * 0.19f,
                )
                cubicTo(
                    centerX - u * 0.12f, stemTopY - u * 0.205f,
                    centerX - u * 0.035f, stemTopY - u * 0.13f,
                    centerX, stemTopY + u * 0.02f,
                )
                close()
            }
            drawPath(leftLeaf, color = SsudamColors.SagePrimary)
            drawLine(
                color = Color(0x55FFFFFF),
                start = Offset(centerX - u * 0.022f, stemTopY - u * 0.012f),
                end = Offset(centerX - u * 0.15f, stemTopY - u * 0.145f),
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Round,
            )

            val rightLeaf = Path().apply {
                moveTo(centerX, stemTopY + u * 0.016f)
                cubicTo(
                    centerX + u * 0.035f, stemTopY - u * 0.135f,
                    centerX + u * 0.135f, stemTopY - u * 0.21f,
                    centerX + u * 0.22f, stemTopY - u * 0.185f,
                )
                cubicTo(
                    centerX + u * 0.215f, stemTopY - u * 0.105f,
                    centerX + u * 0.098f, stemTopY - u * 0.045f,
                    centerX, stemTopY + u * 0.016f,
                )
                close()
            }
            drawPath(rightLeaf, color = SsudamColors.SageLight)
            drawLine(
                color = Color(0x66FFFFFF),
                start = Offset(centerX + u * 0.022f, stemTopY - u * 0.016f),
                end = Offset(centerX + u * 0.162f, stemTopY - u * 0.145f),
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Round,
            )

            if (flowerScale > 0.02f) {
                val flowerCenter = Offset(centerX, stemTopY - u * 0.12f)
                withTransform({
                    scale(flowerScale, flowerScale, pivot = flowerCenter)
                }) {
                    drawLine(
                        color = SsudamColors.SagePrimary,
                        start = Offset(centerX, stemTopY),
                        end = flowerCenter,
                        strokeWidth = 3.2.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                    val petalDistance = u * 0.036f
                    val petalRadius = u * 0.029f
                    for (i in 0 until 5) {
                        val angleRad = Math.toRadians((i * 72 - 90).toDouble())
                        val px = flowerCenter.x + (cos(angleRad) * petalDistance).toFloat()
                        val py = flowerCenter.y + (sin(angleRad) * petalDistance).toFloat()
                        drawCircle(
                            color = SsudamColors.FlowerCream,
                            radius = petalRadius,
                            center = Offset(px, py),
                        )
                    }
                    drawCircle(
                        color = SsudamColors.FlowerYellow,
                        radius = u * 0.031f,
                        center = flowerCenter,
                    )
                }
            }

            if (mood == SproutMood.LISTENING) {
                val arcColor = SsudamColors.SageLight.copy(alpha = listenPulse)
                val arcStroke = Stroke(width = 3.2.dp.toPx(), cap = StrokeCap.Round)
                drawArc(
                    color = arcColor,
                    startAngle = 148f,
                    sweepAngle = 56f,
                    useCenter = false,
                    topLeft = Offset(centerX - u * 0.32f, stemTopY - u * 0.205f),
                    size = Size(u * 0.125f, u * 0.17f),
                    style = arcStroke,
                )
                drawArc(
                    color = arcColor,
                    startAngle = -24f,
                    sweepAngle = 56f,
                    useCenter = false,
                    topLeft = Offset(centerX + u * 0.195f, stemTopY - u * 0.205f),
                    size = Size(u * 0.125f, u * 0.17f),
                    style = arcStroke,
                )
            }
        }

        val potBody = Path().apply {
            moveTo(centerX - potTopHalfW, rimBottomY - 2f)
            lineTo(centerX + potTopHalfW, rimBottomY - 2f)
            lineTo(centerX + potBotHalfW, potBottomY - u * 0.042f)
            quadraticTo(
                centerX + potBotHalfW, potBottomY,
                centerX + potBotHalfW - u * 0.042f, potBottomY,
            )
            lineTo(centerX - potBotHalfW + u * 0.042f, potBottomY)
            quadraticTo(
                centerX - potBotHalfW, potBottomY,
                centerX - potBotHalfW, potBottomY - u * 0.042f,
            )
            close()
        }
        drawPath(potBody, color = SsudamColors.Terracotta)

        val shadeBand = Path().apply {
            moveTo(centerX - potTopHalfW, rimBottomY - 2f)
            lineTo(centerX + potTopHalfW, rimBottomY - 2f)
            lineTo(centerX + potTopHalfW - u * 0.006f, rimBottomY + u * 0.03f)
            lineTo(centerX - potTopHalfW + u * 0.006f, rimBottomY + u * 0.03f)
            close()
        }
        drawPath(shadeBand, color = SsudamColors.TerracottaDark)

        drawRoundRect(
            color = SsudamColors.TerracottaRim,
            topLeft = Offset(centerX - rimHalfW, rimTopY),
            size = Size(rimHalfW * 2f, rimHeight),
            cornerRadius = CornerRadius(11.dp.toPx(), 11.dp.toPx()),
        )

        val eyeY = rimBottomY + u * 0.118f
        val eyeOffsetX = u * 0.068f
        val lensRadius = u * 0.052f
        val frameStroke = Stroke(width = 3.2.dp.toPx())

        drawCircle(
            color = Color(0x28FFFFFF),
            radius = lensRadius,
            center = Offset(centerX - eyeOffsetX, eyeY),
        )
        drawCircle(
            color = Color(0x28FFFFFF),
            radius = lensRadius,
            center = Offset(centerX + eyeOffsetX, eyeY),
        )
        drawCircle(
            color = SsudamColors.GlassesFrame,
            radius = lensRadius,
            center = Offset(centerX - eyeOffsetX, eyeY),
            style = frameStroke,
        )
        drawCircle(
            color = SsudamColors.GlassesFrame,
            radius = lensRadius,
            center = Offset(centerX + eyeOffsetX, eyeY),
            style = frameStroke,
        )
        drawLine(
            color = SsudamColors.GlassesFrame,
            start = Offset(centerX - eyeOffsetX + lensRadius, eyeY),
            end = Offset(centerX + eyeOffsetX - lensRadius, eyeY),
            strokeWidth = 2.8.dp.toPx(),
            cap = StrokeCap.Round,
        )
        drawLine(
            color = SsudamColors.GlassesFrame,
            start = Offset(centerX - potTopHalfW + u * 0.008f, eyeY - u * 0.008f),
            end = Offset(centerX - eyeOffsetX - lensRadius, eyeY),
            strokeWidth = 2.6.dp.toPx(),
            cap = StrokeCap.Round,
        )
        drawLine(
            color = SsudamColors.GlassesFrame,
            start = Offset(centerX + eyeOffsetX + lensRadius, eyeY),
            end = Offset(centerX + potTopHalfW - u * 0.008f, eyeY - u * 0.008f),
            strokeWidth = 2.6.dp.toPx(),
            cap = StrokeCap.Round,
        )

        val eyeStroke = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round)
        when {
            mood == SproutMood.SPEAKING -> {
                for (sign in intArrayOf(-1, 1)) {
                    val ex = centerX + sign * eyeOffsetX
                    drawArc(
                        color = SsudamColors.TextPrimary,
                        startAngle = 195f,
                        sweepAngle = 150f,
                        useCenter = false,
                        topLeft = Offset(ex - u * 0.02f, eyeY - u * 0.013f),
                        size = Size(u * 0.04f, u * 0.03f),
                        style = eyeStroke,
                    )
                }
            }
            mood == SproutMood.STOPPING || isBlinking -> {
                for (sign in intArrayOf(-1, 1)) {
                    val ex = centerX + sign * eyeOffsetX
                    drawLine(
                        color = SsudamColors.TextPrimary,
                        start = Offset(ex - u * 0.018f, eyeY),
                        end = Offset(ex + u * 0.018f, eyeY),
                        strokeWidth = 2.6.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                }
            }
            else -> {
                val eyeR = u * 0.018f
                for (sign in intArrayOf(-1, 1)) {
                    val ex = centerX + sign * eyeOffsetX
                    drawCircle(
                        color = SsudamColors.TextPrimary,
                        radius = eyeR,
                        center = Offset(ex, eyeY),
                    )
                    drawCircle(
                        color = Color.White,
                        radius = eyeR * 0.34f,
                        center = Offset(ex - eyeR * 0.32f, eyeY - eyeR * 0.32f),
                    )
                }
            }
        }

        val mouthY = eyeY + u * 0.078f
        if (mood == SproutMood.SPEAKING) {
            val openH = u * (0.02f + 0.022f * speakMouthPhase)
            drawOval(
                color = SsudamColors.TextPrimary,
                topLeft = Offset(centerX - u * 0.028f, mouthY - openH * 0.35f),
                size = Size(u * 0.056f, openH),
            )
        } else {
            val mouthPath = Path().apply {
                moveTo(centerX - u * 0.03f, mouthY - u * 0.005f)
                quadraticTo(
                    centerX, mouthY + u * 0.025f,
                    centerX + u * 0.03f, mouthY - u * 0.005f,
                )
            }
            drawPath(
                path = mouthPath,
                color = SsudamColors.TextPrimary,
                style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }
    }
}

@Composable
internal fun SsudamSproutPortrait(
    modifier: Modifier = Modifier,
) {
    val infinite = rememberInfiniteTransition(label = "loginSprout")
    val swayDegrees by infinite.animateFloat(
        initialValue = -2.2f,
        targetValue = 2.2f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3000, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "loginSproutSway",
    )
    var isBlinking by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(3600L)
            isBlinking = true
            delay(130L)
            isBlinking = false
        }
    }
    Canvas(modifier = modifier) {
        val u = minOf(size.width / 0.56f, size.height / 0.80f)
        val tableTopY = size.height * 0.86f - u * POT_BOTTOM_OFFSET_FACTOR
        drawFullPottedSprout(
            u = u,
            tableTopY = tableTopY,
            mood = SproutMood.IDLE,
            swayDegrees = swayDegrees,
            totalScale = 1f,
            isBlinking = isBlinking,
            flowerScale = 0f,
            listenPulse = 0f,
            speakMouthPhase = 0f,
        )
    }
}
