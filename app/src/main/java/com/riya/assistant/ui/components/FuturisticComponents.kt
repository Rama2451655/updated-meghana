package com.riya.assistant.ui.components

import android.content.Context
import androidx.compose.foundation.border
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.riya.assistant.R
import com.riya.assistant.core.model.AssistantState
import com.riya.assistant.ui.theme.AmoledVoid
import com.riya.assistant.ui.theme.NeonBlue
import com.riya.assistant.ui.theme.NeonCyan
import com.riya.assistant.ui.theme.NeonPurple
import com.riya.assistant.ui.theme.NeonViolet
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Smoothed phone tilt in roughly -1..1 (x = left/right, y = forward/back).
 * Read it ONLY inside graphicsLayer/draw lambdas so 60 Hz updates never recompose.
 * The accelerometer needs no permission and is unregistered when leaving composition.
 */
@Composable
fun rememberDeviceTilt(enabled: Boolean = true): State<Offset> {
    val context = LocalContext.current
    val tilt = remember { mutableStateOf(Offset.Zero) }
    DisposableEffect(enabled) {
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val accel = sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (!enabled || sm == null || accel == null) {
            tilt.value = Offset.Zero
            onDispose { }
        } else {
            val listener = object : SensorEventListener {
                override fun onSensorChanged(e: SensorEvent) {
                    val tx = (-e.values[0] / 9.81f).coerceIn(-1f, 1f)
                    val ty = (e.values[1] / 9.81f - 0.55f).coerceIn(-1f, 1f) // 0.55 ~ held at an angle
                    val cur = tilt.value
                    tilt.value = Offset(cur.x + (tx - cur.x) * 0.14f, cur.y + (ty - cur.y) * 0.14f)
                }
                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
            }
            sm.registerListener(listener, accel, SensorManager.SENSOR_DELAY_GAME)
            onDispose { sm.unregisterListener(listener) }
        }
    }
    return tilt
}

/**
 * Reusable 3D press-and-perspective modifier for cards, pills, and buttons across the entire app.
 */
fun Modifier.nexa3DPerspectiveCard(
    reducedMotion: Boolean = false,
    tiltXDeg: Float = 2.2f,
    tiltYDeg: Float = -2.2f,
    onClick: (() -> Unit)? = null
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed && !reducedMotion) 0.965f else 1f,
        animationSpec = spring(dampingRatio = 0.56f, stiffness = 520f),
        label = "nexa_3d_press_scale"
    )
    val pressRotX by animateFloatAsState(
        targetValue = if (pressed && !reducedMotion) 6.5f else if (reducedMotion) 0f else tiltXDeg,
        animationSpec = spring(dampingRatio = 0.7f, stiffness = 360f),
        label = "nexa_3d_press_rotx"
    )

    val clickableMod = if (onClick != null) {
        this.clickable(
            interactionSource = interactionSource,
            indication = null,
            onClick = onClick
        )
    } else {
        this
    }

    clickableMod.graphicsLayer {
        cameraDistance = 16f * density
        scaleX = pressScale
        scaleY = pressScale
        rotationX = pressRotX
        rotationY = if (reducedMotion) 0f else tiltYDeg
    }
}

/** One shared accelerometer feed for the whole app (provided by [FuturisticBackdrop]). */
val LocalDeviceTilt = compositionLocalOf<State<Offset>> { mutableStateOf(Offset.Zero) }

@Composable
fun FuturisticBackdrop(
    reducedMotion: Boolean,
    lowPerformance: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val tilt = rememberDeviceTilt(enabled = !reducedMotion && !lowPerformance)
    val transition = rememberInfiniteTransition(label = "backdrop_3d")
    val drift by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 11_000, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "drift_3d"
    )
    val depthWave by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 16_000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "depth_wave_3d"
    )

    Box(modifier = modifier.fillMaxSize().background(AmoledVoid)) {
        if (!lowPerformance) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                val t = tilt.value
                val shift = if (reducedMotion) 0.5f else drift
                val wave = if (reducedMotion) 0f else depthWave
                val par = 22.dp.toPx()

                // Deep nebula clouds (far layer: moves least with the phone)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(NeonCyan.copy(alpha = 0.18f), Color.Transparent),
                        center = Offset(w * (0.20f + 0.18f * shift) - t.x * par * 0.4f, h * 0.16f - t.y * par * 0.4f),
                        radius = size.minDimension * 0.72f
                    )
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(NeonViolet.copy(alpha = 0.22f), Color.Transparent),
                        center = Offset(w * (0.84f - 0.18f * shift) - t.x * par * 0.4f, h * 0.72f - t.y * par * 0.4f),
                        radius = size.minDimension * 0.78f
                    )
                )

                // True-perspective neon floor: lines converge on a vanishing point and glide toward you
                val hz = h * 0.56f
                val vpX = w * 0.5f + t.x * w * 0.07f
                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(Color.Transparent, NeonCyan.copy(alpha = 0.14f), Color.Transparent),
                        startY = hz - 46.dp.toPx(),
                        endY = hz + 46.dp.toPx()
                    ),
                    topLeft = Offset(0f, hz - 46.dp.toPx()),
                    size = Size(w, 92.dp.toPx())
                )
                for (i in -9..9) {
                    drawLine(
                        color = NeonViolet.copy(alpha = 0.13f),
                        start = Offset(vpX + i * w * 0.02f, hz),
                        end = Offset(vpX + i * w * 0.26f, h),
                        strokeWidth = 1.dp.toPx()
                    )
                }
                val rows = 9
                val scroll = if (reducedMotion) 0f else (wave / (2f * PI.toFloat()) * 5f) % 1f
                for (g in 0 until rows) {
                    val f = (g + scroll) / rows
                    val y = hz + (h - hz) * f * f
                    drawLine(
                        color = NeonCyan.copy(alpha = 0.05f + 0.22f * f),
                        start = Offset(0f, y),
                        end = Offset(w, y),
                        strokeWidth = (0.6f + 1.4f * f).dp.toPx()
                    )
                }

                // Three-depth parallax starfield: near stars slide further as you tilt the phone
                val particleCount = if (reducedMotion) 12 else 40
                for (i in 0 until particleCount) {
                    val zDepth = ((i % 3) + 1) / 3f
                    val angle = (i * 2.39996) + (wave * 0.25f * zDepth)
                    val radiusFactor = ((i % 7) + 1) / 8f
                    val px = w * 0.5f + cos(angle).toFloat() * w * 0.46f * radiusFactor + t.x * par * zDepth
                    val py = h * 0.5f + sin(angle).toFloat() * h * 0.46f * radiusFactor + t.y * par * zDepth
                    val col = if (i % 2 == 0) NeonCyan else NeonPurple
                    drawCircle(color = col.copy(alpha = 0.10f * zDepth), radius = (3.6f + 5f * zDepth), center = Offset(px, py))
                    drawCircle(color = col.copy(alpha = 0.20f + 0.40f * zDepth), radius = (1.2f + 2.2f * zDepth), center = Offset(px, py))
                }
            }
        }
        CompositionLocalProvider(LocalDeviceTilt provides tilt) { content() }
    }
}

/**
 * A 3D glass slab: visible thickness (stacked extrusion), accent under-glow, gradient bevel border,
 * and a specular sheen that slides across the face as the phone tilts.
 */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    accentColor: Color = NeonCyan.copy(alpha = 0.68f),
    reducedMotion: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    val tilt = LocalDeviceTilt.current
    val shape = RoundedCornerShape(24.dp)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                cameraDistance = 18f * density
                val t = tilt.value
                rotationX = if (reducedMotion) 0f else 1.5f + t.y * 4f
                rotationY = if (reducedMotion) 0f else -1.5f + t.x * 5f
            }
            .drawBehind {
                val r = CornerRadius(24.dp.toPx(), 24.dp.toPx())
                // under-glow on the "floor" below the slab
                drawOval(
                    brush = Brush.radialGradient(
                        colors = listOf(accentColor.copy(alpha = 0.30f), Color.Transparent),
                        center = Offset(size.width / 2f, size.height + 4.dp.toPx()),
                        radius = size.width * 0.45f
                    ),
                    topLeft = Offset(size.width * 0.08f, size.height - 6.dp.toPx()),
                    size = Size(size.width * 0.84f, 22.dp.toPx())
                )
                // slab thickness
                for (i in 4 downTo 1) {
                    drawRoundRect(
                        color = Color(0xFF03060E).copy(alpha = 0.50f + 0.10f * (4 - i)),
                        topLeft = Offset(i * 1.2.dp.toPx(), i * 1.9.dp.toPx()),
                        size = size,
                        cornerRadius = r
                    )
                }
            }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(
                    Brush.linearGradient(
                        listOf(Color(0xFF1B2A4C), Color(0xFF0E1832), Color(0xFF070C1B))
                    )
                )
                .border(
                    width = 1.3.dp,
                    brush = Brush.linearGradient(
                        listOf(accentColor, NeonPurple.copy(alpha = 0.45f), Color.White.copy(alpha = 0.08f), NeonViolet.copy(alpha = 0.65f))
                    ),
                    shape = shape
                )
                .drawWithContent {
                    drawContent()
                    val t = tilt.value
                    val cx = size.width * (0.25f + t.x * 0.30f)
                    drawRect(
                        brush = Brush.linearGradient(
                            colors = listOf(Color.Transparent, Color.White.copy(alpha = 0.11f), Color.Transparent),
                            start = Offset(cx - size.width * 0.28f, 0f),
                            end = Offset(cx + size.width * 0.28f, size.height)
                        )
                    )
                    // bright top bevel edge
                    drawLine(
                        color = Color.White.copy(alpha = 0.16f),
                        start = Offset(24.dp.toPx(), 1.dp.toPx()),
                        end = Offset(size.width - 24.dp.toPx(), 1.dp.toPx()),
                        strokeWidth = 1.dp.toPx()
                    )
                }
                .padding(16.dp),
            content = content
        )
    }
}

/** Contact shadow + glowing rings on the "floor" under the orb, so it reads as floating in 3D space. */
@Composable
fun OrbFloor(
    modifier: Modifier = Modifier,
    color: Color = NeonCyan,
    reducedMotion: Boolean = false
) {
    val tr = rememberInfiniteTransition(label = "orb_floor")
    val p by tr.animateFloat(
        initialValue = 0.86f,
        targetValue = 1.10f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "floor_pulse"
    )
    val tilt = LocalDeviceTilt.current
    Canvas(modifier = modifier.fillMaxWidth().height(40.dp)) {
        val s = if (reducedMotion) 1f else p
        val cx = size.width / 2f - tilt.value.x * 16.dp.toPx()
        val cy = size.height / 2f
        val w = size.width
        val h = size.height
        drawOval(
            brush = Brush.radialGradient(
                colors = listOf(Color.Black.copy(alpha = 0.70f), Color.Transparent),
                center = Offset(cx, cy),
                radius = w * 0.30f * s
            ),
            topLeft = Offset(cx - w * 0.30f * s, cy - h * 0.30f),
            size = Size(w * 0.60f * s, h * 0.60f)
        )
        drawOval(
            color = color.copy(alpha = 0.60f),
            topLeft = Offset(cx - w * 0.22f * s, cy - h * 0.19f),
            size = Size(w * 0.44f * s, h * 0.38f),
            style = Stroke(1.6.dp.toPx())
        )
        drawOval(
            color = NeonViolet.copy(alpha = 0.40f),
            topLeft = Offset(cx - w * 0.31f * s, cy - h * 0.27f),
            size = Size(w * 0.62f * s, h * 0.54f),
            style = Stroke(1.dp.toPx())
        )
    }
}

private data class ParrotOrbitItem(
    val index: Int,
    val rad: Float,
    val curAngleDeg: Float,
    val zDepth: Float,
    val flapWave: Float
)

@Composable
fun RiyaAnimatedOrb(
    state: AssistantState,
    reducedMotion: Boolean,
    size: Dp = 320.dp,
    onClick: () -> Unit
) {
    val transition = rememberInfiniteTransition(label = "nexa_3d_orb_stage")
    val orbitDeg by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = when (state) {
                    AssistantState.THINKING -> 3400
                    AssistantState.LISTENING -> 5200
                    AssistantState.SPEAKING -> 4400
                    else -> 8800
                },
                easing = LinearEasing
            ),
            repeatMode = RepeatMode.Restart
        ),
        label = "orb_orbit_deg"
    )
    val gyroDeg by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = when (state) {
                    AssistantState.THINKING -> 2600
                    AssistantState.LISTENING -> 3800
                    AssistantState.SPEAKING -> 3200
                    else -> 7200
                },
                easing = LinearEasing
            ),
            repeatMode = RepeatMode.Restart
        ),
        label = "orb_gyro_deg"
    )
    val flapPhase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 380, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "orb_flap_phase"
    )
    val pulse by transition.animateFloat(
        initialValue = 0.95f,
        targetValue = 1.07f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1150, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orb_pulse"
    )

    val tilt = rememberDeviceTilt(enabled = !reducedMotion)

    val coreColor = when (state) {
        AssistantState.IDLE -> NeonCyan
        AssistantState.LISTENING -> Color(0xFF00FFA3)
        AssistantState.THINKING -> NeonViolet
        AssistantState.SPEAKING -> NeonPurple
    }

    Box(
        modifier = Modifier
            .size(size)
            .graphicsLayer {
                cameraDistance = 14f * density
                val t = tilt.value
                rotationX = t.y * 16f
                rotationY = t.x * 18f
            }
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        // 1. Volumetric 3D aura backdrop (sits deepest: shifts opposite to the tilt)
        Canvas(modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                translationX = -tilt.value.x * 14f * density
                translationY = -tilt.value.y * 14f * density
            }) {
            val c = Offset(this.size.width / 2f, this.size.height / 2f)
            val rad = this.size.minDimension * 0.48f * (if (reducedMotion) 1f else pulse)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        coreColor.copy(alpha = 0.52f),
                        NeonViolet.copy(alpha = 0.34f),
                        NeonBlue.copy(alpha = 0.16f),
                        Color.Transparent
                    ),
                    center = c,
                    radius = rad
                ),
                radius = rad,
                center = c
            )
        }

        // 2. Dual 3D gyroscopic holographic rings tilted in 3D space (works at both small bubble size & full stage!)
        val ringOuterDp = size * 0.84f
        val ringInnerDp = size * 0.70f
        Canvas(
            modifier = Modifier
                .size(ringOuterDp)
                .graphicsLayer {
                    cameraDistance = 12f * density
                    rotationX = if (reducedMotion) 58f else 58f + 12f * sin(gyroDeg * (PI.toFloat() / 180f))
                    rotationY = if (reducedMotion) -24f else -24f + 14f * cos(gyroDeg * (PI.toFloat() / 180f))
                    rotationZ = if (reducedMotion) 0f else gyroDeg
                }
        ) {
            drawCircle(
                brush = Brush.sweepGradient(listOf(NeonCyan, Color.White, NeonViolet, NeonCyan)),
                style = Stroke(width = (size.toPx() * 0.022f).coerceIn(1.4f, 4.5f))
            )
        }

        Canvas(
            modifier = Modifier
                .size(ringInnerDp)
                .graphicsLayer {
                    cameraDistance = 12f * density
                    rotationX = if (reducedMotion) -62f else -62f + 10f * cos(gyroDeg * (PI.toFloat() / 180f))
                    rotationY = if (reducedMotion) 28f else 28f - 12f * sin(gyroDeg * (PI.toFloat() / 180f))
                    rotationZ = if (reducedMotion) 45f else -gyroDeg * 1.25f
                }
        ) {
            drawCircle(
                brush = Brush.sweepGradient(listOf(NeonPurple, NeonCyan, Color.White, NeonPurple)),
                style = Stroke(width = (size.toPx() * 0.018f).coerceIn(1.2f, 3.8f))
            )
        }

        // Compute orbiting parrot specs sorted by Z depth so back parrots pass BEHIND the 3D orb
        val hasStageParrots = size >= 140.dp
        val parrotCount = 4
        val orbitRadiusDp = size * 0.35f
        val birdSizeDp = 68.dp


        val sortedParrots = if (hasStageParrots) {
            (0 until parrotCount).map { i ->
                val baseDeg = i * (360f / parrotCount)
                val curDeg = if (reducedMotion) baseDeg else (baseDeg + orbitDeg) % 360f
                val r = curDeg * (PI.toFloat() / 180f)
                val z = sin(r)
                val fw = if (reducedMotion) 0f else sin(flapPhase + i * 1.25f)
                ParrotOrbitItem(i, r, curDeg, z, fw)
            }.sortedBy { it.zDepth }
        } else {
            emptyList()
        }

        // Back-half parrots (zDepth < 0) render BEHIND the 3D orb
        sortedParrots.filter { it.zDepth < 0f }.forEach { item ->
            val dx = orbitRadiusDp * cos(item.rad)
            val dy = orbitRadiusDp * sin(item.rad) * 0.78f
            val frontNorm = (item.zDepth + 1f) * 0.5f
            val zFactor = 0.72f + 0.34f * frontNorm
            Image(
                painter = painterResource(id = R.drawable.nexa_lovebirds_3d),
                contentDescription = null,
                modifier = Modifier
                    .size(birdSizeDp)
                    .graphicsLayer {
                        cameraDistance = 12f * density
                        translationX = dx.toPx()
                        translationY = dy.toPx()
                        scaleX = zFactor
                        scaleY = (0.82f + 0.26f * item.flapWave) * zFactor
                        rotationX = 18f * sin(item.rad)
                        rotationY = 30f * cos(item.rad)
                        rotationZ = item.curAngleDeg + 90f + (item.flapWave * 18f)
                        alpha = 0.74f + 0.20f * frontNorm
                    }
            )
        }

        // 3. Central sculpted 3D volumetric plasma orb with 3D perspective wobble
        val orbDp = size * 0.56f
        Image(
            painter = painterResource(id = R.drawable.nexa_orb_3d),
            contentDescription = "Meghna 3D Orb",
            modifier = Modifier
                .size(orbDp)
                .graphicsLayer {
                    cameraDistance = 14f * density
                    val s = if (reducedMotion) 1f else pulse
                    scaleX = s
                    scaleY = s
                    rotationX = if (reducedMotion) 0f else 10f * sin(gyroDeg * (PI.toFloat() / 180f))
                    rotationY = if (reducedMotion) 0f else 12f * cos(gyroDeg * (PI.toFloat() / 180f))
                    rotationZ = if (reducedMotion) 0f else orbitDeg * 0.25f
                    translationX = tilt.value.x * 10f * density
                    translationY = tilt.value.y * 10f * density
                }
        )

        // Glossy specular highlight that slides across the orb as the phone tilts (sells the 3D depth)
        Canvas(
            modifier = Modifier
                .size(orbDp)
                .graphicsLayer {
                    translationX = tilt.value.x * 14f * density
                    translationY = tilt.value.y * 14f * density
                }
        ) {
            val t = tilt.value
            val hl = Offset(
                this.size.width * (0.34f - t.x * 0.14f),
                this.size.height * (0.28f - t.y * 0.14f)
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color.White.copy(alpha = 0.34f), Color.Transparent),
                    center = hl,
                    radius = this.size.minDimension * 0.34f
                ),
                radius = this.size.minDimension * 0.34f,
                center = hl
            )
        }

        // Front-half parrots (zDepth >= 0) render IN FRONT of the 3D orb
        sortedParrots.filter { it.zDepth >= 0f }.forEach { item ->
            val dx = orbitRadiusDp * cos(item.rad)
            val dy = orbitRadiusDp * sin(item.rad) * 0.78f
            val frontNorm = (item.zDepth + 1f) * 0.5f
            val zFactor = 0.72f + 0.34f * frontNorm
            Image(
                painter = painterResource(id = R.drawable.nexa_lovebirds_3d),
                contentDescription = null,
                modifier = Modifier
                    .size(birdSizeDp)
                    .graphicsLayer {
                        cameraDistance = 12f * density
                        translationX = dx.toPx()
                        translationY = dy.toPx()
                        scaleX = zFactor
                        scaleY = (0.82f + 0.26f * item.flapWave) * zFactor
                        rotationX = 18f * sin(item.rad)
                        rotationY = 30f * cos(item.rad)
                        rotationZ = item.curAngleDeg + 90f + (item.flapWave * 18f)
                        alpha = 0.88f + 0.12f * frontNorm
                    }
            )
        }

            Text(
                text = when (state) {
                    AssistantState.IDLE -> "MEGHNA"
                    AssistantState.LISTENING -> "LISTEN"
                    AssistantState.THINKING -> "THINK"
                    AssistantState.SPEAKING -> "SPEAK"
                },
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.ExtraBold,
                color = Color(0xFFEFFFFF)
            )
        }
    }

@Composable
fun AudioVisualizerBars(
    active: Boolean,
    reducedMotion: Boolean,
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(label = "neon_spiky_wave")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 850, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "wave_phase"
    )

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(64.dp)
            .graphicsLayer {
                cameraDistance = 16f * density
                rotationX = if (reducedMotion) 0f else 10f
            }
    ) {
        val w = size.width
        val h = size.height
        val midY = h / 2f
        val curPhase = if (reducedMotion) 0.6f else phase
        val ampScale = when {
            reducedMotion -> 0.45f
            active -> 1.0f
            else -> 0.65f
        }

        val barCount = 44
        val stepX = w / barCount.toFloat()
        val strokeW = 2.6.dp.toPx()
        val minHalf = 1.5.dp.toPx()
        for (i in 0 until barCount) {
            val normX = (i.toFloat() / (barCount - 1)) * 2f - 1f
            val bell = kotlin.math.exp(-(normX * normX) * 3.2f).toFloat()
            val mod = (0.45f + 0.55f * kotlin.math.abs(sin(curPhase * 1.4f + i * 0.55f))).toFloat()
            val halfBar = (h * 0.46f * bell * mod * ampScale).coerceAtLeast(minHalf)
            val x = i * stepX + stepX * 0.5f
            val color = if (normX < 0.25f) NeonCyan else NeonPurple
            drawLine(
                color = color,
                start = Offset(x, midY - halfBar),
                end = Offset(x, midY + halfBar),
                strokeWidth = strokeW,
                cap = StrokeCap.Round
            )
        }
        drawLine(
            brush = Brush.horizontalGradient(listOf(NeonCyan, NeonBlue, NeonViolet, NeonPurple)),
            start = Offset(0f, midY),
            end = Offset(w, midY),
            strokeWidth = 1.4.dp.toPx()
        )
    }
}

@Composable
fun RoamingParrotsAroundMic(
    active: Boolean,
    reducedMotion: Boolean,
    lowPerformance: Boolean,
    modifier: Modifier = Modifier
) {
    if (lowPerformance) return

    val transition = rememberInfiniteTransition(label = "mic_3d_parrots")
    val angleDeg by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (active) 3600 else 6400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "mic_orbit_deg"
    )
    val flapPhase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 380, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "mic_flap_phase"
    )

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        for (i in 0 until 4) {
            val baseDeg = i * 90f
            val curDeg = if (reducedMotion) baseDeg else (baseDeg + angleDeg) % 360f
            val rad = curDeg * (PI.toFloat() / 180f)
            val flapWave = if (reducedMotion) 0f else sin(flapPhase + i * 1.2f)
            val wingTilt = flapWave * 22f
            val zScale = 0.82f + 0.24f * ((sin(rad) + 1f) * 0.5f)

            Image(
                painter = painterResource(id = R.drawable.nexa_lovebirds_3d),
                contentDescription = null,
                modifier = Modifier
                    .size(52.dp)
                    .graphicsLayer {
                        cameraDistance = 12f * density
                        translationX = cos(rad) * 52.dp.toPx()
                        translationY = sin(rad) * 30.dp.toPx()
                        scaleX = zScale
                        scaleY = (0.80f + 0.30f * flapWave) * zScale
                        rotationY = 24f * cos(rad)
                        rotationZ = curDeg + 90f + wingTilt
                        alpha = if (active) 1f else 0.84f
                    }
            )
        }
    }
}


@Composable
fun HoloEnergyRing(
    modifier: Modifier = Modifier,
    isActive: Boolean = true,
    accentColor: Color = Color(0xFF00E5FF),
    secondaryColor: Color = Color(0xFFFFB300)
) {
    val transition = rememberInfiniteTransition(label = "holoRing")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (isActive) 3400 else 7200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "ringAngle"
    )
    val pulseScale by transition.animateFloat(
        initialValue = 0.94f,
        targetValue = if (isActive) 1.07f else 1.01f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "ringPulse"
    )
    Box(
        modifier = modifier.graphicsLayer {
            scaleX = pulseScale
            scaleY = pulseScale
        }
    ) {
        androidx.compose.foundation.Canvas(modifier = Modifier.fillMaxSize()) {
            val strokePx = 3.dp.toPx()
            val inset = strokePx / 2f
            drawArc(
                brush = androidx.compose.ui.graphics.Brush.sweepGradient(
                    colors = listOf(
                        accentColor.copy(alpha = 0.9f),
                        secondaryColor.copy(alpha = 0.75f),
                        Color.Transparent,
                        accentColor.copy(alpha = 0.45f)
                    )
                ),
                startAngle = angle,
                sweepAngle = 270f,
                useCenter = false,
                topLeft = androidx.compose.ui.geometry.Offset(inset, inset),
                size = androidx.compose.ui.geometry.Size(size.width - strokePx, size.height - strokePx),
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = strokePx, cap = androidx.compose.ui.graphics.StrokeCap.Round)
            )
        }
    }
}
