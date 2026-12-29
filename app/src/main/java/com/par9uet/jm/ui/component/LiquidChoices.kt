package com.par9uet.jm.ui.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.par9uet.jm.core.designsystem.liquid.LocalMotionPolicy
import com.par9uet.jm.core.designsystem.liquid.jellyPress
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin

/** Selected capsule travels in row coordinates, so dragging the row and changing tabs can overlap. */
internal class DockAnchors {
    private val bounds = mutableStateMapOf<Int, Rect>()

    fun item(index: Int): Modifier = Modifier.onPlaced { coordinates ->
        val p = coordinates.positionInParent()
        bounds[index] = Rect(p.x, p.y, p.x + coordinates.size.width, p.y + coordinates.size.height)
    }

    @Composable
    fun indicator(selected: Int, tint: Color, inset: Dp): Modifier {
        val target = bounds[selected] ?: return Modifier
        val moving = LocalMotionPolicy.current.expressive
        val phase = remember { Animatable(1f) }
        var start by remember { mutableStateOf(target) }
        var end by remember { mutableStateOf(target) }
        val bridge = remember { Path() }
        LaunchedEffect(target, moving) {
            val previous = lerp(start, end, phase.value)
            val adjacent = abs(previous.center.x - target.center.x) <= 2.5f * target.width
            start = if (adjacent && moving) previous else target
            end = target
            if (start == end) phase.snapTo(1f)
            else {
                phase.snapTo(0f)
                phase.animateTo(1f, tween(310, easing = FastOutSlowInEasing))
            }
        }
        return Modifier.drawBehind {
            val t = phase.value
            val early = (t / 0.74f).coerceAtMost(1f)
            val late = ((t - 0.26f) / 0.74f).coerceAtLeast(0f)
            val towardsRight = end.center.x > start.center.x
            val l = lerp(start, end, if (towardsRight) late else early).left
            val r = lerp(start, end, if (towardsRight) early else late).right
            val top = end.top + inset.toPx()
            val bottom = end.bottom - inset.toPx()
            val radius = min((bottom - top) / 2, (r - l) / 2)
            if (radius <= 0f) return@drawBehind
            val x = (l + r) / 2f
            val neck = sin(Math.PI * t).toFloat() * radius * 0.42f
            val a = l + radius
            val b = r - radius
            val segment = (b - a) * 0.27f
            bridge.apply {
                reset()
                moveTo(a, top)
                cubicTo(a + segment, top, x - segment, top + neck, x, top + neck)
                cubicTo(x + segment, top + neck, b - segment, top, b, top)
                arcTo(Rect(b - radius, top, r, bottom), -90f, 180f, false)
                cubicTo(b - segment, bottom, x + segment, bottom - neck, x, bottom - neck)
                cubicTo(x - segment, bottom - neck, a + segment, bottom, a, bottom)
                arcTo(Rect(l, top, a + radius, bottom), 90f, 180f, false)
                close()
            }
            drawPath(bridge, tint)
        }
    }
}

@Composable
fun LiquidChoices(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    prominent: Boolean = false,
) {
    val anchors = remember { DockAnchors() }
    val colors = MaterialTheme.colorScheme
    val scroll = rememberScrollState()
    Row(
        modifier.fillMaxWidth().horizontalScroll(scroll)
            .padding(horizontal = 2.dp)
            .then(anchors.indicator(selectedIndex, colors.primaryContainer, if (prominent) 5.dp else 7.dp))
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        labels.forEachIndexed { index, title ->
            val selected = selectedIndex == index
            val bring = remember { BringIntoViewRequester() }
            if (selected) {
                LaunchedEffect(index, labels.size) { bring.bringIntoView() }
            }
            Box(
                Modifier.then(anchors.item(index))
                    .bringIntoViewRequester(bring)
                    .heightIn(min = 48.dp)
                    .widthIn(min = 48.dp)
                    .jellyPress()
                    .clip(CircleShape)
                    .selectable(selected = selected, role = Role.Tab, onClick = { onSelect(index) })
                    .padding(horizontal = 13.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant,
                    style = if (prominent) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.labelLarge,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                )
            }
        }
    }
}
