package com.par9uet.jm.ui.feature.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.compose.collectAsLazyPagingItems
import com.par9uet.jm.core.designsystem.component.SelectDialog
import com.par9uet.jm.core.designsystem.component.SelectOption
import com.par9uet.jm.core.designsystem.liquid.jellyPress
import com.par9uet.jm.core.designsystem.liquid.liquidGlass
import com.par9uet.jm.ui.component.Comic
import com.par9uet.jm.ui.component.ComicSkeleton
import com.par9uet.jm.ui.component.CommonScaffold
import com.par9uet.jm.ui.component.LiquidChoices
import com.par9uet.jm.ui.component.PullRefreshAndLoadMoreGrid
import com.par9uet.jm.ui.component.adaptiveComicGridCells
import org.koin.compose.viewmodel.koinActivityViewModel

@Composable
fun ComicWeekRecommendScreen(comicViewModel: ComicViewModel = koinActivityViewModel()) {
    val state by comicViewModel.weekDataState.collectAsStateWithLifecycle()
    val filter by comicViewModel.weekFilterState.collectAsStateWithLifecycle()
    val issues = state.data?.categoryList.orEmpty()
    val types = state.data?.typeList.orEmpty()
    val selected = issues.find { it.first == filter.categoryId }
    var chooseIssue by remember { mutableStateOf(false) }
    CatalogRefreshEffect { comicViewModel.getWeekData() }

    CommonScaffold(title = "每周必看") {
        when {
            state.isError || (state.data != null && (issues.isEmpty() || types.isEmpty())) -> {
                Column(
                    Modifier.fillMaxWidth().padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Text(state.errorMsg ?: "暂无周刊")
                    Button(onClick = { comicViewModel.getWeekData(force = true) }) { Text("重试") }
                }
            }
            selected == null || filter.typeId == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            else -> {
                val currentTitle = state.data?.categoryTitles?.get(selected.first)
                val books = comicViewModel.weekComicPager.collectAsLazyPagingItems()
                Column(Modifier.fillMaxSize()) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
                            .jellyPress().liquidGlass(22.dp).clickable { chooseIssue = true }
                            .heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.CalendarMonth, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
                        Column(Modifier.weight(1f)) {
                            Text(selected.second, style = MaterialTheme.typography.titleMedium)
                            if (!currentTitle.isNullOrBlank() && currentTitle != selected.second) {
                                Text(
                                    currentTitle, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Icon(Icons.Rounded.ExpandMore, "切换期数")
                    }
                    LiquidChoices(
                        labels = types.map { it.second },
                        selectedIndex = types.indexOfFirst { it.first == filter.typeId },
                        onSelect = { comicViewModel.changeWeekTypeFilter(types[it].first) },
                        modifier = Modifier.padding(horizontal = 14.dp),
                    )
                    key(filter.categoryId, filter.typeId) {
                        PullRefreshAndLoadMoreGrid(
                            modifier = Modifier.weight(1f),
                            lazyPagingItems = books,
                            key = { it.id },
                            onRefresh = {
                                comicViewModel.getWeekData(force = true)
                                books.refresh()
                            },
                            columns = adaptiveComicGridCells(),
                            emptyMessage = "本期暂无作品",
                            skeleton = { ComicSkeleton() },
                        ) { Comic(it) }
                    }
                }
                if (chooseIssue) SelectDialog(
                    title = "选择期数",
                    value = filter.categoryId,
                    selectOptionList = remember(issues) { issues.map { SelectOption(it.second, it.first) } },
                    onSelect = {
                        comicViewModel.changeWeekCategoryFilter(it)
                        chooseIssue = false
                    },
                    onDismissRequest = { chooseIssue = false },
                )
            }
        }
    }
}
