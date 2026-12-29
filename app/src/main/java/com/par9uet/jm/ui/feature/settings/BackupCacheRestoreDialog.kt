package com.par9uet.jm.ui.feature.settings

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import com.par9uet.jm.core.designsystem.liquid.*
import coil.ImageLoader
import org.koin.compose.getKoin
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Book
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Circle
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import com.par9uet.jm.data.repository.nativecore.MediaPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.par9uet.jm.data.database.model.ComicGroupBackup
import com.par9uet.jm.domain.store.RestoreSelection

/** 缓存目录恢复：选择要重新下载的漫画。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ComicCacheRestoreDialog(
    groups: List<ComicGroupBackup>,
    imgHost: String,
    onConfirm: (RestoreSelection) -> Unit,
    onSkip: () -> Unit,
    onDismiss: () -> Unit,
) {
    var defaultChecked by remember(groups) { mutableStateOf(true) }
    val changed = remember(groups) { mutableStateMapOf<Int, Unit>() }
    val selectedCount = if (defaultChecked) groups.size - changed.size else changed.size

    BasicAlertDialog(onDismissRequest = onDismiss) {
        Column(Modifier.widthIn(max = 520.dp).liquidGlass(26.dp)) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "重新下载",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )

                // 全选/取消全选
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "已选 $selectedCount / ${groups.size}",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    TextButton(onClick = {
                        defaultChecked = selectedCount != groups.size
                        changed.clear()
                    }) {
                        Text(if (selectedCount == groups.size) "取消全选" else "全选")
                    }
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false).heightIn(max = 390.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    itemsIndexed(groups, key = { _, group -> group.id }) { index, group ->
                        val checked = defaultChecked != (index in changed)
                        ComicRestoreRow(
                            group = group,
                            checked = checked,
                            imgHost = imgHost,
                            onToggle = {
                                if (changed.remove(index) == null) changed[index] = Unit
                            }
                        )
                    }
                }

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) { Text("取消") }
                    Spacer(modifier = Modifier.size(4.dp))
                    TextButton(onClick = onSkip) { Text("跳过下载") }
                    Spacer(modifier = Modifier.size(4.dp))
                    TextButton(enabled = selectedCount > 0, onClick = {
                        onConfirm(RestoreSelection(defaultChecked, changed.toMap().keys))
                    }) { Text("下载所选", fontWeight = FontWeight.Bold) }
                }
            }
        }
    }
}

@Composable
internal fun ComicRestoreRow(
    group: ComicGroupBackup,
    checked: Boolean,
    imgHost: String,
    onToggle: () -> Unit,
) {
    val coverUrl = if (imgHost.isNotBlank()) {
        MediaPolicy.cover(group.id, imgHost)
    } else ""
    val containerColor = if (checked) MaterialTheme.colorScheme.primaryContainer
    else MaterialTheme.colorScheme.surfaceContainer
    val contentColor = if (checked) MaterialTheme.colorScheme.onPrimaryContainer
    else MaterialTheme.colorScheme.onSurface

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(checked, role = Role.Checkbox) { onToggle() },
        shape = RoundedCornerShape(16.dp),
        color = containerColor
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp, 70.dp)
                    .clip(RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center
            ) {
                if (coverUrl.isNotBlank()) {
                    AsyncImage(
                        model = coverUrl,
                        imageLoader = getKoin().get<ImageLoader>(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Book,
                        contentDescription = null,
                        tint = contentColor,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = group.name.ifBlank { "未命名漫画" },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = contentColor,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "共 ${group.chapterCount} 章" +
                        if (group.authors.isNotEmpty()) " · ${group.authors.joinToString("、")}" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (checked) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Icon(
                imageVector = if (checked) Icons.Rounded.CheckCircle else Icons.Rounded.Circle,
                contentDescription = null,
                tint = if (checked) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp)
            )
        }
    }
}
