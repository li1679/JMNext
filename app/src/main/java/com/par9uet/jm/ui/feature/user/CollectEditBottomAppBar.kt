package com.par9uet.jm.ui.feature.user

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DriveFileMove
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.par9uet.jm.core.designsystem.liquid.*

/** 收藏和历史共用同一批量工具条，只有真实收藏才能移动。 */
@Composable
internal fun CollectEditBottomAppBar(
    selectedCount: Int,
    onClose: () -> Unit,
    onCache: () -> Unit,
    onDelete: () -> Unit,
    onMove: (() -> Unit)? = null
) {
    val expressive = LocalMotionPolicy.current.expressive
    var confirmDownload by remember(selectedCount) { mutableStateOf(false) }
    val reveal = remember { Animatable(if (expressive) .8f else 1f) }
    LaunchedEffect(Unit) { reveal.animateTo(1f, spring(.75f, 500f)) }
    Box(
        modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth()
                .graphicsLayer { scaleX = reveal.value; translationY = (1f - reveal.value) * size.height }
                .liquidGlass(29.dp).heightIn(min = 58.dp).padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onClose, modifier = Modifier.jellyPress()) { Icon(Icons.Rounded.Close, "退出编辑") }
            AnimatedContent(selectedCount, modifier = Modifier.weight(1f), label = "selection") {
                Text("已选 $it", style = MaterialTheme.typography.titleSmall)
            }
            IconButton(onClick = { confirmDownload = true }, enabled = selectedCount > 0, modifier = Modifier.jellyPress()) {
                Icon(Icons.Rounded.Download, "下载所选作品")
            }
            if (onMove != null) IconButton(onClick = onMove, enabled = selectedCount > 0, modifier = Modifier.jellyPress()) {
                Icon(Icons.AutoMirrored.Rounded.DriveFileMove, "移动收藏")
            }
            IconButton(onClick = onDelete, enabled = selectedCount > 0, modifier = Modifier.jellyPress()) {
                Icon(Icons.Rounded.Delete, if (onMove == null) "删除历史" else "取消收藏", tint = MaterialTheme.colorScheme.error)
            }
        }
    }
    if (confirmDownload) AlertDialog(
        onDismissRequest = { confirmDownload = false },
        title = { Text("下载所选 $selectedCount 部作品？") },
        text = { Text("将下载全部章节，跳过已有章节。") },
        confirmButton = {
            TextButton(onClick = {
                if (!confirmDownload) return@TextButton
                confirmDownload = false
                onCache()
            }) { Text("下载全部章节") }
        },
        dismissButton = { TextButton(onClick = { confirmDownload = false }) { Text("取消") } }
    )
}
