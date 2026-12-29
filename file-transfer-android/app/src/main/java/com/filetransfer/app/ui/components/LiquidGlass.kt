package com.filetransfer.app.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.filetransfer.app.R
import com.filetransfer.app.ui.theme.MintTeal
import com.filetransfer.app.ui.theme.MintTealDeep
import com.filetransfer.app.ui.theme.SkyAzure
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Animated Mint-Teal (#3DDCCD) & Sky-Azure (#66B9F1) Liquid Glass ambient backdrop canvas.
 */
@Composable
fun LiquidGlassBackdrop(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val baseColor = if (isDark) Color(0xFF090D16) else Color(0xFFF6F8FC)

    val drift = rememberInfiniteTransition(label = "liquidMesh")
    val phaseA by drift.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 16_000, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "orbPhaseA"
    )
    val phaseB by drift.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 22_000, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "orbPhaseB"
    )

    Box(modifier = modifier.background(baseColor)) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width.coerceAtLeast(1f)
            val h = size.height.coerceAtLeast(1f)

            val c1 = Offset(
                x = w * (0.20f + 0.14f * cos(phaseA)),
                y = h * (0.10f + 0.08f * sin(phaseA))
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        MintTeal.copy(alpha = if (isDark) 0.28f else 0.25f),
                        SkyAzure.copy(alpha = if (isDark) 0.14f else 0.10f),
                        Color.Transparent
                    ),
                    center = c1,
                    radius = w * 0.85f
                ),
                center = c1,
                radius = w * 0.85f
            )

            val c2 = Offset(
                x = w * (0.86f + 0.10f * sin(phaseB)),
                y = h * (0.36f + 0.10f * cos(phaseB))
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        SkyAzure.copy(alpha = if (isDark) 0.26f else 0.22f),
                        MintTeal.copy(alpha = if (isDark) 0.12f else 0.09f),
                        Color.Transparent
                    ),
                    center = c2,
                    radius = w * 0.78f
                ),
                center = c2,
                radius = w * 0.78f
            )

            val c3 = Offset(
                x = w * (0.45f + 0.14f * cos(phaseB + 1.2f)),
                y = h * (0.88f + 0.06f * sin(phaseA + 0.8f))
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        MintTeal.copy(alpha = if (isDark) 0.20f else 0.16f),
                        SkyAzure.copy(alpha = if (isDark) 0.10f else 0.08f),
                        Color.Transparent
                    ),
                    center = c3,
                    radius = w * 0.70f
                ),
                center = c3,
                radius = w * 0.70f
            )
        }
        content()
    }
}

/**
 * Translucent iOS Liquid Glass card surface featuring vertical frosted sheen,
 * specular edge highlight, and spring bounce feedback.
 */
@Composable
fun LiquidGlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(24.dp),
    accentTint: Color? = null,
    elevation: Dp = 8.dp,
    onClick: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()

    val pressScale by animateFloatAsState(
        targetValue = if (onClick != null && pressed) 0.972f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "glassPressScale"
    )

    // Keep cards solid and readable so background elements never bleed through content
    val baseFill = if (isDark) Color(0xFF121A2A) else Color(0xFFFFFFFF)
    val topFill = if (accentTint != null) {
        androidx.compose.ui.graphics.lerp(baseFill, accentTint, if (isDark) 0.14f else 0.08f)
    } else {
        baseFill
    }
    val bottomFill = if (accentTint != null) {
        androidx.compose.ui.graphics.lerp(baseFill, accentTint, if (isDark) 0.04f else 0.03f)
    } else {
        if (isDark) Color(0xFF0E1523) else Color(0xFFF8FAFC)
    }

    val specularRim = Brush.verticalGradient(
        colors = if (isDark) {
            listOf(
                Color.White.copy(alpha = 0.14f),
                accentTint?.copy(alpha = 0.28f) ?: Color(0xFF283548),
                Color.White.copy(alpha = 0.05f)
            )
        } else {
            listOf(
                Color(0xFFE2E8F0),
                accentTint?.copy(alpha = 0.26f) ?: Color(0xFFE2E8F0),
                Color(0xFFCBD5E1)
            )
        }
    )

    val clickMod = if (onClick != null) {
        Modifier.clickable(
            interactionSource = interactionSource,
            indication = null,
            onClick = onClick
        )
    } else {
        Modifier
    }

    Surface(
        shape = shape,
        shadowElevation = elevation,
        color = baseFill,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = modifier.scale(pressScale)
    ) {
        Box(
            modifier = Modifier
                .clip(shape)
                .background(Brush.verticalGradient(listOf(topFill, bottomFill)))
                .border(BorderStroke(1.dp, specularRim), shape)
                .then(clickMod),
            content = content
        )
    }
}

/**
 * 100% opaque, inset-safe modal container for dialogs (Sign In, Security, Pair, Apps).
 * Guarantees zero background bleed-through, safe padding for cutouts/nav bars/IME,
 * and consistent width in both portrait and landscape orientations.
 */
@Composable
fun OpaqueModalContainer(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(24.dp),
    accentBorder: Color? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val modalBg = if (isDark) Color(0xFF121A2A) else Color(0xFFFFFFFF)
    val borderColor = accentBorder?.copy(alpha = if (isDark) 0.45f else 0.35f)
        ?: MaterialTheme.colorScheme.outlineVariant

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xA6030712))
            .safeDrawingPadding()
            .imePadding()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = shape,
            color = modalBg,
            contentColor = MaterialTheme.colorScheme.onSurface,
            border = BorderStroke(1.dp, borderColor),
            shadowElevation = 24.dp,
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
        ) {
            Column(content = content)
        }
    }
}

/**
 * Curved Notched Bottom Bar matching the Figma mockup with an elevated floating
 * center Mint-Sky transfer orb button.
 */
@Composable
fun NotchedLiquidBottomBar(
    hasActiveBadge: Boolean,
    onHomeClick: () -> Unit,
    onCenterTransferClick: () -> Unit,
    onProfileClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val barBg = if (isDark) Color(0xFF0E1D2B).copy(alpha = 0.94f) else Color.White.copy(alpha = 0.96f)
    val rimColor = if (isDark) MintTeal.copy(alpha = 0.25f) else Color(0xFFD6EEF2)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.BottomCenter
    ) {
        // Curved notched pill bar
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                val mid = w / 2f
                val cornerR = 26.dp.toPx()
                val notchWidth = 78.dp.toPx()
                val notchDepth = 28.dp.toPx()

                val path = Path().apply {
                    moveTo(cornerR, 0f)
                    lineTo(mid - notchWidth * 0.68f, 0f)
                    cubicTo(
                        mid - notchWidth * 0.42f, 0f,
                        mid - notchWidth * 0.36f, notchDepth,
                        mid, notchDepth
                    )
                    cubicTo(
                        mid + notchWidth * 0.36f, notchDepth,
                        mid + notchWidth * 0.42f, 0f,
                        mid + notchWidth * 0.68f, 0f
                    )
                    lineTo(w - cornerR, 0f)
                    quadraticTo(w, 0f, w, cornerR)
                    lineTo(w, h - cornerR)
                    quadraticTo(w, h, w - cornerR, h)
                    lineTo(cornerR, h)
                    quadraticTo(0f, h, 0f, h - cornerR)
                    lineTo(0f, cornerR)
                    quadraticTo(0f, 0f, cornerR, 0f)
                    close()
                }
                drawPath(path = path, color = barBg, style = Fill)
                drawPath(path = path, color = rimColor, style = Stroke(width = 1.2.dp.toPx()))
            }

            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 32.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                IconButton(onClick = onHomeClick, modifier = Modifier.size(44.dp)) {
                    Icon(
                        painter = painterResource(R.drawable.ic_home_nav),
                        contentDescription = "Home",
                        tint = MintTealDeep,
                        modifier = Modifier.size(24.dp)
                    )
                }

                Spacer(modifier = Modifier.width(64.dp))

                IconButton(onClick = onProfileClick, modifier = Modifier.size(44.dp)) {
                    Icon(
                        painter = painterResource(R.drawable.ic_person_nav),
                        contentDescription = "Account Profile",
                        tint = MintTealDeep,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
        }

        // Elevated Circular Gradient Center Transfer / Radar Orb
        Surface(
            onClick = onCenterTransferClick,
            shape = CircleShape,
            color = Color.Transparent,
            shadowElevation = 12.dp,
            border = BorderStroke(2.dp, Color.White.copy(alpha = if (isDark) 0.35f else 0.90f)),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .offset(y = (-24).dp)
                .size(58.dp)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxSize()
                    .background(Brush.linearGradient(listOf(SkyAzure, MintTeal)))
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_swap_horiz),
                    contentDescription = "Transfer & Nearby Radar",
                    tint = Color.White,
                    modifier = Modifier.size(26.dp)
                )
                if (hasActiveBadge) {
                    Surface(
                        shape = CircleShape,
                        color = Color(0xFF10B981),
                        border = BorderStroke(1.5.dp, Color.White),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                            .size(11.dp)
                    ) {}
                }
            }
        }
    }
}
