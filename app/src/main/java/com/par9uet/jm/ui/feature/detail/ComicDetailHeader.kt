package com.par9uet.jm.ui.feature.detail

import android.os.SystemClock
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.RemoveRedEye
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import com.par9uet.jm.ui.component.rememberClipboard
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.par9uet.jm.core.common.ToastManager
import com.par9uet.jm.core.designsystem.liquid.*
import com.par9uet.jm.core.designsystem.util.shimmer
import com.par9uet.jm.core.model.Comic
import com.par9uet.jm.ui.component.ComicCoverImage
import org.koin.compose.getKoin

/** 仅在主线程传递一次点击几何。没有 View、Bitmap 或离场页面的引用。 */
internal object CoverLaunch {
    private var source: Pair<Int, Rect>? = null
    private var arrivedAt = 0L
    private var returning: Int? = null
    private var departedAt = 0L

    fun start(comicId: Int, bounds: Rect) {
        returning = null
        arrivedAt = SystemClock.uptimeMillis()
        source = comicId to bounds
    }

    fun consume(comicId: Int): Rect? {
        val item = source ?: return null
        if (item.first != comicId) return null
        source = null
        return item.second.takeIf {
            SystemClock.uptimeMillis() - arrivedAt < 1_000 && it.width > 0 && it.height > 0
        }
    }

    fun leave(comicId: Int) {
        returning = comicId
        departedAt = SystemClock.uptimeMillis()
    }

    fun returned(comicId: Int): Boolean {
        if (comicId != returning) return false
        returning = null
        return SystemClock.uptimeMillis() - departedAt < 550
    }
}

@Composable
internal fun DetailCover(
    comic: Comic,
    source: Rect?,
    modifier: Modifier,
    showId: Boolean = false,
) {
    var target by remember { mutableStateOf<Rect?>(null) }
    val motion = LocalMotionPolicy.current.expressive && source != null
    val progress = remember { Animatable(if (motion) 0f else 1f) }
    LaunchedEffect(target, motion) {
        if (target != null && motion) progress.animateTo(1f, tween(285, easing = FastOutSlowInEasing))
        if (!motion) progress.snapTo(1f)
    }
    ComicCoverImage(
        comic, showIdChip = showId,
        modifier = modifier.zIndex(1f)
            .onGloballyPositioned { if (target == null) target = it.boundsInWindow() }
            .graphicsLayer {
                val destination = target
                val t = progress.value
                if (source != null && destination != null && t < 1f) {
                    val ratio = (source.width / size.width.coerceAtLeast(1f)).coerceIn(.4f, 2.5f)
                    scaleX = 1f + (ratio - 1f) * (1f - t)
                    scaleY = scaleX
                    translationX = (source.center.x - destination.center.x) * (1f - t)
                    translationY = (source.center.y - destination.center.y) * (1f - t)
                    cameraDistance = 18f * density
                    rotationY = -11f * (1f - t)
                }
                alpha = if (t == 0f && motion) 0f else 1f
            }
    )
}

@Composable
internal fun ComicDetailHeader(
    comic: Comic,
    loading: Boolean,
    source: Rect?,
    onAuthorClick: (String) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    // 封面本身是唯一图片源，背景雾光用主题的低对比色，不重复请求缩略图。
    Row(
        modifier = Modifier.fillMaxWidth()
            .background(Brush.verticalGradient(listOf(colors.primary.copy(alpha = .085f), Color.Transparent)))
            .padding(horizontal = 16.dp, vertical = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        DetailCover(comic, source, Modifier.width(116.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (loading) {
                listOf(1f, .86f, .56f, .76f).forEach { width ->
                    Box(Modifier.fillMaxWidth(width).height(22.dp).clip(MaterialTheme.shapes.small).shimmer())
                }
            } else {
                DetailInformation(comic, onAuthorClick)
            }
        }
    }
}

@Composable
internal fun DetailInformation(comic: Comic, onAuthorClick: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    var expanded by rememberSaveable(comic.id) { mutableStateOf(false) }
    var clipped by remember(comic.id) { mutableStateOf(false) }
    Text(
        comic.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
        maxLines = if (expanded) Int.MAX_VALUE else 3,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { if (!expanded) clipped = it.hasVisualOverflow },
        modifier = Modifier.fillMaxWidth().animateContentSize().clickable(enabled = clipped) { expanded = !expanded }
    )
    if (comic.authorList.isNotEmpty()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            comic.authorList.forEach { author ->
                Text(
                    author, style = MaterialTheme.typography.bodyMedium, color = colors.primary,
                    modifier = Modifier.clickable { onAuthorClick(author) }.padding(vertical = 8.dp)
                )
            }
        }
    }
    val clipboard = rememberClipboard()
    val toast = getKoin().get<ToastManager>()
    Row(
        Modifier.clip(CircleShape).background(colors.surfaceContainer)
            .clickable {
                clipboard.copy(comic.id.toString())
                toast.showAsync("已复制 JM${comic.id}")
            }.padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text("JM${comic.id}", style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
        Icon(Icons.Rounded.ContentCopy, "复制编号", Modifier.size(15.dp), tint = colors.onSurfaceVariant)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ComicStat(Icons.Rounded.Favorite, "喜欢", comic.likeCount)
        ComicStat(Icons.Rounded.RemoveRedEye, "浏览", comic.readCount)
    }
}

internal fun formatCount(value: Int): String {
    if (value < 10_000) return value.toString()
    val whole = value / 10_000
    val digit = (value % 10_000) / 1000
    return if (digit == 0) "${whole}万" else "$whole.${digit}万"
}

@Composable
private fun ComicStat(icon: ImageVector, label: String, value: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, label, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(formatCount(value), style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
internal fun TagGroup(title: String, tags: List<String>, tag: @Composable (String) -> Unit) {
    if (tags.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            tags.distinct().forEach { key(it) { tag(it) } }
        }
    }
}

@Composable
internal fun ComicDescription(description: String) {
    if (description.isBlank()) return
    var expanded by rememberSaveable(description) { mutableStateOf(false) }
    var truncated by remember(description) { mutableStateOf(false) }
    Column {
        Text(
            text = description,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = if (expanded) Int.MAX_VALUE else 4,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (!expanded) truncated = it.hasVisualOverflow },
            modifier = Modifier.fillMaxWidth().animateContentSize()
        )
        if (truncated) TextButton(onClick = { expanded = !expanded }, contentPadding = PaddingValues(0.dp)) {
            Text(if (expanded) "收起简介" else "展开简介")
        }
    }
}
