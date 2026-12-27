package com.filetransfer.app.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.filetransfer.app.ui.theme.MintTeal
import com.filetransfer.app.ui.theme.MintTealDeep
import com.filetransfer.app.ui.theme.SkyAzure

@Composable
fun StorageGaugeRing(
    percent: Int,
    size: Dp = 76.dp,
    strokeWidth: Dp = 10.dp,
    labelSize: TextUnit = 16.sp,
    subtitle: String? = null,
    trackColorOverride: Color? = null,
    centerBadgeColor: Color? = null,
    labelColorOverride: Color? = null,
    modifier: Modifier = Modifier
) {
    val clamped = percent.coerceIn(0, 100)
    val animatedSweep by animateFloatAsState(
        targetValue = (clamped / 100f) * 360f,
        animationSpec = tween(durationMillis = 700),
        label = "storageSweep"
    )
    val trackColor = trackColorOverride ?: MaterialTheme.colorScheme.surfaceVariant
    val labelColor = labelColorOverride ?: MaterialTheme.colorScheme.onSurface

    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center
    ) {
        if (centerBadgeColor != null) {
            Surface(
                shape = CircleShape,
                color = centerBadgeColor,
                shadowElevation = 2.dp,
                modifier = Modifier.size((size.value - strokeWidth.value * 1.9f).coerceAtLeast(24f).dp)
            ) {}
        }
        Canvas(modifier = Modifier.fillMaxSize()) {
            val strokePx = strokeWidth.toPx()
            drawArc(
                color = trackColor,
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                style = Stroke(width = strokePx, cap = StrokeCap.Round)
            )
            if (animatedSweep > 0f) {
                drawArc(
                    brush = Brush.sweepGradient(
                        colors = listOf(MintTeal, SkyAzure, MintTealDeep, MintTeal)
                    ),
                    startAngle = -90f,
                    sweepAngle = animatedSweep,
                    useCenter = false,
                    style = Stroke(width = strokePx, cap = StrokeCap.Round)
                )
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = "$clamped%",
                style = MaterialTheme.typography.titleMedium,
                fontSize = labelSize,
                fontWeight = FontWeight.ExtraBold,
                color = labelColor
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 9.sp,
                    color = labelColor.copy(alpha = 0.72f)
                )
            }
        }
    }
}
