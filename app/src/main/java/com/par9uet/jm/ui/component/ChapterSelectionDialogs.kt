package com.par9uet.jm.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.par9uet.jm.core.designsystem.liquid.jellyPress
import com.par9uet.jm.core.designsystem.liquid.liquidGlass
import com.par9uet.jm.core.model.ComicChapter

@Composable
fun ChapterMultiSelectDialog(
    title: String,
    chapters: List<ComicChapter>,
    selectedChapterIds: Set<Int>,
    onSelectedChange: (Set<Int>) -> Unit,
    onDismiss: () -> Unit,
    confirmText: String,
    onConfirm: () -> Unit,
    secondaryConfirmText: String? = null,
    onSecondaryConfirm: (() -> Unit)? = null,
) {
    val all = remember(chapters) { chapters.map { it.id }.toSet() }
    val checked = all.isNotEmpty() && selectedChapterIds.containsAll(all)
    var rangeMode by remember(chapters) { mutableStateOf(false) }
    var start by remember(chapters) { mutableStateOf<Int?>(null) }
    fun choose(index: Int) {
        val id = chapters[index].id
        val begin = start
        if (!rangeMode) {
            onSelectedChange(if (id in selectedChapterIds) selectedChapterIds - id else selectedChapterIds + id)
        } else if (begin == null) {
            start = index
        } else {
            val range = minOf(index, begin)..maxOf(index, begin)
            val ids = range.map { chapters[it].id }
            onSelectedChange(if (selectedChapterIds.containsAll(ids)) selectedChapterIds - ids.toSet() else selectedChapterIds + ids)
            start = null
            rangeMode = false
        }
    }

    ChapterDialogLayout(
        title = title,
        onDismiss = onDismiss,
        footer = {
            TextButton(onClick = onDismiss) { Text("取消") }
            if (secondaryConfirmText != null && onSecondaryConfirm != null) {
                TextButton(onClick = onSecondaryConfirm, enabled = selectedChapterIds.isNotEmpty() && !rangeMode) {
                    Text(secondaryConfirmText)
                }
            }
            Button(
                modifier = Modifier.jellyPress(),
                onClick = onConfirm,
                enabled = selectedChapterIds.isNotEmpty() && !rangeMode,
            ) { Text(confirmText) }
        },
    ) {
        if (chapters.isEmpty()) {
            Text("暂无可选章节", Modifier.padding(20.dp))
        } else {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (!rangeMode) "已选 ${selectedChapterIds.size} / ${chapters.size}"
                    else if (start == null) "选择起点" else "选择终点",
                    Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (chapters.size > 2) TextButton(onClick = {
                    rangeMode = !rangeMode
                    start = null
                }) { Text(if (rangeMode) "取消连选" else "连选") }
                TextButton(onClick = {
                    rangeMode = false
                    start = null
                    onSelectedChange(if (checked) emptySet() else all)
                }) { Text(if (checked) "取消全选" else "全选") }
            }
            LazyColumn(Modifier.weight(1f, fill = false)) {
                itemsIndexed(chapters, key = { _, chapter -> chapter.id }) { index, chapter ->
                    val selected = chapter.id in selectedChapterIds
                    val modifier = if (rangeMode) Modifier.clickable { choose(index) }
                    else Modifier.toggleable(selected, role = Role.Checkbox) { choose(index) }
                    Choice(
                        chapter.name.ifBlank { "第 ${index + 1} 章" },
                        selected || start == index,
                        modifier,
                    ) {
                        if (start == index) Text("起点", color = MaterialTheme.colorScheme.primary)
                        else Checkbox(checked = selected, onCheckedChange = null)
                    }
                }
            }
        }
    }
}

@Composable
fun ChapterSingleSelectDialog(
    title: String,
    chapters: List<ComicChapter>,
    currentChapterId: Int?,
    onDismiss: () -> Unit,
    onSelect: (ComicChapter) -> Unit,
) {
    ChapterDialogLayout(
        title = title,
        onDismiss = onDismiss,
        footer = { TextButton(onClick = onDismiss) { Text("取消") } },
    ) {
        if (chapters.isEmpty()) Text("暂无可选章节", Modifier.padding(20.dp))
        else {
            val initial = (chapters.indexOfFirst { it.id == currentChapterId } - 2).coerceAtLeast(0)
            LazyColumn(Modifier.weight(1f, fill = false), state = rememberLazyListState(initial)) {
                itemsIndexed(chapters, key = { _, chapter -> chapter.id }) { index, chapter ->
                    val current = chapter.id == currentChapterId
                    Choice(
                        chapter.name.ifBlank { "第 ${index + 1} 章" },
                        current, Modifier.clickable { onSelect(chapter) },
                    ) {
                        if (current) Icon(Icons.Rounded.Check, "当前章节", tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChapterDialogLayout(
    title: String,
    onDismiss: () -> Unit,
    footer: @Composable () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().heightIn(max = 610.dp).liquidGlass(26.dp)) {
            Text(title, Modifier.padding(20.dp), style = MaterialTheme.typography.titleLarge)
            HorizontalDivider(thickness = 0.5.dp)
            content()
            HorizontalDivider(thickness = 0.5.dp)
            FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.End),
            ) { footer() }
        }
    }
}

@Composable
private fun Choice(
    name: String,
    selected: Boolean,
    modifier: Modifier,
    trailing: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().background(if (selected) colors.primaryContainer else colors.surface)
            .then(modifier).heightIn(min = 54.dp).padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            name, Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge,
            color = if (selected) colors.onPrimaryContainer else colors.onSurface,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        trailing()
    }
}
