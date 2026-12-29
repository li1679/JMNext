package com.par9uet.jm.core.designsystem.util

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.translate
import com.par9uet.jm.core.designsystem.liquid.LocalMotionPolicy

private class PlaceholderClock {
    val phase = Animatable(0f)
    var count by mutableIntStateOf(0)
    val hasReaders by derivedStateOf { count > 0 }
}

private val LocalClock = staticCompositionLocalOf<PlaceholderClock?> { null }

/** One animation clock for every placeholder; after two passes the skeleton rests. */
@Composable
internal fun PlaceholderHost(content: @Composable () -> Unit) {
    val clock = remember { PlaceholderClock() }
    val active = LocalMotionPolicy.current.expressive
    if (active && clock.hasReaders) LaunchedEffect(clock) {
        val pass = tween<Float>(1100, easing = LinearEasing)
        repeat(2) {
            clock.phase.snapTo(0f)
            clock.phase.animateTo(1f, pass)
        }
    }
    CompositionLocalProvider(LocalClock provides clock.takeIf { active }, content = content)
}

fun Modifier.shimmer(): Modifier = composed {
    val background = MaterialTheme.colorScheme.surfaceContainerHigh
    val clock = LocalClock.current ?: return@composed Modifier.background(background)
    DisposableEffect(clock) {
        clock.count++
        onDispose { clock.count-- }
    }
    val highlight = MaterialTheme.colorScheme.surfaceBright.copy(alpha = 0.68f)
    drawWithCache {
        val beam = Brush.linearGradient(
            listOf(Color.Transparent, highlight, Color.Transparent),
            start = Offset.Zero,
            end = Offset(size.width, size.height * 0.22f),
        )
        onDrawBehind {
            drawRect(background)
            val phase = clock.phase.value
            if (phase > 0f && phase < 1f) {
                translate(left = (2 * phase - 1f) * size.width) { drawRect(beam) }
            }
        }
    }
}
