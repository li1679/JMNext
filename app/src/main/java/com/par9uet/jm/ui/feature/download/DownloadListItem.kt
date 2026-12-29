package com.par9uet.jm.ui.feature.download

import com.par9uet.jm.data.database.model.DownloadComicGroup

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.ImageLoader
import coil.compose.AsyncImage
import com.par9uet.jm.core.designsystem.liquid.cardStack
import com.par9uet.jm.core.designsystem.liquid.jellyPress
import com.par9uet.jm.core.designsystem.liquid.lightSweep
import org.koin.compose.getKoin
import java.io.File

@Composable
private fun GroupCover(
    item: DownloadComicGroup,
    modifier: Modifier,
    loader: ImageLoader = getKoin().get()
) {
    Box(
        modifier
            .then(if (item.chapterCount > 1) Modifier.cardStack() else Modifier)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center
    ) {
        if (item.coverPath.isBlank()) {
            Icon(
                Icons.AutoMirrored.Rounded.MenuBook, null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp)
            )
        } else {
            AsyncImage(
                model = remember(item.coverPath) { File(item.coverPath) },
                imageLoader = loader,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
fun DownloadCoverGridItem(
    group: DownloadComicGroup,
    editing: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth()
            .semantics { if (editing) this.selected = selected }
            .jellyPress()
            .combinedClickable(
                role = Role.Button, onClick = onClick,
                onLongClickLabel = "批量管理", onLongClick = onLongClick
            ),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(Modifier.fillMaxWidth()) {
            GroupCover(group, Modifier.fillMaxWidth().aspectRatio(0.75f))
            if (editing) {
                Checkbox(
                    checked = selected, onCheckedChange = null,
                    modifier = Modifier.align(Alignment.TopEnd).padding(5.dp)
                        .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(6.dp)).padding(2.dp)
                )
            }
        }
        Text(
            group.name, maxLines = 2, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold
        )
        Text(
            text = group.chapterCount.toString() + " 章",
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
fun DownloadRowItem(
    group: DownloadComicGroup,
    editing: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onToggle: () -> Unit,
    onCancel: () -> Unit
) {
    val status = when (group.status) {
        "paused" -> "已暂停"
        "error" -> "下载失败"
        "pending" -> "排队中"
        else -> "下载中"
    }
    val progress = group.progress.coerceIn(0f, 1f)
    val animated = animateFloatAsState(progress, tween(340), label = "transfer")
    Row(
        modifier = Modifier.fillMaxWidth()
            .semantics { if (editing) this.selected = selected }
            .clip(RoundedCornerShape(16.dp))
            .background(if (editing && selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow)
            .combinedClickable(role = Role.Button, onClick = onClick, onLongClick = onLongClick, onLongClickLabel = "批量管理")
            .padding(start = 12.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        GroupCover(
            group, Modifier.width(54.dp).aspectRatio(0.75f)
                .lightSweep(group.status == "downloading", 12.dp)
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Text(
                group.name, maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold
            )
            Text(
                "$status · " + group.chapterCount + " 章 · " + (progress * 100).toInt() + "%",
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                color = if (group.status == "error") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
            )
            LinearProgressIndicator(progress = { animated.value }, modifier = Modifier.fillMaxWidth())
        }
        if (editing) {
            Checkbox(checked = selected, onCheckedChange = null, modifier = Modifier.padding(horizontal = 12.dp))
        } else {
            Row {
                IconButton(onClick = onToggle, modifier = Modifier.jellyPress()) {
                    when (group.status) {
                        "paused" -> Icon(Icons.Rounded.PlayArrow, "继续下载")
                        "error" -> Icon(Icons.Rounded.Refresh, "重试下载")
                        else -> Icon(Icons.Rounded.Pause, "暂停下载")
                    }
                }
                IconButton(onClick = onCancel, modifier = Modifier.jellyPress()) {
                    Icon(Icons.Rounded.Close, "删除下载任务", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
