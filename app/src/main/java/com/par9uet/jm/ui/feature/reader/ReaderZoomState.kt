package com.par9uet.jm.ui.feature.reader

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import com.par9uet.jm.core.designsystem.liquid.LocalMotionPolicy
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

@Stable
class ReaderZoomState {
    var scale by mutableFloatStateOf(1f)
        private set
    var offset by mutableStateOf(Offset.Zero)
        private set
    private var viewport = IntSize.Zero
    private var animation: Job? = null

    val isZoomed by derivedStateOf { scale > 1.01f }

    fun resize(value: IntSize) {
        viewport = value
        offset = clamp(offset, scale)
    }

    fun stop() {
        animation?.cancel()
        animation = null
    }

    fun reset() {
        stop()
        scale = 1f
        offset = Offset.Zero
    }

    private fun anchored(point: Offset, nextScale: Float): Offset {
        val relative = point - Offset(viewport.width / 2f, viewport.height / 2f)
        return relative + (offset - relative) * (nextScale / scale)
    }

    private fun clamp(value: Offset, target: Float): Offset {
        if (target <= 1.01f) return Offset.Zero
        val x = viewport.width * (target - 1f) * 0.5f
        val y = viewport.height * (target - 1f) * 0.5f
        return Offset(value.x.coerceIn(-x, x), value.y.coerceIn(-y, y))
    }

    fun canPanVertically(delta: Float): Boolean {
        val limit = viewport.height * (scale - 1f) * 0.5f
        return (delta > 0f && offset.y < limit) || (delta < 0f && offset.y > -limit)
    }

    fun transform(factor: Float, point: Offset, pan: Offset) {
        stop()
        val target = (scale * factor).coerceIn(1f, 4f)
        offset = clamp(anchored(point, target) + pan, target)
        scale = target
    }

    fun toggle(scope: kotlinx.coroutines.CoroutineScope, point: Offset, motion: Boolean) {
        stop()
        val from = scale
        val start = offset
        val to = if (isZoomed) 1f else 2.25f
        val end = clamp(anchored(point, to), to)
        if (!motion) {
            scale = to
            offset = end
            return
        }
        animation = scope.launch {
            animate(0f, 1f, animationSpec = tween(200)) { fraction, _ ->
                scale = from + (to - from) * fraction
                offset = start + (end - start) * fraction
            }
        }
    }
}

@Composable
fun rememberReaderZoomState(): ReaderZoomState = remember { ReaderZoomState() }

/** Attach to the unscaled viewport. Never compete with a normal one-finger scroll. */
@Composable
fun Modifier.readerGestures(
    zoom: ReaderZoomState,
    scroll: Boolean,
    onTap: (Offset, IntSize) -> Unit
): Modifier {
    val scope = rememberCoroutineScope()
    val motion = LocalMotionPolicy.current.expressive
    val tap by rememberUpdatedState(onTap)
    return onSizeChanged(zoom::resize)
        .pointerInput(zoom, scroll) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                var dragging = false
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val pressed = event.changes.count { it.pressed }
                    if (pressed >= 2) {
                        val center = event.calculateCentroid(useCurrent = false)
                        if (center != Offset.Unspecified) {
                            zoom.transform(event.calculateZoom(), center, event.calculatePan())
                        }
                        event.changes.forEach { it.consume() }
                        dragging = true
                    } else if (pressed == 1 && zoom.isZoomed) {
                        val pointer = event.changes.first { it.pressed }
                        val distance = pointer.position - down.position
                        if (!dragging && distance.getDistance() >= viewConfiguration.touchSlop) {
                            dragging = !scroll || abs(distance.x) > abs(distance.y) ||
                                zoom.canPanVertically(distance.y)
                        }
                        if (dragging) {
                            val delta = event.calculatePan()
                            if (!scroll || abs(delta.x) > abs(delta.y) || zoom.canPanVertically(delta.y)) {
                                zoom.transform(1f, pointer.position, delta)
                                pointer.consume()
                            }
                        }
                    }
                } while (event.changes.any { it.pressed })
            }
        }
        .pointerInput(zoom, motion) {
            detectTapGestures(
                onDoubleTap = { point -> zoom.toggle(scope, point, motion) },
                onTap = { point -> tap(point, size) }
            )
        }
}

fun Modifier.readerZoom(zoom: ReaderZoomState): Modifier = graphicsLayer {
    scaleX = zoom.scale
    scaleY = zoom.scale
    translationX = zoom.offset.x
    translationY = zoom.offset.y
}
