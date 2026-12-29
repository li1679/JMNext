package com.par9uet.jm.core.designsystem.liquid

import android.app.ActivityManager
import android.content.Context
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

private class Backplate(val scene: GraphicsLayer) {
    var origin by mutableStateOf(Offset.Zero)
    var readers by mutableIntStateOf(0)
    var recorded = false
}

private val LocalBackplate = staticCompositionLocalOf<Backplate?> { null }

/**
 * Make the visible shell, including the gaps between its buttons, a hit-test target.
 * No event is consumed: nested buttons, sliders and scroll gestures stay in charge.
 * Apply after the outline clip and before internal padding, never to a screen-sized host.
 */
fun Modifier.overlayHitShield(): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) awaitPointerEvent()
    }
}

/**
 * Record the scene once, only while there is an optical overlay. A glass control replays
 * just its own crop, never a bitmap screenshot or an effect on the text it contains.
 */
@Composable
fun LiquidBackdrop(
    content: @Composable BoxScope.() -> Unit,
    overlay: @Composable BoxScope.() -> Unit,
) {
    val context = LocalContext.current
    val capable = Build.VERSION.SDK_INT >= 31 &&
        !LocalInspectionMode.current && LocalView.current.isHardwareAccelerated &&
        remember(context) {
            !(context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).isLowRamDevice
        }
    val plate = if (capable && !LocalMotionPolicy.current.powerSaver) {
        val layer = rememberGraphicsLayer()
        remember(layer) { Backplate(layer) }
    } else null
    Box(Modifier.fillMaxSize()) {
        val record = if (plate == null) Modifier else Modifier
            .onGloballyPositioned { plate.origin = it.positionInWindow() }
            .drawWithContent {
                if (plate.readers == 0) {
                    // Release the last page's display list as soon as the toolbars leave.
                    if (plate.recorded) {
                        plate.scene.record {}
                        plate.recorded = false
                    }
                    drawContent()
                } else {
                    plate.scene.record { this@drawWithContent.drawContent() }
                    plate.recorded = true
                    drawLayer(plate.scene)
                }
            }
        Box(Modifier.fillMaxSize().then(record), content = content)
        CompositionLocalProvider(LocalBackplate provides plate) { overlay() }
    }
}

@Composable
private fun Modifier.sampleBackdrop(plate: Backplate, radius: Dp): Modifier {
    if (Build.VERSION.SDK_INT < 31) return this
    var position by remember { mutableStateOf(Offset.Zero) }
    val lens = rememberGraphicsLayer()
    val blurPx = with(LocalDensity.current) { 6.dp.toPx() }
    val diffuse = remember(blurPx) { RenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP) }
    // Each lens owns its uniforms. A resize only needs a new effect snapshot, not a
    // shader compilation. Never cache the underlying scene: pages can move behind it.
    val optics = if (Build.VERSION.SDK_INT >= 33) remember { Refraction() } else null
    DisposableEffect(plate) {
        plate.readers++
        onDispose { plate.readers-- }
    }
    // Clipping happens outside the filter, so the foreground always stays sharp.
    return this
        .onGloballyPositioned { position = it.positionInWindow() }
        .drawWithCache {
            val r = radius.toPx().coerceIn(0f, size.minDimension / 2)
            if (!size.isEmpty()) {
                val effect = if (Build.VERSION.SDK_INT >= 33 && optics != null) {
                    RenderEffect.createChainEffect(optics.effect(size, r, blurPx), diffuse)
                } else diffuse
                lens.renderEffect = effect.asComposeRenderEffect()
            }
            onDrawWithContent {
                if (!size.isEmpty() && !plate.scene.isReleased) {
                    val offset = plate.origin - position
                    lens.record {
                        translate(offset.x, offset.y) { drawLayer(plate.scene) }
                    }
                    drawLayer(lens)
                }
                drawContent()
            }
        }
}

// Bend only the outer rim of the capsule. Distances are measured in physical pixels.
@RequiresApi(33)
private class Refraction {
    private val optics = RuntimeShader(
        """
        uniform shader scene;
        uniform float2 extent;
        uniform float radius;
        uniform float band;
        half4 main(float2 xy) {
            float2 p = xy - extent;
            float2 inner = max(extent - radius, float2(0.0));
            float2 normal = p - clamp(p, -inner, inner);
            float d = length(normal);
            float edge = 1.0 - smoothstep(0.0, band, radius - d);
            float2 uv = xy - normal * (band * 0.52 * edge * edge / max(d, 0.001));
            return scene.eval(uv);
        }
        """.trimIndent()
    )

    fun effect(size: Size, radius: Float, blurPx: Float): RenderEffect {
        optics.setFloatUniform("extent", size.width * 0.5f, size.height * 0.5f)
        optics.setFloatUniform("radius", radius)
        optics.setFloatUniform("band", blurPx * 1.6f)
        return RenderEffect.createRuntimeShaderEffect(optics, "scene")
    }
}

/** Frosted control surface. Standalone dialogs and older GPUs use a denser tonal base. */
@Composable
fun Modifier.liquidGlass(radius: Dp = 24.dp): Modifier {
    val colors = MaterialTheme.colorScheme
    val plate = LocalBackplate.current
    val dark = colors.background.luminance() < 0.4f
    val opacity = when {
        plate == null -> 0.95f
        dark -> 0.82f
        else -> 0.83f
    }
    val shaped = clip(remember(radius) { RoundedCornerShape(radius) })
    val sampled = if (plate != null) shaped.sampleBackdrop(plate, radius) else shaped
    val tint = remember(colors, opacity) {
        Brush.linearGradient(
            colors = listOf(
                colors.surfaceBright.copy(alpha = opacity),
                colors.surface.copy(alpha = opacity),
                colors.surfaceContainerHigh.copy(alpha = opacity),
            )
        )
    }
    val light = remember(colors, dark) {
        Brush.linearGradient(
            listOf(
                Color.White.copy(alpha = if (dark) 0.14f else 0.36f),
                colors.surfaceBright.copy(alpha = 0.04f),
                Color.Transparent,
                colors.onSurface.copy(alpha = 0.025f),
            )
        )
    }
    val rim = remember(colors, dark) {
        Brush.linearGradient(
            listOf(
                Color.White.copy(alpha = if (dark) 0.54f else 0.98f),
                colors.onSurface.copy(alpha = 0.06f),
                colors.onSurface.copy(alpha = if (dark) 0.14f else 0.09f),
                Color.White.copy(alpha = if (dark) 0.32f else 0.78f),
            )
        )
    }
    return sampled.drawWithCache {
        if (size.isEmpty()) return@drawWithCache onDrawWithContent { drawContent() }
        val r = radius.toPx().coerceIn(0f, size.minDimension / 2f)
        val width = 0.6.dp.toPx().coerceAtLeast(1f)
        val line = Stroke(width)
        val corner = CornerRadius((r - width * 0.5f).coerceAtLeast(0f))
        onDrawWithContent {
            drawRect(tint)
            drawRect(light)
            if (size.minDimension > width) {
                drawRoundRect(
                    rim, Offset(width / 2, width / 2),
                    Size(size.width - width, size.height - width), corner, style = line,
                )
            }
            drawContent()
        }
    }
}
