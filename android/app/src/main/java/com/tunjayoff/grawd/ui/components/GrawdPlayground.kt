package com.tunjayoff.grawd.ui.components

import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.tunjayoff.grawd.R
import com.tunjayoff.grawd.ui.theme.LocalGrawdPalette
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

private enum class GrawdBehavior {
    STROLL,
    SCAMPER,
    IDLE_LOOK,
    THINKING,
    SLEEPING,
    HOP_PLAY,
    STRETCH,
    PEEK_EDGE,
}

/**
 * How many things Grawd does before it falls asleep again. Every animation has the whole screen drawn at up to 120 Hz, which
 * costs more than half a CPU core, so it only plays when somebody has just come here or has tapped it.
 */
private const val ACTIONS_UNTIL_REST = 3

internal val THOUGHT_SYMBOLS = listOf("</>", "{ }", "?", "♪", "✦", "~")

@Composable
fun GrawdPlayground(
    hasRunningSession: Boolean,
    isVisible: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val palette = LocalGrawdPalette.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    // Nobody can see the mascot while the app is in the background, but its clocks would keep the phone awake
    val lifecycleOwner = LocalLifecycleOwner.current
    val isStarted by produceState(initialValue = false, lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            value = true
            try {
                awaitCancellation()
            } finally {
                value = false
            }
        }
    }
    val isActive = isVisible && isStarted

    // Crisp 16:10 sprite matching "Code" headline visual weight
    val grawdW = 46.dp
    val grawdH = 28.75.dp

    var behavior by remember { mutableStateOf(GrawdBehavior.IDLE_LOOK) }
    var facingRight by remember { mutableStateOf(true) }
    var isBlinking by remember { mutableStateOf(false) }
    var walkStepFrame by remember { mutableIntStateOf(0) }
    var currentThought by remember { mutableStateOf("</>") }
    var isAhaMoment by remember { mutableStateOf(false) }
    var showSparkle by remember { mutableStateOf(false) }
    var tapNonce by remember { mutableIntStateOf(0) }
    // Fast asleep, with no clock running: nothing is drawn but a look around now and then
    var isResting by remember { mutableStateOf(false) }
    var isPeeking by remember { mutableStateOf(false) }

    val posFraction = remember { Animatable(Random.nextFloat() * 0.56f + 0.22f) }
    val hopDp = remember { Animatable(0f) }
    val squashX = remember { Animatable(1f) }
    val squashY = remember { Animatable(1f) }
    val tiltDeg = remember { Animatable(0f) }

    // Smooth continuous clocks — paused cleanly while Grawd rests or Home is covered, read inside layout/draw lambdas (zero 120Hz recomposition!)
    val infinite = rememberInfiniteTransition(label = "grawdClocks")
    val breatheState = if (isActive && !isResting) {
        infinite.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(2100, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "breathe",
        )
    } else remember { mutableStateOf(0f) }
    val cloudBobState = if (isActive && behavior == GrawdBehavior.THINKING) {
        infinite.animateFloat(
            initialValue = -1.6f,
            targetValue = 1.6f,
            animationSpec = infiniteRepeatable(tween(1500, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "cloudBob",
        )
    } else remember { mutableStateOf(0f) }
    val sleepZState = if (isActive && behavior == GrawdBehavior.SLEEPING && !isResting) {
        infinite.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(2200, easing = LinearEasing), RepeatMode.Restart),
            label = "sleepZ",
        )
    } else remember { mutableStateOf(0.5f) } // The "zZ" stands still where it is seen best
    val dustState = if (isActive && behavior == GrawdBehavior.SCAMPER) {
        infinite.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(380, easing = LinearEasing), RepeatMode.Restart),
            label = "dust",
        )
    } else remember { mutableStateOf(0f) }

    // Natural random single & double blinking while awake
    LaunchedEffect(isActive, isResting) {
        if (!isActive || isResting) return@LaunchedEffect
        while (true) {
            delay(Random.nextLong(2100L, 5800L))
            if (behavior != GrawdBehavior.SLEEPING && behavior != GrawdBehavior.HOP_PLAY) {
                isBlinking = true
                delay(Random.nextLong(100L, 150L))
                isBlinking = false
                if (Random.nextFloat() < 0.26f) {
                    delay(135L)
                    isBlinking = true
                    delay(110L)
                    isBlinking = false
                }
            }
        }
    }

    // Alternating 4-leg pixel stride while strolling or scampering
    LaunchedEffect(isActive, behavior) {
        if (!isActive) return@LaunchedEffect
        if (behavior == GrawdBehavior.STROLL || behavior == GrawdBehavior.SCAMPER) {
            val stepMs = if (behavior == GrawdBehavior.SCAMPER) 110L else 200L
            while (true) {
                walkStepFrame = (walkStepFrame + 1) % 2
                delay(stepMs)
            }
        }
    }

    // Organic, non-repetitive autonomous life engine — strictly structured concurrency (zero racing Animatable cancellations!)
    LaunchedEffect(isActive, tapNonce) {
        isResting = false
        isPeeking = false
        if (!isActive) return@LaunchedEffect
        val recent = ArrayDeque<GrawdBehavior>()
        if (tapNonce > 0) {
            delay(1250L)
        } else {
            delay(Random.nextLong(450L, 950L))
        }

        suspend fun resetPosture() = coroutineScope {
            launch { hopDp.animateTo(0f, tween(170)) }
            launch { squashX.animateTo(1f, tween(190)) }
            launch { squashY.animateTo(1f, tween(190)) }
            launch { tiltDeg.animateTo(0f, tween(190)) }
        }

        suspend fun doBounce(heightDp: Float, happyTilt: Float = 0f) {
            coroutineScope {
                launch { squashX.animateTo(1.13f, tween(75)) }
                launch { squashY.animateTo(0.86f, tween(75)) }
            }
            coroutineScope {
                launch { squashX.animateTo(0.92f, tween(110)) }
                launch { squashY.animateTo(1.10f, tween(110)) }
                launch { tiltDeg.animateTo(happyTilt, tween(120)) }
                launch { hopDp.animateTo(-heightDp, spring(dampingRatio = 0.62f, stiffness = 520f)) }
            }
            coroutineScope {
                launch { tiltDeg.animateTo(0f, tween(140)) }
                launch { hopDp.animateTo(0f, tween(150, easing = FastOutSlowInEasing)) }
            }
            coroutineScope {
                launch { squashX.animateTo(1.10f, tween(65)) }
                launch { squashY.animateTo(0.90f, tween(65)) }
            }
            coroutineScope {
                launch { squashX.animateTo(1f, spring(dampingRatio = 0.6f, stiffness = 420f)) }
                launch { squashY.animateTo(1f, spring(dampingRatio = 0.6f, stiffness = 420f)) }
            }
        }

        suspend fun walkSegment(target: Float, durationMs: Int) {
            coroutineScope {
                val wobbleJob = launch {
                    while (true) {
                        coroutineScope {
                            launch { hopDp.animateTo(-2.3f, tween(175)) }
                            launch { tiltDeg.animateTo(if (facingRight) 4.2f else -4.2f, tween(185)) }
                        }
                        coroutineScope {
                            launch { hopDp.animateTo(0f, tween(165)) }
                            launch { tiltDeg.animateTo(if (facingRight) -3.4f else 3.4f, tween(185)) }
                        }
                    }
                }
                posFraction.animateTo(target, tween(durationMs, easing = FastOutSlowInEasing))
                wobbleJob.cancel()
            }
            resetPosture()
        }

        repeat(ACTIONS_UNTIL_REST) {
            val weights = linkedMapOf(
                GrawdBehavior.STROLL to 25,
                GrawdBehavior.SCAMPER to 15,
                GrawdBehavior.IDLE_LOOK to 18,
                GrawdBehavior.THINKING to (if (hasRunningSession) 24 else 15),
                GrawdBehavior.HOP_PLAY to 13,
                GrawdBehavior.STRETCH to 11,
                GrawdBehavior.PEEK_EDGE to 11,
            )
            // Strongly suppress recent behaviors so Grawd never loops predictably
            recent.forEachIndexed { i, b ->
                val factor = if (i == recent.lastIndex) 0.06f else 0.32f
                weights[b] = ((weights[b] ?: 0) * factor).roundToInt().coerceAtLeast(1)
            }

            val total = weights.values.sum().coerceAtLeast(1)
            var pick = Random.nextInt(total)
            var next = GrawdBehavior.STROLL
            for ((b, w) in weights) {
                pick -= w
                if (pick < 0) {
                    next = b
                    break
                }
            }
            recent.addLast(next)
            while (recent.size > 3) recent.removeFirst()

            isAhaMoment = false
            resetPosture()
            behavior = next

            when (next) {
                GrawdBehavior.STROLL -> {
                    val cur = posFraction.value
                    var target = Random.nextFloat() * 0.86f + 0.07f
                    if (abs(target - cur) < 0.22f) {
                        target = if (cur > 0.5f) (0.06f + Random.nextFloat() * 0.30f) else (0.62f + Random.nextFloat() * 0.32f)
                    }
                    facingRight = target >= cur
                    val dist = abs(target - cur)
                    val durationMs = (1200 + dist * 2400).roundToInt().coerceIn(1000, 3400)
                    if (dist > 0.44f && Random.nextFloat() < 0.38f) {
                        val mid = (cur + target) * 0.5f
                        walkSegment(mid, durationMs / 2)
                        behavior = GrawdBehavior.IDLE_LOOK
                        delay(Random.nextLong(500L, 1000L))
                        facingRight = !facingRight
                        delay(Random.nextLong(320L, 620L))
                        facingRight = target >= mid
                        behavior = GrawdBehavior.STROLL
                        walkSegment(target, durationMs / 2)
                    } else {
                        walkSegment(target, durationMs)
                    }
                }

                GrawdBehavior.SCAMPER -> {
                    val cur = posFraction.value
                    val target = if (cur > 0.5f) Random.nextFloat() * 0.22f + 0.04f else Random.nextFloat() * 0.22f + 0.74f
                    facingRight = target >= cur
                    coroutineScope {
                        launch { tiltDeg.animateTo(if (facingRight) 9.5f else -9.5f, tween(110)) }
                        launch { squashX.animateTo(1.07f, tween(110)) }
                        launch { squashY.animateTo(0.94f, tween(110)) }
                    }
                    coroutineScope {
                        val hopJob = launch {
                            while (true) {
                                hopDp.animateTo(-4.2f, tween(90))
                                hopDp.animateTo(0f, tween(90))
                            }
                        }
                        val dashMs = (540 + abs(target - cur) * 650).roundToInt().coerceIn(540, 1120)
                        posFraction.animateTo(target, tween(dashMs, easing = FastOutSlowInEasing))
                        hopJob.cancel()
                    }
                    tiltDeg.animateTo(if (facingRight) -6.5f else 6.5f, tween(105))
                    resetPosture()
                }

                GrawdBehavior.IDLE_LOOK -> {
                    val glances = Random.nextInt(1, 4)
                    repeat(glances) {
                        delay(Random.nextLong(650L, 1450L))
                        if (Random.nextFloat() < 0.65f) {
                            facingRight = !facingRight
                            tiltDeg.animateTo(if (facingRight) 3.2f else -3.2f, tween(170))
                            tiltDeg.animateTo(0f, tween(200))
                        }
                    }
                    delay(Random.nextLong(450L, 1100L))
                }

                GrawdBehavior.THINKING -> {
                    currentThought = THOUGHT_SYMBOLS.random()
                    tiltDeg.animateTo(if (facingRight) -5.5f else 5.5f, tween(260))
                    delay(Random.nextLong(2200L, 4200L))
                    if (Random.nextFloat() < 0.48f) {
                        // Cute "aha!" spark moment at the end of thinking
                        isAhaMoment = true
                        currentThought = "✦"
                        doBounce(5.5f, happyTilt = if (facingRight) 5f else -5f)
                        delay(650L)
                        isAhaMoment = false
                    }
                    tiltDeg.animateTo(0f, tween(220))
                }

                GrawdBehavior.SLEEPING -> Unit // Not picked: it is what everything else ends in

                GrawdBehavior.HOP_PLAY -> {
                    val hops = Random.nextInt(1, 4)
                    repeat(hops) { idx ->
                        val h = if (idx == hops - 1) 11f else 7.2f
                        doBounce(h, happyTilt = if (idx % 2 == 0) 6f else -6f)
                        delay(Random.nextLong(110L, 240L))
                    }
                    delay(320L)
                }

                GrawdBehavior.STRETCH -> {
                    coroutineScope {
                        launch { squashX.animateTo(1.22f, tween(440)) }
                        launch { squashY.animateTo(0.74f, tween(440)) }
                    }
                    delay(500L)
                    coroutineScope {
                        launch { squashX.animateTo(0.86f, tween(340)) }
                        launch { hopDp.animateTo(-2.5f, tween(340)) }
                        launch { squashY.animateTo(1.18f, tween(340)) }
                    }
                    delay(460L)
                    resetPosture()
                    delay(320L)
                }

                GrawdBehavior.PEEK_EDGE -> {
                    val goLeft = Random.nextBoolean()
                    val edgeTarget = if (goLeft) 0.03f else 0.96f
                    facingRight = edgeTarget >= posFraction.value
                    val dist = abs(edgeTarget - posFraction.value)
                    if (dist > 0.06f) {
                        behavior = GrawdBehavior.STROLL
                        val ms = (850 + dist * 1700).roundToInt().coerceIn(700, 2500)
                        walkSegment(edgeTarget, ms)
                    }
                    behavior = GrawdBehavior.PEEK_EDGE
                    facingRight = !goLeft
                    tiltDeg.animateTo(if (goLeft) -7f else 7f, tween(220))
                    delay(Random.nextLong(1000L, 2000L))
                    facingRight = goLeft
                    tiltDeg.animateTo(0f, tween(200))
                    delay(Random.nextLong(650L, 1250L))
                }
            }
        }

        // Dozes off, breathing for a moment, and then lies still
        isAhaMoment = false
        resetPosture()
        behavior = GrawdBehavior.SLEEPING
        coroutineScope {
            launch { squashX.animateTo(1.14f, tween(420)) }
            launch { squashY.animateTo(0.76f, tween(420)) }
            launch { tiltDeg.animateTo(if (facingRight) 4.5f else -4.5f, tween(420)) }
        }
        delay(2200L)
        isResting = true
        while (true) {
            delay(Random.nextLong(12_000L, 25_000L))
            isPeeking = true
            delay(700L)
            isPeeking = false
        }
    }

    val isStretchedUp by remember { derivedStateOf { squashY.value > 1.05f } }
    val spriteRes = when {
        behavior == GrawdBehavior.SLEEPING -> if (isPeeking) R.drawable.mascot_grawd else R.drawable.mascot_grawd_sleep
        behavior == GrawdBehavior.HOP_PLAY || showSparkle || isAhaMoment -> R.drawable.mascot_grawd_happy
        behavior == GrawdBehavior.STRETCH && isStretchedUp -> R.drawable.mascot_grawd_happy
        isBlinking -> R.drawable.mascot_grawd_blink
        behavior == GrawdBehavior.STROLL || behavior == GrawdBehavior.SCAMPER -> {
            if (walkStepFrame == 0) R.drawable.mascot_grawd_walk1 else R.drawable.mascot_grawd_walk2
        }
        else -> R.drawable.mascot_grawd
    }

    val sleepDropDp by animateFloatAsState(
        targetValue = if (behavior == GrawdBehavior.SLEEPING) 3.5f else 0f,
        animationSpec = tween(320),
        label = "sleepDrop",
    )

    BoxWithConstraints(
        modifier = modifier.height(64.dp),
    ) {
        val maxW = constraints.maxWidth.toFloat()
        val grawdWPx = with(density) { grawdW.toPx() }
        val sidePadPx = with(density) { 6.dp.toPx() }
        val travelPx = (maxW - grawdWPx - sidePadPx * 2).coerceAtLeast(0f)

        // Soft ground shadow directly beneath Grawd (all animated reads deferred to offset/graphicsLayer!)
        Canvas(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .offset {
                    val xPx = (sidePadPx + travelPx * posFraction.value).roundToInt()
                    IntOffset(xPx + (grawdWPx * 0.14f).roundToInt(), with(density) { (-2.dp).roundToPx() })
                }
                .size(width = grawdW * 0.72f, height = 5.dp)
                .graphicsLayer {
                    val yDp = hopDp.value + sleepDropDp
                    val shadowScale = (1f + (yDp / 20f)).coerceIn(0.55f, 1.2f)
                    scaleX = shadowScale * squashX.value
                    alpha = if (palette.isDark) 0.36f else 0.14f
                },
        ) {
            drawOval(color = Color.Black)
        }

        // Scamper dust puff behind feet during zoomies
        if (behavior == GrawdBehavior.SCAMPER) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .offset {
                        val xPx = (sidePadPx + travelPx * posFraction.value).roundToInt()
                        val d = dustState.value
                        val puffOffsetX = if (facingRight) -with(density) { (8.dp + 10.dp * d).toPx() }.roundToInt()
                        else (grawdWPx + with(density) { (2.dp + 10.dp * d).toPx() }).roundToInt()
                        IntOffset((xPx + puffOffsetX).coerceIn(0, maxW.roundToInt()), with(density) { (-6.dp - 4.dp * d).roundToPx() })
                    }
                    .size(4.5.dp)
                    .graphicsLayer { alpha = (1f - dustState.value) * 0.55f }
                    .clip(CircleShape)
                    .background(palette.textMuted),
            )
        }

        // Fluffy comic thought cloud with varied cute thoughts (NOT a loading spinner!)
        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .offset {
                    val xPx = (sidePadPx + travelPx * posFraction.value).roundToInt()
                    val bx = (xPx + grawdWPx * 0.5f - with(density) { (CloudWidth / 2).toPx() })
                        .roundToInt()
                        .coerceIn(0, (maxW - with(density) { CloudWidth.toPx() }).roundToInt().coerceAtLeast(0))
                    IntOffset(bx, with(density) { (2.dp + cloudBobState.value.dp).roundToPx() })
                },
        ) {
            AnimatedVisibility(
                visible = behavior == GrawdBehavior.THINKING,
                enter = fadeIn(tween(240)) + scaleIn(tween(260), initialScale = 0.65f, transformOrigin = TransformOrigin(0.5f, 1f)),
                exit = fadeOut(tween(180)) + scaleOut(tween(180), targetScale = 0.75f, transformOrigin = TransformOrigin(0.5f, 1f)),
            ) {
                ThoughtCloud(currentThought, isAhaMoment)
            }
        }

        // Cozy floating "zZ" while Grawd is sleeping
        if (behavior == GrawdBehavior.SLEEPING) {
            Text(
                text = "zZ",
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                color = palette.textSecondary,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .offset {
                        val xPx = (sidePadPx + travelPx * posFraction.value).roundToInt()
                        val zp = sleepZState.value
                        val zRisePx = with(density) { (-14.dp * zp).toPx() }.roundToInt()
                        val zDriftPx = with(density) { (sin(zp * Math.PI * 2) * 3.dp.toPx()).roundToInt() }
                        val zx = (xPx + grawdWPx * (if (facingRight) 0.72f else 0.04f)).roundToInt() + zDriftPx
                        IntOffset(zx.coerceIn(0, maxW.roundToInt()), with(density) { 16.dp.roundToPx() } + zRisePx)
                    }
                    .graphicsLayer { alpha = sin(sleepZState.value * Math.PI).toFloat().coerceIn(0f, 1f) * 0.9f },
            )
        }

        // Tiny tap sparkle burst above Grawd
        if (showSparkle) {
            Text(
                text = "✦",
                fontSize = 11.sp,
                color = palette.amber,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .offset {
                        val xPx = (sidePadPx + travelPx * posFraction.value).roundToInt()
                        IntOffset((xPx + grawdWPx * 0.42f).roundToInt(), with(density) { 4.dp.roundToPx() })
                    },
            )
        }

        // Grawd interactive sprite
        Box(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .offset {
                    val xPx = (sidePadPx + travelPx * posFraction.value).roundToInt()
                    val yDp = hopDp.value + sleepDropDp
                    IntOffset(xPx, with(density) { (-3.dp + yDp.dp).roundToPx() })
                }
                .size(width = grawdW, height = grawdH)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {
                    val wasSleeping = behavior == GrawdBehavior.SLEEPING
                    isAhaMoment = false
                    behavior = if (wasSleeping) GrawdBehavior.IDLE_LOOK else GrawdBehavior.HOP_PLAY
                    tapNonce++
                    scope.launch {
                        showSparkle = true
                        coroutineScope {
                            launch { squashX.animateTo(1.16f, tween(65)) }
                            launch { squashY.animateTo(0.84f, tween(65)) }
                        }
                        coroutineScope {
                            launch { squashX.animateTo(0.90f, tween(110)) }
                            launch { squashY.animateTo(1.12f, tween(110)) }
                            launch { tiltDeg.animateTo(if (tapNonce % 2 == 0) 9f else -9f, tween(120)) }
                            launch { hopDp.animateTo(-13f, spring(dampingRatio = 0.52f, stiffness = 520f)) }
                        }
                        coroutineScope {
                            launch { tiltDeg.animateTo(0f, tween(140)) }
                            launch { hopDp.animateTo(0f, spring(dampingRatio = 0.58f, stiffness = 360f)) }
                        }
                        coroutineScope {
                            launch { squashX.animateTo(1f, spring(dampingRatio = 0.6f, stiffness = 400f)) }
                            launch { squashY.animateTo(1f, spring(dampingRatio = 0.6f, stiffness = 400f)) }
                        }
                        delay(220L)
                        showSparkle = false
                    }
                }
                .graphicsLayer {
                    val b = breatheState.value
                    val bScaleY = when (behavior) {
                        GrawdBehavior.SLEEPING -> 1f + b * 0.055f
                        GrawdBehavior.IDLE_LOOK, GrawdBehavior.THINKING, GrawdBehavior.PEEK_EDGE -> 1f + b * 0.03f
                        else -> 1f
                    }
                    transformOrigin = TransformOrigin(0.5f, 1f)
                    scaleX = (if (facingRight) 1f else -1f) * squashX.value
                    scaleY = squashY.value * bScaleY
                    rotationZ = tiltDeg.value
                },
        ) {
            Image(
                painter = painterResource(id = spriteRes),
                contentDescription = "Grawd",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

private val CloudWidth = 42.dp
private val CloudHeight = 30.dp

/** The puffs span the top 70% of the cloud; the thought is centred on them, not on the trailing dots below. */
private val CloudBodyHeight = 21.dp

@Composable
internal fun ThoughtCloud(thought: String, isAhaMoment: Boolean) {
    val palette = LocalGrawdPalette.current
    Box(modifier = Modifier.size(width = CloudWidth, height = CloudHeight)) {
        val cloudFill = if (palette.isDark) Color(0xFF2B2A30) else Color(0xFFFFFFFF)
        val cloudBorder = if (isAhaMoment) palette.amber.copy(alpha = 0.75f) else palette.border.copy(alpha = 0.9f)
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val puffs = listOf(
                Triple(w * 0.28f, h * 0.38f, h * 0.25f),
                Triple(w * 0.50f, h * 0.30f, h * 0.29f),
                Triple(w * 0.72f, h * 0.38f, h * 0.25f),
                Triple(w * 0.40f, h * 0.47f, h * 0.22f),
                Triple(w * 0.60f, h * 0.47f, h * 0.22f),
            )
            puffs.forEach { (cx, cy, r) ->
                drawCircle(color = cloudBorder, radius = r + 1.1.dp.toPx(), center = Offset(cx, cy))
            }
            puffs.forEach { (cx, cy, r) ->
                drawCircle(color = cloudFill, radius = r, center = Offset(cx, cy))
            }
            drawCircle(color = cloudBorder, radius = 2.6.dp.toPx(), center = Offset(w * 0.46f, h * 0.78f))
            drawCircle(color = cloudFill, radius = 1.9.dp.toPx(), center = Offset(w * 0.46f, h * 0.78f))
            drawCircle(color = cloudBorder, radius = 1.7.dp.toPx(), center = Offset(w * 0.51f, h * 0.93f))
            drawCircle(color = cloudFill, radius = 1.1.dp.toPx(), center = Offset(w * 0.51f, h * 0.93f))
        }
        Box(
            modifier = Modifier.fillMaxWidth().height(CloudBodyHeight),
            contentAlignment = Alignment.Center,
        ) {
            val isCode = thought.length > 1
            val fontSize = if (isCode) 8.5.sp else 11.sp
            val fontSizePx = with(LocalDensity.current) { fontSize.toPx() }
            val inkCenterY = remember(thought, fontSizePx) { inkCenterFromBaseline(thought, isCode, fontSizePx) }
            Text(
                text = thought,
                color = if (isAhaMoment) palette.amber else palette.textPrimary,
                style = TextStyle(
                    fontFamily = if (isCode) FontFamily.Monospace else FontFamily.Default,
                    fontSize = fontSize,
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = fontSize,
                    platformStyle = PlatformTextStyle(includeFontPadding = false),
                    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.Both),
                ),
                // Centring the line is not enough: symbols such as ♪ and ~ do not fill it evenly
                modifier = Modifier.layout { measurable, constraints ->
                    val line = measurable.measure(constraints)
                    layout(line.width, line.height) {
                        line.place(0, (line.height / 2f - line[FirstBaseline] - inkCenterY).roundToInt())
                    }
                },
            )
        }
    }
}

/** How far the middle of what [text] actually draws is below its baseline, in pixels; usually negative. */
private fun inkCenterFromBaseline(text: String, monospace: Boolean, fontSizePx: Float): Float {
    val paint = Paint().apply {
        textSize = fontSizePx
        typeface = Typeface.create(if (monospace) Typeface.MONOSPACE else Typeface.DEFAULT, FontWeight.SemiBold.weight, false)
    }
    return Rect().also { paint.getTextBounds(text, 0, text.length, it) }.exactCenterY()
}
