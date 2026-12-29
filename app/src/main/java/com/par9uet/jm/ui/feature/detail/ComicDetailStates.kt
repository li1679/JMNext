package com.par9uet.jm.ui.feature.detail

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.par9uet.jm.core.designsystem.liquid.*
import com.par9uet.jm.core.designsystem.util.shimmer
import com.par9uet.jm.core.model.Comic
import com.par9uet.jm.ui.component.ComicContentTag
import com.par9uet.jm.ui.component.ComicRoleTag
import com.par9uet.jm.ui.component.ComicWorkTag

@Composable
internal fun ComicDetailSkeleton() {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        repeat(3) {
            Box(Modifier.fillMaxWidth(if (it == 2) .65f else 1f).height(28.dp).clip(MaterialTheme.shapes.small).shimmer())
        }
    }
}

@Composable
internal fun ComicDetailErrorPage(message: String?, onRetry: () -> Unit) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Icon(Icons.Rounded.CloudOff, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                message?.takeIf(String::isNotBlank) ?: "暂时无法加载作品",
                textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FilledTonalButton(onClick = onRetry, modifier = Modifier.jellyPress()) { Text("重新加载") }
        }
    }
}

@Composable
internal fun ComicDetailSections(
    comic: Comic,
    currentId: Int?,
    downloaded: Set<Int>,
    onRead: (Int) -> Unit,
    onChapters: () -> Unit,
    onComments: () -> Unit,
) {
    val chapters = comic.comicChapterList
    Column(
        modifier = Modifier.padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        ComicDescription(comic.description)
        TagGroup("标签", comic.tagList) { ComicContentTag(it) }
        TagGroup("角色", comic.roleList) { ComicRoleTag(it) }
        TagGroup("作品", comic.workList) { ComicWorkTag(it) }

        if (chapters.size > 1) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("章节", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    TextButton(onClick = onChapters) {
                        Text("全部 ${chapters.size} 话")
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null)
                    }
                }
                val list = rememberLazyListState()
                val current = remember(chapters, currentId) { chapters.indexOfFirst { it.id == currentId } }
                LaunchedEffect(current) {
                    if (current >= 0) list.scrollToItem((current - 1).coerceAtLeast(0))
                }
                LazyRow(state = list, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    itemsIndexed(chapters, key = { _, item -> item.id }) { index, chapter ->
                        val selected = currentId == chapter.id
                        Surface(
                            onClick = { onRead(chapter.id) },
                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
                            shape = MaterialTheme.shapes.medium, modifier = Modifier.jellyPress()
                        ) {
                            Row(
                                Modifier.heightIn(min = 50.dp).padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                if (chapter.id in downloaded) Icon(Icons.Rounded.DownloadDone, "已缓存", Modifier.size(17.dp))
                                Text("第 ${chapter.sortOrder?.takeIf { it > 0 } ?: index + 1} 话", style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }
            }
        }
        Surface(
            onClick = onComments, modifier = Modifier.fillMaxWidth().jellyPress(),
            shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surface
        ) {
            Row(
                Modifier.padding(18.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(Icons.Rounded.ChatBubbleOutline, null, tint = MaterialTheme.colorScheme.primary)
                Text("评论", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Text(if (comic.commentCount > 0) formatCount(comic.commentCount) else "暂无",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
