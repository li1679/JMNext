package com.par9uet.jm.ui.feature.user

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.par9uet.jm.core.designsystem.liquid.*
import com.par9uet.jm.core.model.TagFilterLogic

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FilterDialog(
    initial: CollectComicLocalFilter, tagCounts: Map<String, Int>, authorCounts: Map<String, Int>,
    loading: Boolean, onDismiss: () -> Unit, apply: (CollectComicLocalFilter) -> Unit
) {
    var tagsTab by remember { mutableStateOf(true) }
    var query by remember { mutableStateOf("") }
    var draft by remember { mutableStateOf(initial) }
    val selected = if (tagsTab) draft.selectedTags else draft.selectedAuthors
    val counts = if (tagsTab) tagCounts else authorCounts
    val matches = remember(counts, query, selected) {
        (counts.keys + selected).filter { it.contains(query.trim(), ignoreCase = true) }
    }
    val chosen = draft.selectedTags.size + draft.selectedAuthors.size
    val typing = WindowInsets.ime.getBottom(LocalDensity.current) > 0

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier.fillMaxSize().imePadding().padding(horizontal = 18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!typing) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("筛选收藏", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    IconButton(onClick = onDismiss, modifier = Modifier.jellyPress()) { Icon(Icons.Rounded.Close, "关闭") }
                }
                PrimaryTabRow(selectedTabIndex = if (tagsTab) 0 else 1, containerColor = Color.Transparent) {
                    Tab(selected = tagsTab, onClick = { tagsTab = true; query = "" },
                        text = { Text("标签 · ${draft.selectedTags.size}") })
                    Tab(selected = !tagsTab, onClick = { tagsTab = false; query = "" },
                        text = { Text("作者 · ${draft.selectedAuthors.size}") })
                }
                if (tagsTab) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TagFilterLogic.entries.forEach { logic ->
                            FilterChip(
                                selected = draft.tagLogic == logic, onClick = { draft = draft.copy(tagLogic = logic) },
                                label = { Text(logic.label) }
                            )
                        }
                    }
                }
            }
            OutlinedTextField(
                value = query, onValueChange = { query = it }, singleLine = true,
                placeholder = { Text(if (tagsTab) "搜索标签" else "搜索作者") },
                leadingIcon = { Icon(Icons.Rounded.Search, null) },
                trailingIcon = {
                    if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Rounded.Close, "清除") }
                },
                modifier = Modifier.fillMaxWidth().lightSweep(loading, 18.dp),
                shape = MaterialTheme.shapes.large,
                colors = OutlinedTextFieldDefaults.colors(
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    unfocusedBorderColor = Color.Transparent
                )
            )
            if (loading) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("正在统计标签和作者…", style = MaterialTheme.typography.labelLarge)
            }
            Box(Modifier.fillMaxWidth().weight(1f)) {
                if (matches.isEmpty() && !loading) {
                    Text(
                        if (query.isNotBlank()) "没有匹配的内容" else "当前收藏夹暂无可用选项",
                        Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else key(tagsTab, query) {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(142.dp),
                        contentPadding = PaddingValues(vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(matches, key = { it }) { name ->
                            val checked = name in selected
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = if (checked) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow
                            ) {
                                Row(
                                    Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox) { newValue ->
                                        val choices = if (newValue) selected + name else selected - name
                                        draft = if (tagsTab) draft.copy(selectedTags = choices) else draft.copy(selectedAuthors = choices)
                                    }.heightIn(min = 50.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(name, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodyMedium)
                                    Text(
                                        counts[name]?.toString() ?: "—", color = MaterialTheme.colorScheme.primary,
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (!typing) Row(
                Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                TextButton(
                    onClick = { apply(CollectComicLocalFilter(searchText = initial.searchText)) },
                    modifier = Modifier.weight(1f).heightIn(min = 50.dp)
                ) { Text("清空") }
                Button(onClick = { apply(draft) }, modifier = Modifier.weight(1.5f).heightIn(min = 50.dp).jellyPress()) {
                    Text(if (chosen == 0) "应用" else "应用 · $chosen")
                }
            }
        }
    }
}

