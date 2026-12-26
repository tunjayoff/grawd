package com.tunjayoff.grawd.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tunjayoff.grawd.data.SessionUsage
import com.tunjayoff.grawd.data.UsageResponse
import com.tunjayoff.grawd.ui.theme.AppStrings
import com.tunjayoff.grawd.ui.theme.LocalGrawdPalette
import com.tunjayoff.grawd.ui.theme.LocalStrings
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun CircleIconPill(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = LocalGrawdPalette.current.textPrimary,
    shape: Shape = CircleShape,
    width: Dp = 44.dp,
) {
    val palette = LocalGrawdPalette.current
    val edge = if (palette.isDark) Color(0xFF32343A) else palette.border
    Box(
        modifier = modifier
            .width(width)
            .height(44.dp)
            .clip(shape)
            .background(palette.pill)
            .border(1.dp, edge, shape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(20.dp),
        )
    }
}

/** How full the context of a chat is, or null when the workstation does not tell although there is a reply ([hasReply]), which must have used some. */
internal fun contextPercent(usage: SessionUsage?, hasReply: Boolean): Int? = when {
    usage != null && usage.size > 0 -> ((usage.used.toFloat() / usage.size.toFloat()) * 100f).toInt().coerceIn(0, 100)
    hasReply -> null
    else -> 0
}

/** The context of the chat, and nothing else: the limits of the plan are in the sheet that it opens. */
@Composable
fun ContextRingButton(
    percent: Int?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = CircleShape,
    width: Dp = 44.dp,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val clamped = (percent ?: 0).coerceIn(0, 100)
    val label = if (percent == null) s.contextWindow else "${s.contextWindow}: ${s.percentUsed(clamped)}"
    val arcColor = when {
        clamped >= 90 -> palette.rose
        clamped >= 70 -> palette.amber
        else -> palette.accent
    }
    val edge = if (palette.isDark) Color(0xFF32343A) else palette.border
    val trackColor = if (palette.isDark) Color(0xFF45474F) else Color(0xFFD0CFC8)
    Box(
        modifier = modifier
            .width(width)
            .height(44.dp)
            .clip(shape)
            .background(palette.pill)
            .border(1.dp, edge, shape)
            .clickable(onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(30.dp)) {
            val stroke = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round)
            drawArc(
                color = trackColor,
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                style = stroke,
            )
            if (clamped > 0) {
                drawArc(
                    color = arcColor,
                    startAngle = -90f,
                    sweepAngle = (clamped / 100f) * 360f,
                    useCenter = false,
                    style = stroke,
                )
            }
        }
        Text(
            text = if (percent == null) "–" else "$clamped",
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-0.3).sp,
            color = palette.textPrimary,
            modifier = Modifier.clearAndSetSemantics {},
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UsageBottomSheet(
    usage: UsageResponse,
    sessionUsage: SessionUsage? = null,
    isRefreshing: Boolean = false,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalGrawdPalette.current
    val s = LocalStrings.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val spinAngle = if (isRefreshing) {
        val infinite = rememberInfiniteTransition(label = "usageRefreshSpin")
        infinite.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(700, easing = LinearEasing), RepeatMode.Restart),
            label = "angle",
        )
    } else null

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.canvas,
        dragHandle = null,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 14.dp)
                .padding(bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = s.close, tint = palette.textPrimary)
                }
                Text(s.usageTitle, style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                IconButton(onClick = onRefresh, enabled = !isRefreshing) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = s.refresh,
                        tint = if (isRefreshing) palette.accent else palette.textPrimary,
                        modifier = Modifier.graphicsLayer { rotationZ = spinAngle?.value ?: 0f },
                    )
                }
            }

            if (sessionUsage != null && sessionUsage.size > 0) {
                Text(s.contextLabel, fontSize = 13.5.sp, color = palette.textSecondary)
                val pct = ((sessionUsage.used.toFloat() / sessionUsage.size.toFloat()) * 100f).toInt().coerceIn(0, 100)
                UsageBarCard(
                    title = s.contextWindow,
                    trailing = s.percentUsed(pct),
                    fraction = pct / 100f,
                    subtitle = s.tokensOf(formatTokenCount(sessionUsage.used), formatTokenCount(sessionUsage.size)),
                    barColor = palette.accent,
                )
            }

            Text(s.planLimits, fontSize = 13.5.sp, color = palette.textSecondary)
            if (usage.items.isEmpty()) {
                Text(s.noQuotaLoaded, fontSize = 14.sp, color = palette.textSecondary)
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    usage.items.forEach { item ->
                        val usedPct = (100 - item.remainingPercent).coerceIn(0, 100)
                        val barColor = when {
                            usedPct >= 95 -> palette.rose
                            usedPct >= 75 -> palette.amber
                            else -> palette.accent
                        }
                        val windowShort = s.localizeWindowName(item.window)
                        UsageBarCard(
                            title = "${item.group} · $windowShort",
                            trailing = s.percentUsed(usedPct),
                            fraction = usedPct / 100f,
                            subtitle = formatResetTime(item.resetAt, s),
                            barColor = barColor,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun UsageBarCard(
    title: String,
    trailing: String,
    fraction: Float,
    subtitle: String,
    barColor: androidx.compose.ui.graphics.Color,
) {
    val palette = LocalGrawdPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(palette.surface)
            .border(1.dp, palette.border, RoundedCornerShape(16.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, fontSize = 15.5.sp, fontWeight = FontWeight.Medium, color = palette.textPrimary)
            Text(trailing, fontSize = 14.sp, color = palette.textSecondary)
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(palette.surfaceSubtle),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction.coerceIn(0.02f, 1f))
                    .height(8.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(barColor),
            )
        }
        if (subtitle.isNotBlank()) {
            Text(subtitle, fontSize = 13.sp, color = palette.textSecondary)
        }
    }
}

private fun formatTokenCount(n: Int): String = when {
    n >= 1_000_000 -> "${String.format("%.0f", n / 1_000_000.0)}M"
    n >= 1_000 -> "${String.format("%.1f", n / 1_000.0)}k"
    else -> n.toString()
}

private fun formatResetTime(raw: String, s: AppStrings): String {
    if (raw.isBlank()) return ""
    return try {
        val instant = Instant.parse(raw)
        val local = instant.atZone(ZoneId.systemDefault())
        val locale = if (s.isTurkish) java.util.Locale.forLanguageTag("tr-TR") else java.util.Locale.ENGLISH
        s.resetsAt(local.format(DateTimeFormatter.ofPattern("EEE HH:mm", locale)))
    } catch (_: Exception) {
        ""
    }
}
