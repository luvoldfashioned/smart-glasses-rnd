package com.example.smartglassescompanion

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.cos
import kotlin.math.sin

@Composable
internal fun SsudamTopBar(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(SsudamSpacing.MinTouchTarget),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SsudamIconButton(
                contentDescription = "뒤로가기",
                onClick = onBack,
            ) {
                BackArrowIcon(tint = SsudamColors.TextPrimary)
            }
            Text(
                text = title,
                fontSize = 20.sp,
                fontWeight = FontWeight.ExtraBold,
                color = SsudamColors.TextPrimary,
            )
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = actions,
        )
    }
}

@Composable
internal fun SsudamIconButton(
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    active: Boolean = false,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = modifier
            .size(SsudamSpacing.MinTouchTarget)
            .clip(SsudamShapes.Circle)
            .then(
                if (active) Modifier.background(SsudamColors.SageTint)
                else Modifier
            )
            .semantics {
                this.contentDescription = contentDescription
                this.role = Role.Button
            }
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
internal fun SsudamUnderlineTabs(
    labels: List<String>,
    selectedIndex: Int,
    pageFraction: Float,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val count = labels.size.coerceAtLeast(1)
            val tabWidth = maxWidth / count
            val clampedFraction = pageFraction.coerceIn(0f, (count - 1).toFloat())
            val indicatorWidth = tabWidth * 0.56f
            val indicatorOffset = tabWidth * clampedFraction + (tabWidth - indicatorWidth) / 2f

            Column(modifier = Modifier.fillMaxWidth()) {
                Row(modifier = Modifier.fillMaxWidth()) {
                    labels.forEachIndexed { index, label ->
                        val selected = index == selectedIndex
                        val textColor by animateColorAsState(
                            targetValue = if (selected) SsudamColors.TextPrimary else SsudamColors.TextMuted,
                            animationSpec = tween(160),
                            label = "underlineTabText",
                        )
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(44.dp)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) { onSelect(index) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = label,
                                fontSize = 15.sp,
                                fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold,
                                color = textColor,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
                Box(modifier = Modifier.fillMaxWidth().height(2.5.dp)) {
                    HorizontalDivider(
                        thickness = 1.dp,
                        color = SsudamColors.SubtleDivider,
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                    Box(
                        modifier = Modifier
                            .offset(x = indicatorOffset)
                            .width(indicatorWidth)
                            .height(2.5.dp)
                            .clip(SsudamShapes.Capsule)
                            .background(SsudamColors.SagePrimary),
                    )
                }
            }
        }
    }
}

@Composable
internal fun SsudamSectionCard(
    modifier: Modifier = Modifier,
    padding: PaddingValues = PaddingValues(
        horizontal = SsudamSpacing.CardPaddingHorizontal,
        vertical = SsudamSpacing.CardPaddingVertical,
    ),
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = SsudamShapes.SectionCard,
        color = SsudamColors.CardSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(padding),
            content = content,
        )
    }
}

@Composable
internal fun SsudamTag(
    label: String,
    style: SsudamTagStyle,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = SsudamShapes.Tag,
        color = style.containerColor,
    ) {
        Text(
            text = label,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Bold,
            color = style.contentColor,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
        )
    }
}

@Composable
internal fun SsudamFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accentStyle: SsudamTagStyle? = null,
) {
    val activeBg = accentStyle?.containerColor ?: SsudamColors.TextPrimary
    val activeFg = accentStyle?.contentColor ?: Color.White
    val bg by animateColorAsState(
        targetValue = if (selected) activeBg else SsudamColors.CardSurface,
        animationSpec = tween(150),
        label = "filterChipBg",
    )
    val fg by animateColorAsState(
        targetValue = if (selected) activeFg else SsudamColors.TextSecondary,
        animationSpec = tween(150),
        label = "filterChipFg",
    )
    Surface(
        shape = SsudamShapes.Capsule,
        color = bg,
        border = if (selected) null else BorderStroke(1.dp, SsudamColors.SubtleDivider),
        modifier = modifier
            .clip(SsudamShapes.Capsule)
            .clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            fontSize = 12.5.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = fg,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

@Composable
internal fun SsudamSmallActionButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = false,
) {
    val containerColor = if (primary) SsudamColors.SagePrimary else SsudamColors.SageTint
    val contentColor = if (primary) Color.White else SsudamColors.SagePrimary
    Surface(
        shape = SsudamShapes.SecondaryButton,
        color = if (enabled) containerColor else containerColor.copy(alpha = 0.45f),
        modifier = modifier
            .clip(SsudamShapes.SecondaryButton)
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            color = if (enabled) contentColor else contentColor.copy(alpha = 0.6f),
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 8.dp),
        )
    }
}

@Composable
internal fun SsudamEmptyState(
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
) {
    SsudamSectionCard(
        modifier = modifier,
        padding = PaddingValues(horizontal = 24.dp, vertical = 28.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SsudamAvatarBadge(size = 44.dp)
            Text(
                text = title,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = SsudamColors.TextSecondary,
                textAlign = TextAlign.Center,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    color = SsudamColors.TextMuted,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
internal fun BackArrowIcon(
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = 20.dp,
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = this.size.minDimension * 0.11f
        val chevron = Path().apply {
            moveTo(w * 0.62f, h * 0.20f)
            lineTo(w * 0.30f, h * 0.50f)
            lineTo(w * 0.62f, h * 0.80f)
        }
        drawPath(
            path = chevron,
            color = tint,
            style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

@Composable
internal fun RefreshIcon(
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = 19.dp,
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val strokePx = this.size.minDimension * 0.11f
        val inset = strokePx * 1.3f
        drawArc(
            color = tint,
            startAngle = -50f,
            sweepAngle = 285f,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = Size(w - inset * 2f, h - inset * 2f),
            style = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        val tipX = w * 0.79f
        val tipY = h * 0.27f
        val arrow = Path().apply {
            moveTo(tipX - w * 0.23f, tipY + h * 0.03f)
            lineTo(tipX, tipY)
            lineTo(tipX - w * 0.03f, tipY - h * 0.22f)
        }
        drawPath(
            path = arrow,
            color = tint,
            style = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

@Composable
internal fun SearchIcon(
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = 19.dp,
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val strokePx = this.size.minDimension * 0.11f
        val radius = this.size.minDimension * 0.30f
        val center = Offset(w * 0.44f, h * 0.44f)
        drawCircle(
            color = tint,
            radius = radius,
            center = center,
            style = Stroke(width = strokePx),
        )
        drawLine(
            color = tint,
            start = Offset(center.x + radius * 0.72f, center.y + radius * 0.72f),
            end = Offset(w * 0.84f, h * 0.84f),
            strokeWidth = strokePx,
            cap = StrokeCap.Round,
        )
    }
}

@Composable
internal fun StarIcon(
    filled: Boolean,
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = 18.dp,
) {
    Canvas(modifier = modifier.size(size)) {
        val cx = this.size.width * 0.5f
        val cy = this.size.height * 0.52f
        val outerR = this.size.minDimension * 0.44f
        val innerR = outerR * 0.44f
        val path = Path()
        for (i in 0 until 10) {
            val r = if (i % 2 == 0) outerR else innerR
            val angle = Math.toRadians((-90.0 + i * 36.0))
            val x = cx + (r * cos(angle)).toFloat()
            val y = cy + (r * sin(angle)).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        if (filled) {
            drawPath(path = path, color = tint)
        } else {
            drawPath(
                path = path,
                color = tint,
                style = Stroke(
                    width = this.size.minDimension * 0.095f,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                ),
            )
        }
    }
}

@Composable
internal fun DragHandleIcon(
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = 18.dp,
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = this.size.minDimension * 0.105f
        for (ratio in listOf(0.28f, 0.50f, 0.72f)) {
            drawLine(
                color = tint,
                start = Offset(w * 0.18f, h * ratio),
                end = Offset(w * 0.82f, h * ratio),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
        }
    }
}

@Composable
internal fun ChevronIcon(
    expanded: Boolean,
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = 15.dp,
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = this.size.minDimension * 0.13f
        val path = Path().apply {
            if (expanded) {
                moveTo(w * 0.22f, h * 0.64f)
                lineTo(w * 0.50f, h * 0.34f)
                lineTo(w * 0.78f, h * 0.64f)
            } else {
                moveTo(w * 0.22f, h * 0.36f)
                lineTo(w * 0.50f, h * 0.66f)
                lineTo(w * 0.78f, h * 0.36f)
            }
        }
        drawPath(
            path = path,
            color = tint,
            style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

@Composable
internal fun NotebookOutlineIcon(
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = 16.dp,
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = this.size.minDimension * 0.105f
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.18f, h * 0.12f),
            size = Size(w * 0.66f, h * 0.76f),
            cornerRadius = CornerRadius(w * 0.12f, w * 0.12f),
            style = Stroke(width = stroke),
        )
        drawLine(
            color = tint,
            start = Offset(w * 0.34f, h * 0.36f),
            end = Offset(w * 0.68f, h * 0.36f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = tint,
            start = Offset(w * 0.34f, h * 0.56f),
            end = Offset(w * 0.60f, h * 0.56f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
    }
}

@Composable
internal fun CalendarOutlineIcon(
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = 18.dp,
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = this.size.minDimension * 0.10f
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.14f, h * 0.20f),
            size = Size(w * 0.72f, h * 0.66f),
            cornerRadius = CornerRadius(w * 0.12f, w * 0.12f),
            style = Stroke(width = stroke),
        )
        drawLine(
            color = tint,
            start = Offset(w * 0.32f, h * 0.11f),
            end = Offset(w * 0.32f, h * 0.28f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = tint,
            start = Offset(w * 0.68f, h * 0.11f),
            end = Offset(w * 0.68f, h * 0.28f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = tint,
            start = Offset(w * 0.14f, h * 0.42f),
            end = Offset(w * 0.86f, h * 0.42f),
            strokeWidth = stroke,
        )
    }
}

@Composable
internal fun HelpCircleIcon(
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = 19.dp,
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = this.size.minDimension * 0.10f
        drawCircle(
            color = tint,
            radius = this.size.minDimension * 0.42f,
            center = Offset(w * 0.50f, h * 0.50f),
            style = Stroke(width = stroke),
        )
        val qPath = Path().apply {
            moveTo(w * 0.39f, h * 0.38f)
            cubicTo(
                w * 0.39f, h * 0.27f,
                w * 0.62f, h * 0.27f,
                w * 0.61f, h * 0.39f,
            )
            cubicTo(
                w * 0.61f, h * 0.47f,
                w * 0.50f, h * 0.48f,
                w * 0.50f, h * 0.56f,
            )
        }
        drawPath(
            path = qPath,
            color = tint,
            style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        drawCircle(
            color = tint,
            radius = stroke * 0.62f,
            center = Offset(w * 0.50f, h * 0.69f),
        )
    }
}
