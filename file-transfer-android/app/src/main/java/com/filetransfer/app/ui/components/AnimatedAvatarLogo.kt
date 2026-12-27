package com.filetransfer.app.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.filetransfer.app.data.AvatarChoice
import com.filetransfer.app.ui.theme.PrimaryBlue
import com.filetransfer.app.ui.theme.SecondaryEmerald

/**
 * Custom animated vector portrait (Boy & Girl options) with eye blinking,
 * gentle head float, and an animated glowing ring halo matching the reference UI.
 */
@Composable
fun AnimatedAvatarLogo(
    avatar: AvatarChoice,
    size: Dp = 42.dp,
    animateRing: Boolean = true,
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(label = "avatarAnim")

    val ringAngle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "ringAngle"
    )

    val eyeOpenScale by transition.animateFloat(
        initialValue = 1f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = keyframes {
                durationMillis = 3400
                1f at 0
                1f at 2900
                0.08f at 3020
                1f at 3180
                1f at 3400
            },
            repeatMode = RepeatMode.Restart
        ),
        label = "eyeBlink"
    )

    val floatOffset by transition.animateFloat(
        initialValue = -1.6f,
        targetValue = 1.6f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1600),
            repeatMode = RepeatMode.Reverse
        ),
        label = "headFloat"
    )

    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = this.size.width
            val h = this.size.height
            val cx = w / 2f
            val cy = h / 2f
            val radius = minOf(w, h) / 2f

            // Outer animated glow ring
            val ringColors = if (avatar.isBoy) {
                listOf(PrimaryBlue, SecondaryEmerald, Color(0xFF93C5FD), PrimaryBlue)
            } else {
                listOf(Color(0xFFEC4899), Color(0xFF8B5CF6), SecondaryEmerald, Color(0xFFEC4899))
            }

            if (animateRing) {
                rotate(degrees = ringAngle, pivot = Offset(cx, cy)) {
                    drawCircle(
                        brush = Brush.sweepGradient(ringColors),
                        radius = radius - radius * 0.05f,
                        style = Stroke(width = (radius * 0.11f).coerceAtLeast(2.2f))
                    )
                }
            }

            // Medallion backdrop
            val bgColor = when (avatar) {
                AvatarChoice.BOY_BEARD -> Color(0xFFFFD8A8)
                AvatarChoice.BOY_TECH -> Color(0xFFD6EEFF)
                AvatarChoice.GIRL_BOB -> Color(0xFFFFDCE8)
                AvatarChoice.GIRL_STAR -> Color(0xFFE6DCFF)
            }
            val innerR = radius * 0.84f
            drawCircle(color = bgColor, radius = innerR, center = Offset(cx, cy))

            // Draw character inside gently animated Y bounce
            translate(top = floatOffset * (radius / 28f)) {
                drawCharacterPortrait(
                    avatar = avatar,
                    cx = cx,
                    cy = cy,
                    r = innerR,
                    eyeOpenScale = eyeOpenScale
                )
            }
        }
    }
}

private fun DrawScope.drawCharacterPortrait(
    avatar: AvatarChoice,
    cx: Float,
    cy: Float,
    r: Float,
    eyeOpenScale: Float
) {
    val skin = Color(0xFFF6C6A5)
    val skinShadow = Color(0xFFE5AE89)
    val hairDark = when (avatar) {
        AvatarChoice.BOY_BEARD -> Color(0xFF3E2723)
        AvatarChoice.BOY_TECH -> Color(0xFF283149)
        AvatarChoice.GIRL_BOB -> Color(0xFF2C1E2E)
        AvatarChoice.GIRL_STAR -> Color(0xFF3D243C)
    }

    // Shoulders / Shirt
    val shirtColor = when (avatar) {
        AvatarChoice.BOY_BEARD -> Color(0xFF3E4C9A)
        AvatarChoice.BOY_TECH -> Color(0xFF5A60EA)
        AvatarChoice.GIRL_BOB -> Color(0xFFE11D48)
        AvatarChoice.GIRL_STAR -> Color(0xFF7C3AED)
    }
    drawOval(
        color = shirtColor,
        topLeft = Offset(cx - r * 0.62f, cy + r * 0.34f),
        size = Size(r * 1.24f, r * 0.72f)
    )

    // Back hair for Girl styles
    if (!avatar.isBoy) {
        drawOval(
            color = hairDark,
            topLeft = Offset(cx - r * 0.56f, cy - r * 0.58f),
            size = Size(r * 1.12f, r * 1.12f)
        )
        if (avatar == AvatarChoice.GIRL_STAR) {
            // Top hair bun + golden star accent
            drawCircle(
                color = hairDark,
                radius = r * 0.22f,
                center = Offset(cx + r * 0.24f, cy - r * 0.62f)
            )
            drawCircle(
                color = Color(0xFFFBBF24),
                radius = r * 0.09f,
                center = Offset(cx + r * 0.24f, cy - r * 0.48f)
            )
        }
    }

    // Neck
    drawRoundRect(
        color = skinShadow,
        topLeft = Offset(cx - r * 0.13f, cy + r * 0.20f),
        size = Size(r * 0.26f, r * 0.25f),
        cornerRadius = CornerRadius(r * 0.08f, r * 0.08f)
    )

    // Ears
    drawCircle(color = skinShadow, radius = r * 0.10f, center = Offset(cx - r * 0.38f, cy + r * 0.02f))
    drawCircle(color = skinShadow, radius = r * 0.10f, center = Offset(cx + r * 0.38f, cy + r * 0.02f))

    if (avatar == AvatarChoice.GIRL_BOB) {
        // Pearl earrings
        drawCircle(color = Color.White, radius = r * 0.045f, center = Offset(cx - r * 0.38f, cy + r * 0.11f))
        drawCircle(color = Color.White, radius = r * 0.045f, center = Offset(cx + r * 0.38f, cy + r * 0.11f))
    }

    // Head
    drawOval(
        color = skin,
        topLeft = Offset(cx - r * 0.36f, cy - r * 0.42f),
        size = Size(r * 0.72f, r * 0.78f)
    )

    // Cheek blush
    val blushColor = if (avatar.isBoy) Color(0x28EF4444) else Color(0x45EC4899)
    drawCircle(color = blushColor, radius = r * 0.08f, center = Offset(cx - r * 0.20f, cy + r * 0.08f))
    drawCircle(color = blushColor, radius = r * 0.08f, center = Offset(cx + r * 0.20f, cy + r * 0.08f))

    // Eyes (animated blink!)
    val eyeH = (r * 0.09f * eyeOpenScale).coerceAtLeast(r * 0.018f)
    val eyeW = r * 0.08f
    drawOval(
        color = Color(0xFF1F2937),
        topLeft = Offset(cx - r * 0.19f, cy - r * 0.06f - eyeH / 2f),
        size = Size(eyeW, eyeH)
    )
    drawOval(
        color = Color(0xFF1F2937),
        topLeft = Offset(cx + r * 0.11f, cy - r * 0.06f - eyeH / 2f),
        size = Size(eyeW, eyeH)
    )
    if (eyeOpenScale > 0.5f) {
        drawCircle(color = Color.White, radius = r * 0.018f, center = Offset(cx - r * 0.16f, cy - r * 0.08f))
        drawCircle(color = Color.White, radius = r * 0.018f, center = Offset(cx + r * 0.14f, cy - r * 0.08f))
    }

    // Classic Boy Beard Style
    if (avatar == AvatarChoice.BOY_BEARD) {
        drawArc(
            color = hairDark,
            startAngle = 15f,
            sweepAngle = 150f,
            useCenter = true,
            topLeft = Offset(cx - r * 0.34f, cy - r * 0.02f),
            size = Size(r * 0.68f, r * 0.40f)
        )
        // Friendly glasses frame
        val frameStroke = Stroke(width = (r * 0.032f).coerceAtLeast(1.4f))
        drawCircle(color = Color(0xFF1F2937), radius = r * 0.11f, center = Offset(cx - r * 0.15f, cy - r * 0.05f), style = frameStroke)
        drawCircle(color = Color(0xFF1F2937), radius = r * 0.11f, center = Offset(cx + r * 0.15f, cy - r * 0.05f), style = frameStroke)
        drawLine(
            color = Color(0xFF1F2937),
            start = Offset(cx - r * 0.04f, cy - r * 0.05f),
            end = Offset(cx + r * 0.04f, cy - r * 0.05f),
            strokeWidth = (r * 0.028f).coerceAtLeast(1.2f)
        )
    }

    // Warm Smile
    val smileColor = if (avatar == AvatarChoice.BOY_BEARD) Color.White else Color(0xFF9F1239)
    drawArc(
        color = smileColor,
        startAngle = 15f,
        sweepAngle = 150f,
        useCenter = false,
        topLeft = Offset(cx - r * 0.12f, cy + r * 0.08f),
        size = Size(r * 0.24f, r * 0.13f),
        style = Stroke(width = (r * 0.038f).coerceAtLeast(1.5f), cap = StrokeCap.Round)
    )

    // Front Hair / Bangs + Headphones for Style 2
    val hairPath = Path().apply {
        moveTo(cx - r * 0.38f, cy - r * 0.16f)
        cubicTo(
            cx - r * 0.36f, cy - r * 0.56f,
            cx + r * 0.36f, cy - r * 0.56f,
            cx + r * 0.38f, cy - r * 0.16f
        )
        if (avatar.isBoy) {
            quadraticTo(cx + r * 0.10f, cy - r * 0.30f, cx - r * 0.12f, cy - r * 0.24f)
            quadraticTo(cx - r * 0.26f, cy - r * 0.22f, cx - r * 0.38f, cy - r * 0.16f)
        } else {
            quadraticTo(cx + r * 0.05f, cy - r * 0.18f, cx - r * 0.38f, cy - r * 0.18f)
        }
        close()
    }
    drawPath(path = hairPath, color = hairDark)

    if (avatar == AvatarChoice.BOY_TECH) {
        // Sleek Cyan Headphones
        drawArc(
            color = SecondaryEmerald,
            startAngle = 190f,
            sweepAngle = 160f,
            useCenter = false,
            topLeft = Offset(cx - r * 0.45f, cy - r * 0.54f),
            size = Size(r * 0.90f, r * 0.78f),
            style = Stroke(width = (r * 0.07f).coerceAtLeast(2.2f), cap = StrokeCap.Round)
        )
        drawRoundRect(
            color = PrimaryBlue,
            topLeft = Offset(cx - r * 0.48f, cy - r * 0.10f),
            size = Size(r * 0.12f, r * 0.24f),
            cornerRadius = CornerRadius(r * 0.06f, r * 0.06f)
        )
        drawRoundRect(
            color = PrimaryBlue,
            topLeft = Offset(cx + r * 0.36f, cy - r * 0.10f),
            size = Size(r * 0.12f, r * 0.24f),
            cornerRadius = CornerRadius(r * 0.06f, r * 0.06f)
        )
    }
}
