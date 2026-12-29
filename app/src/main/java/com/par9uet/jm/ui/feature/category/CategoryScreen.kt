package com.par9uet.jm.ui.feature.category

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.compose.collectAsLazyPagingItems
import com.par9uet.jm.core.model.CategoryOrder
import com.par9uet.jm.data.storage.LocalSettingManager
import com.par9uet.jm.ui.component.Comic
import com.par9uet.jm.ui.component.ComicSkeleton
import com.par9uet.jm.ui.component.LiquidChoices
import com.par9uet.jm.ui.component.PullRefreshAndLoadMoreGrid
import com.par9uet.jm.ui.component.adaptiveComicGridCells
import com.par9uet.jm.ui.feature.home.LocalDockInset
import com.par9uet.jm.ui.feature.home.CatalogRefreshEffect
import com.par9uet.jm.ui.feature.home.OnTabScrollToTop
import org.koin.compose.getKoin
import org.koin.compose.viewmodel.koinViewModel

@Composable
fun CategoryScreen(
    viewModel: CategoryViewModel = koinViewModel(),
    settings: LocalSettingManager = getKoin().get(),
) {
    val directory by viewModel.directory.collectAsStateWithLifecycle()
    val filter by viewModel.filter.collectAsStateWithLifecycle()
    val localSetting by settings.localSettingState.collectAsStateWithLifecycle()
    val comics = viewModel.comics.collectAsLazyPagingItems()
    CatalogRefreshEffect { viewModel.loadDirectory() }
    val grid = rememberLazyGridState()
    OnTabScrollToTop("category") { grid.animateScrollToItem(0) }
    val identity = filter.effectiveSlug + ":" + filter.order.name
    var previous by rememberSaveable { mutableStateOf(identity) }
    LaunchedEffect(identity) {
        if (previous != identity) {
            previous = identity
            grid.scrollToItem(0)
        }
    }
    PullRefreshAndLoadMoreGrid(
        state = grid,
        onRefresh = {
            viewModel.loadDirectory(force = true)
            comics.refresh()
        },
        header = {
            Column {
                when {
                    directory.loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    directory.error != null || directory.categories.isEmpty() -> {
                        Column(
                            Modifier.fillMaxWidth().padding(vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(directory.error ?: "暂无分类", style = MaterialTheme.typography.bodyMedium)
                            Button(onClick = { viewModel.loadDirectory(force = true) }) { Text("重新加载分类") }
                        }
                    }
                    else -> {
                        val choices = directory.categories.map { it.slug to it.name }
                        LiquidChoices(
                            labels = choices.map { it.second },
                            selectedIndex = choices.indexOfFirst { it.first == filter.categorySlug },
                            onSelect = { viewModel.selectCategory(choices[it].first) },
                            prominent = true,
                        )
                        val children = directory.categories.firstOrNull {
                            it.slug == filter.categorySlug
                        }?.children.orEmpty()
                        if (children.isNotEmpty()) key(filter.categorySlug) {
                            LiquidChoices(
                                labels = listOf("全部") + children.map { it.name },
                                selectedIndex = children.indexOfFirst { it.slug == filter.subCategorySlug } + 1,
                                onSelect = { viewModel.selectSubCategory(children.getOrNull(it - 1)?.slug) },
                            )
                        }
                        HorizontalDivider(thickness = 0.5.dp)
                    }
                }
                LiquidChoices(
                    labels = CategoryOrder.entries.map { it.label },
                    selectedIndex = filter.order.ordinal,
                    onSelect = { viewModel.selectOrder(CategoryOrder.entries[it]) },
                )
            }
        },
        lazyPagingItems = comics,
        key = { it.id },
        columns = adaptiveComicGridCells(localSetting.searchGridColumns),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = LocalDockInset.current + 12.dp),
        emptyMessage = "暂无作品",
        skeleton = { ComicSkeleton() },
    ) { Comic(it) }
}
