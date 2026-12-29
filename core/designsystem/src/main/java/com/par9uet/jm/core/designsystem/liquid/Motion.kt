package com.par9uet.jm.core.designsystem.liquid

import android.animation.ValueAnimator
import android.os.PowerManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Immutable
data class MotionPolicy(val enabled: Boolean = true, val powerSaver: Boolean = false) {
    val expressive: Boolean get() = enabled && !powerSaver
}

val LocalMotionPolicy = staticCompositionLocalOf { MotionPolicy() }

@Composable
internal fun MotionEnvironment(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    fun read() = MotionPolicy(
        ValueAnimator.areAnimatorsEnabled(),
        context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true,
    )
    var policy by remember { mutableStateOf(read()) }
    DisposableEffect(owner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) policy = read()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    CompositionLocalProvider(LocalMotionPolicy provides policy, content = content)
}

/** Observe at the initial pass: the real button still owns clicks, scrolling and accessibility. */
@Composable
fun Modifier.jellyPress(): Modifier {
    if (!LocalMotionPolicy.current.expressive) return this
    var held by remember { mutableStateOf(false) }
    val amount = animateFloatAsState(
        targetValue = if (held) 0.958f else 1f,
        animationSpec = if (held) tween(72) else spring(dampingRatio = 0.52f, stiffness = 560f),
        label = "pressure",
    )
    return pointerInput(Unit) {
        awaitEachGesture {
            val first = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            held = true
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == first.id } ?: break
                    if (!change.pressed || (change.position - first.position).getDistance() > viewConfiguration.touchSlop) break
                }
            } finally {
                held = false
            }
        }
    }.graphicsLayer {
        scaleX = amount.value
        scaleY = amount.value
    }
}

/** The moving rim is measured along the actual rounded outline. Resting surfaces have no clock. */
@Composable
fun Modifier.lightSweep(active: Boolean, radius: Dp = 24.dp): Modifier {
    if (!active || !LocalMotionPolicy.current.expressive) return this
    val progress = remember { Animatable(0f) }
    val tint = MaterialTheme.colorScheme.primary
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        val sweep = tween<Float>(1150, easing = LinearEasing)
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                progress.snapTo(0f)
                progress.animateTo(1f, sweep)
                delay(260)
            }
        }
    }
    return drawWithCache {
        val lineWidth = 1.6.dp.toPx()
        val inset = lineWidth / 2
        val rect = Rect(inset, inset, size.width - inset, size.height - inset)
        val rounding = CornerRadius((radius.toPx().coerceAtMost(size.minDimension / 2) - inset).coerceAtLeast(0f))
        val contour = Path().apply { addRoundRect(RoundRect(rect, rounding)) }
        val path = Path()
        val measure = PathMeasure().apply { setPath(contour, true) }
        val stroke = Stroke(lineWidth, cap = StrokeCap.Round)
        val length = measure.length
        onDrawWithContent {
            drawContent()
            val end = progress.value * length * 1.18f
            for (i in 0 until 7) {
                val from = (end - length * (i + 1) * 0.025f).coerceAtLeast(0f)
                val to = (end - length * i * 0.025f).coerceAtMost(length)
                if (from >= to) continue
                path.reset()
                measure.getSegment(from, to, path)
                drawPath(path, if (i == 0) Color.White else tint, alpha = (7 - i) * 0.13f, style = stroke)
            }
        }
    }
}

@Composable
fun Modifier.particleBurst(trigger: Int): Modifier {
    if (!LocalMotionPolicy.current.expressive) return this
    val progress = remember { Animatable(1f) }
    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.tertiary
    var previous by remember { mutableIntStateOf(trigger) }
    LaunchedEffect(trigger) {
        if (previous != trigger) {
            previous = trigger
            progress.snapTo(0f)
            progress.animateTo(1f, tween(370, easing = FastOutSlowInEasing))
        }
    }
    return drawWithCache {
        // Most comment buttons never burst. No trig or ray storage until a trigger.
        val ray by lazy(LazyThreadSafetyMode.NONE) {
            Array(14) { i ->
                val angle = PI * 2 * i / 14 - PI / 2
                val distance = (23 + 7 * (i % 4)).dp.toPx()
                Offset(cos(angle).toFloat(), sin(angle).toFloat()) * distance
            }
        }
        val point = 1.8.dp.toPx()
        onDrawWithContent {
            drawContent()
            val t = progress.value
            if (t < 1f) {
                val rise = Offset(0f, 8.dp.toPx() * t)
                ray.forEachIndexed { i, direction ->
                    val pos = center + direction * (0.32f + t) - rise
                    drawCircle(
                        if (i % 3 == 0) secondary else primary,
                        radius = point * (1.15f - t),
                        center = pos,
                        alpha = 1f - t,
                    )
                }
            }
        }
    }
}

@Composable
fun Modifier.cardStack(): Modifier {
    val color = MaterialTheme.colorScheme.primary
    return drawBehind {
        val step = 3.dp.toPx().coerceAtMost(size.width / 20)
        val corner = CornerRadius(10.dp.toPx())
        for (layer in 2 downTo 1) {
            val inset = step * layer
            drawRoundRect(
                color = color.copy(alpha = if (layer == 2) 0.15f else 0.27f),
                topLeft = Offset(inset * 2, -inset),
                size = Size(size.width - inset * 4, size.height * 0.72f),
                cornerRadius = corner,
            )
        }
    }
}
