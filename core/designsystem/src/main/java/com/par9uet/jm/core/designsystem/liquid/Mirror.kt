package com.par9uet.jm.core.designsystem.liquid

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

private class MirrorFrame(val anchor: Offset) {
    var image: ImageBitmap? = null
}

/**
 * Capture only on an explicit colour choice, before the click changes the palette. The
 * preview fits in 3 MiB and never outlives the transition or survives backgrounding.
 */
private class MirrorController(private val root: View) {
    private val expire = Runnable { pending = null }
    var pending: MirrorFrame? = null
        set(value) {
            if (field != null) root.removeCallbacks(expire)
            field = value
        }
    var visible by mutableStateOf<MirrorFrame?>(null)

    fun clear() {
        pending = null
        visible = null
    }

    fun touch(pointOnScreen: Offset) {
        clear()
        val window = root.context.activity()?.window ?: return
        val w = root.width
        val h = root.height
        if (w == 0 || h == 0 || !root.isAttachedToWindow) return
        val location = IntArray(2)
        root.getLocationOnScreen(location)
        val frame = MirrorFrame(pointOnScreen - Offset(location[0].toFloat(), location[1].toFloat()))
        pending = frame
        root.postDelayed(expire, 1150)
        val ratio = kotlin.math.sqrt(750_000f / (w.toFloat() * h)).coerceAtMost(1f)
        val bitmap = Bitmap.createBitmap(
            (w * ratio).roundToInt().coerceAtLeast(1),
            (h * ratio).roundToInt().coerceAtLeast(1),
            Bitmap.Config.ARGB_8888,
        )
        try {
            PixelCopy.request(window, bitmap, { status ->
                if (status == PixelCopy.SUCCESS && pending === frame) {
                    frame.image = bitmap.asImageBitmap()
                } else bitmap.recycle()
            }, Handler(Looper.getMainLooper()))
        } catch (_: IllegalArgumentException) {
            // A window can lose its backing surface as it goes to the background.
            bitmap.recycle()
        }
    }
}

private val LocalMirror = staticCompositionLocalOf<MirrorController?> { null }

/** Attach this to a theme swatch or theme option, never the entire screen. */
@Composable
fun Modifier.mirrorOrigin(): Modifier {
    val controller = LocalMirror.current ?: return this
    var topLeft by remember { mutableStateOf(Offset.Zero) }
    return onGloballyPositioned { topLeft = it.positionOnScreen() }
        .pointerInput(controller) {
            awaitEachGesture {
                val touch = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                controller.touch(topLeft + touch.position)
            }
        }
}

@Composable
internal fun MirrorHost(content: @Composable () -> Unit) {
    val view = LocalView.current
    val owner = LocalLifecycleOwner.current
    val controller = remember(view) { MirrorController(view) }
    val progress = remember { Animatable(1f) }
    val palette = MaterialTheme.colorScheme
    val enabled = LocalMotionPolicy.current.expressive

    DisposableEffect(controller, owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) controller.clear()
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            controller.clear()
        }
    }
    LaunchedEffect(palette.background, palette.primary, palette.secondary, palette.tertiary, palette.error) {
        val frame = controller.pending ?: return@LaunchedEffect
        controller.pending = null
        progress.snapTo(0f)
        controller.visible = frame
        try {
            progress.animateTo(1f, tween(410, easing = FastOutSlowInEasing))
        } finally {
            if (controller.visible === frame) controller.visible = null
        }
    }

    CompositionLocalProvider(LocalMirror provides controller.takeIf { enabled }) {
        Box(Modifier.fillMaxSize().drawWithCache {
            val frame = controller.visible ?: return@drawWithCache onDrawWithContent { drawContent() }
            val anchor = frame.anchor
            val distance = hypot(
                max(anchor.x, size.width - anchor.x),
                max(anchor.y, size.height - anchor.y),
            )
            val band = 12.dp.toPx()
            val wave = Path()
            val inner = Path()
            val bounds = IntSize(size.width.roundToInt(), size.height.roundToInt())
            val glow = Stroke(band)
            val rim = Stroke(1.5.dp.toPx())
            val gleam = Brush.linearGradient(
                listOf(Color.White, palette.primary.copy(alpha = 0.42f), Color.White),
            )
            onDrawWithContent {
                drawContent()
                val t = progress.value
                val radius = distance * t
                frame.image?.let { preview ->
                    wave.reset()
                    wave.addOval(Rect(anchor, radius))
                    clipPath(wave, ClipOp.Difference) { drawImage(preview, dstSize = bounds) }
                    inner.reset()
                    inner.addOval(Rect(anchor, (radius - band).coerceAtLeast(0f)))
                    // A narrow refracting lip rather than a flipped copy of the text.
                    clipPath(wave) {
                        clipPath(inner, ClipOp.Difference) {
                            scale(1.025f, 1.025f, anchor) {
                                drawImage(preview, dstSize = bounds, alpha = 0.38f)
                            }
                        }
                    }
                }
                drawCircle(palette.primary, radius, anchor, (1 - t) * 0.12f, glow)
                drawCircle(gleam, radius, anchor, 1f - t, rim)
            }
        }) { content() }
    }
}
