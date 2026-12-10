package com.riya.assistant.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Compress
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material.icons.filled.Screenshot
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.riya.assistant.R
import com.riya.assistant.core.model.AssistantState
import com.riya.assistant.ui.theme.NeonBlue
import com.riya.assistant.ui.theme.NeonCyan
import com.riya.assistant.ui.theme.NeonPurple
import com.riya.assistant.ui.theme.NeonViolet
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

data class NexaQuickChip(
    val label: String,
    val command: String,
    val icon: ImageVector,
    val tint: Color
)

/**
 * Gemini-style compact floating 3D circle bubble shown while touching/using the phone and speaking.
 */
@Composable
fun NexaMini3DCircleBubble(
    state: AssistantState,
    reducedMotion: Boolean,
    onTapBubble: () -> Unit,
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(label = "mini_3d_circle_bubble")
    val spinDeg by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = when (state) {
                    AssistantState.THINKING -> 2200
                    AssistantState.LISTENING -> 3200
                    AssistantState.SPEAKING -> 2800
                    else -> 6400
                },
                easing = LinearEasing
            ),
            repeatMode = RepeatMode.Restart
        ),
        label = "mini_bubble_spin"
    )
    val pulse by transition.animateFloat(
        initialValue = 0.94f,
        targetValue = 1.08f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "mini_bubble_pulse"
    )

    val ringColor = when (state) {
        AssistantState.LISTENING -> NeonCyan
        AssistantState.THINKING -> Color(0xFFC084FC)
        AssistantState.SPEAKING -> Color(0xFF34D399)
        else -> NeonBlue
    }

    Box(
        modifier = modifier
            .size(72.dp)
            .graphicsLayer {
                cameraDistance = 12f * density
                val s = if (reducedMotion) 1f else pulse
                scaleX = s
                scaleY = s
                rotationY = if (reducedMotion) 0f else 14f * sin(spinDeg * (PI.toFloat() / 180f))
            }
            .shadow(18.dp, CircleShape, ambientColor = ringColor, spotColor = NeonViolet)
            .clip(CircleShape)
            .background(
                Brush.radialGradient(
                    listOf(Color(0xFF101B38), Color(0xFF060A16))
                )
            )
            .clickable { onTapBubble() },
        contentAlignment = Alignment.Center
    ) {
        // 3D animated holographic border ring
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    rotationZ = if (reducedMotion) 0f else spinDeg
                }
        ) {
            drawCircle(
                brush = Brush.sweepGradient(listOf(NeonCyan, Color.White, NeonViolet, ringColor, NeonCyan)),
                style = Stroke(width = 3.dp.toPx())
            )
        }

        // Inner 3D animated plasma orb with dual gyroscopic rings
        RiyaAnimatedOrb(
            state = state,
            reducedMotion = reducedMotion,
            size = 58.dp,
            onClick = onTapBubble
        )
    }
}

@Composable
fun NexaGoogleStyleOverlayCard(
    assistantName: String,
    state: AssistantState,
    headlineText: String,
    subText: String,
    reducedMotion: Boolean,
    lowPerformance: Boolean,
    onOrbClick: () -> Unit,
    onShrinkToCircle: () -> Unit,
    onQuickCommand: (String) -> Unit,
    onExpandFullApp: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val chips = listOf(
        NexaQuickChip("Call", "call ", Icons.Default.Call, Color(0xFF34D399)),
        NexaQuickChip("WhatsApp", "whatsapp ", Icons.Default.Chat, Color(0xFF22C55E)),
        NexaQuickChip("Screenshot", "take screenshot", Icons.Default.Screenshot, NeonCyan),
        NexaQuickChip("UPI Pay", "pay 100 to ", Icons.Default.Payments, Color(0xFFC084FC))
    )

    val statusLabel = when (state) {
        AssistantState.LISTENING -> "LISTENING"
        AssistantState.THINKING -> "THINKING"
        AssistantState.SPEAKING -> "SPEAKING"
        else -> "READY"
    }

    val statusColor = when (state) {
        AssistantState.LISTENING -> NeonCyan
        AssistantState.THINKING -> Color(0xFFC084FC)
        AssistantState.SPEAKING -> Color(0xFF34D399)
        else -> Color(0xFF94A3B8)
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 8.dp)
            .graphicsLayer {
                cameraDistance = 18f * density
                rotationX = if (reducedMotion) 0f else 2.5f
            },
        shape = RoundedCornerShape(26.dp),
        color = Color(0xF2080D1C),
        border = BorderStroke(
            width = 1.2.dp,
            brush = Brush.horizontalGradient(
                listOf(
                    NeonCyan.copy(alpha = 0.75f),
                    NeonViolet.copy(alpha = 0.85f),
                    NeonCyan.copy(alpha = 0.75f)
                )
            )
        ),
        shadowElevation = 20.dp
    ) {
        Column(
            modifier = Modifier
                .background(
                    Brush.verticalGradient(
                        listOf(
                            Color(0xFF101933).copy(alpha = 0.78f),
                            Color(0xFF070B17).copy(alpha = 0.96f)
                        )
                    )
                )
                .padding(horizontal = 16.dp, vertical = 14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RiyaAnimatedOrb(
                    state = state,
                    reducedMotion = reducedMotion,
                    size = 48.dp,
                    onClick = onOrbClick
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = assistantName,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 1
                        )
                        Spacer(Modifier.width(8.dp))
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(statusColor.copy(alpha = 0.16f))
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = statusLabel,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = statusColor
                            )
                        }
                    }
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = headlineText.ifBlank { "Listening… speak now" },
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color(0xFFE2E8F0),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.width(4.dp))
                // Shrink to compact 3D floating circle button
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF141E38))
                        .clickable { onShrinkToCircle() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.Compress,
                        contentDescription = "Minimize to 3D Circle",
                        tint = NeonCyan,
                        modifier = Modifier.size(15.dp)
                    )
                }
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF141E38))
                        .clickable { onExpandFullApp() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.OpenInFull,
                        contentDescription = "Open Full App",
                        tint = NeonCyan,
                        modifier = Modifier.size(15.dp)
                    )
                }
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF231524))
                        .clickable { onDismiss() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "Close Popup",
                        tint = Color(0xFFFCA5A5),
                        modifier = Modifier.size(15.dp)
                    )
                }
            }

            if (!lowPerformance) {
                Spacer(Modifier.height(10.dp))
                NexaFluidWaveRibbon(
                    active = state == AssistantState.LISTENING || state == AssistantState.SPEAKING || state == AssistantState.THINKING,
                    reducedMotion = reducedMotion,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(24.dp)
                )
            }

            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                chips.forEach { chip ->
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .nexa3DPerspectiveCard(
                                reducedMotion = reducedMotion,
                                tiltXDeg = 2f,
                                tiltYDeg = -2f,
                                onClick = { onQuickCommand(chip.command) }
                            )
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF121B33))
                            .padding(vertical = 8.dp, horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            chip.icon,
                            contentDescription = chip.label,
                            tint = chip.tint,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = chip.label,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFFF1F5F9),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun NexaFluidWaveRibbon(
    active: Boolean,
    reducedMotion: Boolean,
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(label = "nexa_wave_ribbon")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = if (active) 1000 else 2500,
                easing = if (active) FastOutSlowInEasing else LinearEasing
            ),
            repeatMode = RepeatMode.Restart
        ),
        label = "wave_phase"
    )

    Canvas(modifier = modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val midY = h / 2f
        val amp = when {
            reducedMotion -> h * 0.22f
            !active -> h * 0.16f
            else -> h * 0.44f
        }
        val currentPhase = if (reducedMotion) 0.4f else phase

        val steps = 64
        val topWave = Path().apply {
            moveTo(0f, midY)
            for (i in 1..steps) {
                val t = i.toFloat() / steps
                val x = t * w
                val env = sin(t * PI).toFloat()
                val y = midY - env * amp * (0.6f + 0.4f * sin(currentPhase + t * 7.0).toFloat())
                lineTo(x, y)
            }
        }
        val bottomWave = Path().apply {
            moveTo(0f, midY)
            for (i in 1..steps) {
                val t = i.toFloat() / steps
                val x = t * w
                val env = sin(t * PI).toFloat()
                val y = midY + env * amp * (0.6f + 0.4f * cos(currentPhase - t * 7.0).toFloat())
                lineTo(x, y)
            }
        }

        drawLine(
            brush = Brush.horizontalGradient(
                listOf(Color.Transparent, NeonCyan.copy(alpha = 0.35f), NeonPurple.copy(alpha = 0.35f), Color.Transparent)
            ),
            start = Offset(0f, midY),
            end = Offset(w, midY),
            strokeWidth = 1.dp.toPx()
        )
        drawPath(
            topWave,
            brush = Brush.horizontalGradient(listOf(Color.Transparent, NeonCyan, Color.White, NeonBlue, Color.Transparent)),
            style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round)
        )
        drawPath(
            bottomWave,
            brush = Brush.horizontalGradient(listOf(Color.Transparent, NeonViolet, NeonPurple, NeonCyan, Color.Transparent)),
            style = Stroke(width = 2.0.dp.toPx(), cap = StrokeCap.Round)
        )
    }
}

@Composable
fun NexaRoamingParrotsAroundPopup(
    reducedMotion: Boolean,
    lowPerformance: Boolean,
    modifier: Modifier = Modifier
) {
    if (lowPerformance) return

    val transition = rememberInfiniteTransition(label = "popup_3d_parrots")
    val orbitAngle by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 4800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "popup_3d_orbit"
    )
    val wingPhase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 360, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "popup_3d_wings"
    )

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val wPx = constraints.maxWidth.toFloat()
        val hPx = constraints.maxHeight.toFloat()
        val centerX = wPx * 0.5f
        val centerY = hPx * 0.48f
        val rx = (wPx * 0.44f).coerceAtLeast(32f)
        val ry = (hPx * 0.34f).coerceAtLeast(24f)
        val parrotDp = 42.dp
        val halfPx = with(LocalDensity.current) { parrotDp.toPx() * 0.5f }

        val count = 4
        for (i in 0 until count) {
            val phaseOffset = i * ((2.0 * PI).toFloat() / count)
            val theta = if (reducedMotion) phaseOffset else orbitAngle + phaseOffset
            val px = centerX + cos(theta) * rx - halfPx
            val py = centerY + sin(theta) * ry - halfPx
            val depthFront = (sin(theta) + 1f) * 0.5f // 0 = back, 1 = front
            val zScale = 0.78f + 0.32f * depthFront
            val flap = if (reducedMotion) 0.25f else sin(wingPhase + phaseOffset)
            val headingDeg = (theta * (180.0 / PI)).toFloat() + 90f

            Image(
                painter = painterResource(id = R.drawable.nexa_lovebirds_3d),
                contentDescription = "Meghna 3D Parrot",
                modifier = Modifier
                    .size(parrotDp)
                    .graphicsLayer {
                        cameraDistance = 12f * density
                        translationX = px
                        translationY = py
                        rotationX = 16f * sin(theta)
                        rotationY = 28f * cos(theta)
                        rotationZ = headingDeg + 14f * flap
                        scaleX = zScale
                        scaleY = (0.84f + 0.24f * flap) * zScale
                        alpha = (0.76f + 0.24f * depthFront).coerceIn(0.65f, 1f)
                    }
            )
        }
    }
}
