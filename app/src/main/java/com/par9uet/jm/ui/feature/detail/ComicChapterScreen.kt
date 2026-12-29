package com.par9uet.jm.ui.feature.detail

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.par9uet.jm.core.designsystem.liquid.*
import com.par9uet.jm.domain.store.ReadHistoryManager
import com.par9uet.jm.domain.store.UserManager
import com.par9uet.jm.navigation.LocalMainNavController
import com.par9uet.jm.ui.component.CommonScaffold
import kotlinx.coroutines.launch
import org.koin.compose.getKoin
import org.koin.compose.viewmodel.koinActivityViewModel

@Composable
fun ComicChapterScreen(
    comicId: Int = -1,
    currentChapterId: Int = -1,
    comicDetailViewModel: ComicDetailViewModel = koinActivityViewModel(),
    readHistoryManager: ReadHistoryManager = getKoin().get(),
) {
    val account by getKoin().get<UserManager>().userState.collectAsStateWithLifecycle()
    val uid = account.data?.id ?: 0
    val detail by comicDetailViewModel.comicDetailState.collectAsStateWithLifecycle()
    val ready = comicDetailViewModel.isShowing(comicId, uid)
    val comic = detail.data.takeIf { ready }
    val album = comic?.historyId ?: 0
    val history by remember(album, comic?.comicChapterList) {
        readHistoryManager.observeTarget(album, comic?.comicChapterList.orEmpty().map { it.id }, opened = true)
    }
        .collectAsStateWithLifecycle(initialValue = null)
    val downloaded by remember(comicId) { comicDetailViewModel.downloadedChapters(comicId) }
        .collectAsStateWithLifecycle(initialValue = emptySet())
    val nav = LocalMainNavController.current
    val scope = rememberCoroutineScope()
    val grid = rememberLazyGridState()
    var descending by rememberSaveable(comicId) { mutableStateOf(false) }
    LaunchedEffect(comicId, uid) { comicDetailViewModel.open(comicId) }
    val read = remember(history) { history?.progress?.readChapterIds.orEmpty().toSet() }
    val active = history?.takeIf { it.resumed }?.chapter ?: currentChapterId
    val chapters = remember(comic, descending) {
        val all = comic?.comicChapterList.orEmpty()
        if (descending) all.asReversed() else all
    }
    val fullyDownloaded = remember(chapters, downloaded) { chapters.all { it.id in downloaded } }
    val target = remember(chapters, active) { chapters.indexOfFirst { it.id == active } }
    LaunchedEffect(target, descending) {
        if (target >= 0) grid.scrollToItem(target)
        else if (chapters.isNotEmpty()) grid.scrollToItem(0)
    }
    CommonScaffold(title = "选择章节") {
        when {
            comic == null && ready && detail.isError ->
                ComicDetailErrorPage(detail.errorMsg) { comicDetailViewModel.getComicDetail(comicId) }
            comic == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            chapters.isEmpty() -> ComicDetailErrorPage("暂无可阅读章节") { comicDetailViewModel.getComicDetail(comicId) }
            else -> Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("共 ${chapters.size} 话", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    if (target >= 0) {
                        IconButton(
                            onClick = { scope.launch { grid.animateScrollToItem(target) } },
                            modifier = Modifier.jellyPress()
                        ) { Icon(Icons.Rounded.MyLocation, "定位到上次阅读的章节") }
                    }
                    TextButton(onClick = { descending = !descending }, modifier = Modifier.jellyPress().liquidGlass()) {
                        Icon(Icons.Rounded.SwapVert, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (descending) "倒序" else "正序")
                    }
                }
                LazyVerticalGrid(
                    state = grid,
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    columns = GridCells.Adaptive(98.dp)
                ) {
                    itemsIndexed(chapters, key = { _, item -> item.id }) { index, chapter ->
                        val cached = chapter.id in downloaded
                        val current = chapter.id == active
                        val seen = chapter.id in read
                        val number = chapter.sortOrder?.takeIf { it > 0 }
                            ?: if (descending) chapters.size - index else index + 1
                        val colors = MaterialTheme.colorScheme
                        Surface(
                            modifier = Modifier.fillMaxWidth().jellyPress().semantics {
                                stateDescription = when {
                                    current -> "上次阅读"
                                    seen -> "已读"
                                    else -> "未读"
                                }
                            },
                            shape = MaterialTheme.shapes.medium,
                            color = when {
                                current -> colors.primary
                                seen -> colors.surfaceContainerHigh
                                else -> colors.surface
                            },
                            contentColor = when {
                                current -> colors.onPrimary
                                seen -> colors.onSurfaceVariant
                                else -> colors.onSurface
                            },
                            onClick = {
                                val route = if (fullyDownloaded) "localComicRead" else "comicRead"
                                nav.navigate("$route/${chapter.id}") { launchSingleTop = true }
                            }
                        ) {
                            Row(
                                Modifier.heightIn(min = 54.dp).padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally)
                            ) {
                                if (cached) Icon(Icons.Rounded.DownloadDone, "已下载", Modifier.size(16.dp))
                                Text(
                                    "第 $number 话", style = MaterialTheme.typography.labelLarge,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    fontWeight = if (current) FontWeight.Bold else FontWeight.Medium
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
