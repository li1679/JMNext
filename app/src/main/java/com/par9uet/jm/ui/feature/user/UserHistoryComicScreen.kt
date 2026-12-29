package com.par9uet.jm.ui.feature.user

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.History
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.LoadState
import androidx.paging.compose.collectAsLazyPagingItems
import com.par9uet.jm.core.designsystem.liquid.*
import com.par9uet.jm.data.storage.LocalSettingManager
import com.par9uet.jm.domain.store.ReadHistoryManager
import com.par9uet.jm.navigation.LocalMainNavController
import com.par9uet.jm.ui.component.Comic
import com.par9uet.jm.ui.component.ComicSkeleton
import com.par9uet.jm.ui.component.CommonScaffold
import com.par9uet.jm.ui.component.adaptiveComicGridCells
import org.koin.compose.getKoin
import org.koin.compose.viewmodel.koinActivityViewModel

private fun dayLabel(time: Long, today: LocalDate): String {
    if (time <= 0) return "其他阅读记录"
    val day = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate()
    return when (day) {
        today -> "今天"
        today.minusDays(1) -> "昨天"
        else -> if (day.year == today.year) "${day.monthValue} 月 ${day.dayOfMonth} 日" else day.toString()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UserHistoryComicScreen(
    userViewModel: UserViewModel = koinActivityViewModel(),
    localSettingManager: LocalSettingManager = getKoin().get(),
    historyManager: ReadHistoryManager = getKoin().get()
) {
    val pages = userViewModel.historyComicPager.collectAsLazyPagingItems()
    val edit by userViewModel.historyEditState.collectAsStateWithLifecycle()
    val settings by localSettingManager.localSettingState.collectAsStateWithLifecycle()
    val snapshot = pages.itemSnapshotList
    val history by remember(snapshot, historyManager) {
        historyManager.observe(snapshot.items.map { it.historyId })
    }.collectAsStateWithLifecycle(initialValue = emptyMap())
    val nav = LocalMainNavController.current
    var confirm by remember { mutableStateOf(false) }
    val selected = if (edit.editing) remember(pages.itemSnapshotList, edit.selectedComicIds) {
        pages.itemSnapshotList.items.filter { it.id in edit.selectedComicIds }
    } else emptyList()
    BackHandler(enabled = edit.editing) { userViewModel.clearHistorySelection() }
    DisposableEffect(userViewModel) { onDispose { userViewModel.clearHistorySelection() } }
    val columns = adaptiveComicGridCells(settings.historyGridColumns)
    CommonScaffold(
        title = "阅读历史",
        onNavigateBack = if (edit.editing) userViewModel::clearHistorySelection else null,
        bottomBar = {
            if (edit.editing) {
                CollectEditBottomAppBar(
                    selectedCount = selected.size,
                    onClose = userViewModel::clearHistorySelection,
                    onCache = { userViewModel.cacheHistoryComics(selected) },
                    onDelete = { confirm = true }
                )
            }
        }
    ) {
        val refresh = pages.loadState.refresh
        val append = pages.loadState.append
        // 仅按有本地阅读时间的作品分组，未知日期沿用远端次序。仍使用原分页索引请求下一页。
        val sections = remember(snapshot, history) {
            val today = LocalDate.now()
            snapshot.items.indices.groupBy { index ->
                val comic = snapshot.items[index]
                val stamp = history[comic.historyId]?.lastReadAt ?: 0L
                dayLabel(stamp, today)
            }
        }
        PullToRefreshBox(
            isRefreshing = refresh is LoadState.Loading && pages.itemCount > 0,
            onRefresh = { if (!edit.editing) pages.refresh() }, modifier = Modifier.fillMaxSize()
        ) {
            LazyVerticalGrid(
                columns = columns, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(14.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (refresh is LoadState.Loading && pages.itemCount == 0) {
                    items(12) { ComicSkeleton(Modifier.fillMaxWidth()) }
                }
                if (refresh is LoadState.Error) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        ListMessage(Icons.Rounded.History, refresh.error.message ?: "读取历史失败", pages::retry)
                    }
                }
                sections.forEach { (label, indices) ->
                    if (sections.size > 1 || label != "其他阅读记录") {
                        item(key = "section:$label", span = { GridItemSpan(maxLineSpan) }) {
                            Text(label, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    items(indices, key = { snapshot.items[it].id }) { index ->
                        val comic = pages[index + snapshot.placeholdersBefore] ?: return@items
                        val progress = history[comic.historyId]
                        Column {
                            Comic(
                                comic = comic,
                                editing = edit.editing,
                                selected = comic.id in edit.selectedComicIds,
                                onLongClick = {
                                    if (edit.editing) userViewModel.toggleHistorySelected(comic.id)
                                    else userViewModel.enterHistoryEdit(comic.id)
                                },
                                onToggleSelected = { userViewModel.toggleHistorySelected(comic.id) },
                                onBeforeOpenDetail = userViewModel::clearHistorySelection
                            )
                            if (!edit.editing && progress != null && progress.lastChapterId > 0 && progress.lastChapterPageCount > 0) {
                                val total = progress.lastChapterPageCount
                                val page = progress.lastPageIndex.coerceIn(0, total - 1) + 1
                                Surface(
                                    onClick = { nav.navigate("comicRead/${progress.lastChapterId}") { launchSingleTop = true } },
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).jellyPress(),
                                    color = MaterialTheme.colorScheme.background
                                ) {
                                    Column(verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically)) {
                                        Text(
                                            "续读  $page / $total", style = MaterialTheme.typography.labelMedium,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.primary
                                        )
                                        LinearProgressIndicator(
                                            progress = { page.toFloat() / total },
                                            modifier = Modifier.fillMaxWidth().height(3.dp),
                                            trackColor = MaterialTheme.colorScheme.primary.copy(alpha = .14f)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                if (refresh is LoadState.NotLoading) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        when {
                            append is LoadState.Loading -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(Modifier.size(24.dp))
                            }
                            append is LoadState.Error -> ListMessage(Icons.Rounded.History, append.error.message ?: "加载失败", pages::retry)
                            pages.itemCount == 0 -> ListMessage(Icons.Rounded.History, "暂无阅读记录")
                            append.endOfPaginationReached -> Text(
                                "没有更多了", style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("删除 ${selected.size} 条阅读历史？") },
            text = { Text("这会从账号历史中移除这些作品，不会删除已下载的文件。") },
            confirmButton = {
                TextButton(enabled = selected.isNotEmpty(), onClick = {
                    userViewModel.deleteHistoryComics(selected)
                    confirm = false
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } }
        )
    }
}
