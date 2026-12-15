package com.example.smartglassescompanion

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

internal object SsudamColors {
    val PaperBg = Color(0xFFF6F5F0)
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
}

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
internal fun SsudamTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = SsudamLightColorScheme,
        content = content,
    )
}
