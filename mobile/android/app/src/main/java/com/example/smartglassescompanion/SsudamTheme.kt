package com.example.smartglassescompanion

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal object SsudamColors {
    val PaperBg = Color(0xFFF6F5F0)
    val CaregiverBg = Color(0xFFF5F6F8)
    val WallWarm = Color(0xFFF1EEE4)
    val CardSurface = Color(0xFFFFFFFF)
    val CardBorder = Color(0xFFE2E5DD)
    val SagePrimary = Color(0xFF2F5D50)
    val SageLight = Color(0xFF5F917F)
    val SageTint = Color(0xFFE5EFEA)
    val Terracotta = Color(0xFFC4533A)
    val TerracottaRim = Color(0xFFD66A4E)
    val TerracottaDark = Color(0xFFA6412B)
    val FlowerYellow = Color(0xFFF2C96B)
    val FlowerCream = Color(0xFFFFF6D6)
    val WindowSky = Color(0xFFDCEBE5)
    val WindowFrame = Color(0xFFFAF8F2)
    val WoodTop = Color(0xFFE7D7BC)
    val WoodFront = Color(0xFFD2BA96)
    val GlassesFrame = Color(0xFF1E3A32)
    val TextPrimary = Color(0xFF1D2421)
    val TextSecondary = Color(0xFF5A6661)
    val TextMuted = Color(0xFF8C9691)
    val SubtleDivider = Color(0xFFF0EDE6)
    val StatusConnected = Color(0xFF2E9E5B)
    val StatusPending = Color(0xFFD99B26)
    val StatusDisconnected = Color(0xFFA8ADA9)

    val TagScheduleBg = Color(0xFFE6F0EC)
    val TagScheduleFg = Color(0xFF265649)
    val TagMedicationBg = Color(0xFFFCEBE7)
    val TagMedicationFg = Color(0xFFB8452D)
    val TagMealBg = Color(0xFFFFF3DC)
    val TagMealFg = Color(0xFF94620E)
    val TagPreferenceBg = Color(0xFFE8EFF7)
    val TagPreferenceFg = Color(0xFF345B87)
    val TagBookmarkBg = Color(0xFFFFF6DB)
    val TagBookmarkFg = Color(0xFFC58B16)
    val TagNeutralBg = Color(0xFFEFEDE7)
    val TagNeutralFg = Color(0xFF5A6661)

    val AuthorDaughterBg = Color(0xFFFCECF0)
    val AuthorDaughterFg = Color(0xFFA83E5B)
    val AuthorSonBg = Color(0xFFE7EFF8)
    val AuthorSonFg = Color(0xFF2F5B8A)
    val AuthorCaregiverBg = Color(0xFFE6F0EC)
    val AuthorCaregiverFg = Color(0xFF265649)
    val AuthorCustomBg = Color(0xFFF3ECFA)
    val AuthorCustomFg = Color(0xFF62438C)
}

internal object SsudamShapes {
    val SectionCard = RoundedCornerShape(20.dp)
    val ItemCard = RoundedCornerShape(16.dp)
    val PrimaryButton = RoundedCornerShape(15.dp)
    val SecondaryButton = RoundedCornerShape(12.dp)
    val Input = RoundedCornerShape(13.dp)
    val Tag = RoundedCornerShape(7.dp)
    val Capsule = RoundedCornerShape(50)
    val Circle = CircleShape
}

internal object SsudamSpacing {
    val ScreenHorizontal = 20.dp
    val ScreenVertical = 12.dp
    val SectionGap = 14.dp
    val CardPaddingHorizontal = 18.dp
    val CardPaddingVertical = 16.dp
    val ItemGap = 10.dp
    val MinTouchTarget = 48.dp
}

internal data class SsudamTagStyle(
    val containerColor: Color,
    val contentColor: Color,
)

internal fun categoryTagStyle(category: String): SsudamTagStyle = when (category) {
    "schedule" -> SsudamTagStyle(SsudamColors.TagScheduleBg, SsudamColors.TagScheduleFg)
    "medication" -> SsudamTagStyle(SsudamColors.TagMedicationBg, SsudamColors.TagMedicationFg)
    "meal" -> SsudamTagStyle(SsudamColors.TagMealBg, SsudamColors.TagMealFg)
    "preference" -> SsudamTagStyle(SsudamColors.TagPreferenceBg, SsudamColors.TagPreferenceFg)
    else -> SsudamTagStyle(SsudamColors.TagNeutralBg, SsudamColors.TagNeutralFg)
}

internal fun authorTagStyle(author: String): SsudamTagStyle {
    val normalized = author.trim()
    return when {
        normalized.contains("딸") || normalized.contains("따님") ->
            SsudamTagStyle(SsudamColors.AuthorDaughterBg, SsudamColors.AuthorDaughterFg)
        normalized.contains("아들") || normalized.contains("아드님") ->
            SsudamTagStyle(SsudamColors.AuthorSonBg, SsudamColors.AuthorSonFg)
        normalized == "보호자" || normalized == "가족" ->
            SsudamTagStyle(SsudamColors.AuthorCaregiverBg, SsudamColors.AuthorCaregiverFg)
        else -> SsudamTagStyle(SsudamColors.AuthorCustomBg, SsudamColors.AuthorCustomFg)
    }
}

internal val SsudamFontFamily = FontFamily(
    Font(R.font.nanum_square_round_r, FontWeight.Normal),
    Font(R.font.nanum_square_round_r, FontWeight.Medium),
    Font(R.font.nanum_square_round_b, FontWeight.SemiBold),
    Font(R.font.nanum_square_round_b, FontWeight.Bold),
    Font(R.font.nanum_square_round_eb, FontWeight.ExtraBold),
)

private val BaseTypography = Typography()
private val SsudamTypography = Typography(
    displayLarge = BaseTypography.displayLarge.copy(fontFamily = FontFamily.SansSerif),
    displayMedium = BaseTypography.displayMedium.copy(fontFamily = FontFamily.SansSerif),
    displaySmall = BaseTypography.displaySmall.copy(fontFamily = FontFamily.SansSerif),
    headlineLarge = BaseTypography.headlineLarge.copy(fontFamily = FontFamily.SansSerif),
    headlineMedium = BaseTypography.headlineMedium.copy(fontFamily = FontFamily.SansSerif),
    headlineSmall = BaseTypography.headlineSmall.copy(fontFamily = FontFamily.SansSerif),
    titleLarge = BaseTypography.titleLarge.copy(fontFamily = FontFamily.SansSerif),
    titleMedium = BaseTypography.titleMedium.copy(fontFamily = FontFamily.SansSerif),
    titleSmall = BaseTypography.titleSmall.copy(fontFamily = FontFamily.SansSerif),
    bodyLarge = BaseTypography.bodyLarge.copy(fontFamily = FontFamily.SansSerif),
    bodyMedium = BaseTypography.bodyMedium.copy(fontFamily = FontFamily.SansSerif),
    bodySmall = BaseTypography.bodySmall.copy(fontFamily = FontFamily.SansSerif),
    labelLarge = BaseTypography.labelLarge.copy(fontFamily = FontFamily.SansSerif),
    labelMedium = BaseTypography.labelMedium.copy(fontFamily = FontFamily.SansSerif),
    labelSmall = BaseTypography.labelSmall.copy(fontFamily = FontFamily.SansSerif),
)

private val SsudamLightColorScheme = lightColorScheme(
    primary = SsudamColors.SagePrimary,
    onPrimary = Color.White,
    primaryContainer = SsudamColors.SageTint,
    onPrimaryContainer = SsudamColors.SagePrimary,
    secondary = SsudamColors.SageLight,
    onSecondary = Color.White,
    background = SsudamColors.PaperBg,
    onBackground = SsudamColors.TextPrimary,
    surface = SsudamColors.CardSurface,
    onSurface = SsudamColors.TextPrimary,
    surfaceVariant = SsudamColors.WallWarm,
    onSurfaceVariant = SsudamColors.TextSecondary,
    outline = SsudamColors.CardBorder,
    error = SsudamColors.Terracotta,
    onError = Color.White,
)

@Composable
internal fun SsudamWordmark(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(modifier = Modifier.size(22.dp)) {
            val s = size.minDimension
            val cx = s * 0.50f
            val stemBottom = s * 0.88f
            val stemTop = s * 0.54f
            drawLine(
                color = SsudamColors.SagePrimary,
                start = Offset(cx, stemBottom),
                end = Offset(cx, stemTop),
                strokeWidth = s * 0.11f,
                cap = StrokeCap.Round,
            )
            val leftLeaf = Path().apply {
                moveTo(cx, stemTop + s * 0.04f)
                cubicTo(cx - s * 0.34f, stemTop + s * 0.04f, cx - s * 0.44f, stemTop - s * 0.22f, cx - s * 0.38f, stemTop - s * 0.38f)
                cubicTo(cx - s * 0.14f, stemTop - s * 0.42f, cx - s * 0.02f, stemTop - s * 0.20f, cx, stemTop + s * 0.04f)
                close()
            }
            drawPath(leftLeaf, color = SsudamColors.SagePrimary)
            val rightLeaf = Path().apply {
                moveTo(cx, stemTop + s * 0.02f)
                cubicTo(cx + s * 0.02f, stemTop - s * 0.22f, cx + s * 0.18f, stemTop - s * 0.44f, cx + s * 0.42f, stemTop - s * 0.36f)
                cubicTo(cx + s * 0.44f, stemTop - s * 0.14f, cx + s * 0.28f, stemTop + s * 0.04f, cx, stemTop + s * 0.02f)
                close()
            }
            drawPath(rightLeaf, color = SsudamColors.SageLight)
        }
        Text(
            text = "쓰담",
            fontFamily = SsudamFontFamily,
            fontSize = 25.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = (-0.5).sp,
            color = SsudamColors.SagePrimary,
        )
    }
}

@Composable
internal fun ReconnectArrowIcon(
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.size(13.dp)) {
        val strokePx = size.minDimension * 0.14f
        val inset = strokePx
        drawArc(
            color = tint,
            startAngle = -55f,
            sweepAngle = 290f,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = Size(size.width - inset * 2f, size.height - inset * 2f),
            style = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        val tipX = size.width * 0.80f
        val tipY = size.height * 0.25f
        val arrow = Path().apply {
            moveTo(tipX - size.width * 0.24f, tipY + size.height * 0.03f)
            lineTo(tipX, tipY)
            lineTo(tipX - size.width * 0.03f, tipY - size.height * 0.22f)
        }
        drawPath(
            path = arrow,
            color = tint,
            style = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

@Composable
internal fun SsudamTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = SsudamLightColorScheme,
        typography = SsudamTypography,
        content = content,
    )
}
