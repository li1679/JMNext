package com.par9uet.jm.ui.feature.search

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.compose.collectAsLazyPagingItems
import com.par9uet.jm.data.repository.nativecore.searchInput
import com.par9uet.jm.core.model.ComicSearchOrderFilter
import com.par9uet.jm.data.storage.LocalSettingManager
import com.par9uet.jm.navigation.LocalMainNavController
import com.par9uet.jm.ui.component.Comic
import com.par9uet.jm.ui.component.ComicSkeleton
import com.par9uet.jm.ui.component.CommonScaffold
import com.par9uet.jm.ui.component.LiquidChoices
import com.par9uet.jm.ui.component.PullRefreshAndLoadMoreGrid
import com.par9uet.jm.ui.component.adaptiveComicGridCells
import com.par9uet.jm.ui.feature.detail.ComicDetailViewModel
import com.par9uet.jm.ui.feature.home.ComicViewModel
import org.koin.compose.getKoin
import org.koin.compose.viewmodel.koinActivityViewModel

@Composable
fun ComicSearchResultScreen(
    comicViewModel: ComicViewModel = koinActivityViewModel(),
    comicDetailViewModel: ComicDetailViewModel = koinActivityViewModel(),
    localSettingManager: LocalSettingManager = getKoin().get(),
) {
    val nav = LocalMainNavController.current
    val settings by localSettingManager.localSettingState.collectAsStateWithLifecycle()
    val pages = comicViewModel.searchComicPager.collectAsLazyPagingItems()
    val filter by comicViewModel.searchComicFilterState.collectAsStateWithLifecycle()
    val redirect by comicViewModel.searchComicIdState.collectAsStateWithLifecycle()
    val title = filter.searchContent.ifBlank { "搜索" }

    fun edit() {
        val previous = nav.previousBackStackEntry
        val exclusions = searchInput("", filter.excludedTags).encoded
        if (previous?.destination?.route?.startsWith("comicSearch?") == true) {
            previous.savedStateHandle["searchContent"] = filter.searchContent
            previous.savedStateHandle["excludedTags"] = exclusions
            nav.popBackStack()
        } else {
            nav.popBackStack()
            nav.navigate("comicSearch?searchContent=${Uri.encode(filter.searchContent)}&excludedTags=${Uri.encode(exclusions)}") {
                launchSingleTop = true
            }
        }
    }

    BackHandler(onBack = ::edit)
    LaunchedEffect(redirect) {
        val id = redirect ?: return@LaunchedEffect
        comicDetailViewModel.reset(id)
        comicViewModel.consumeSearchComicId()
        // No empty results page behind a server-directed single comic.
        val resultDestination = nav.currentDestination?.id
        nav.navigate("comicDetail/$id") {
            if (resultDestination != null) popUpTo(resultDestination) { inclusive = true }
            launchSingleTop = true
        }
    }

    CommonScaffold(
        title = title,
        onNavigateBack = ::edit,
        titleContent = {
            Row(
                Modifier.fillMaxWidth().clickable(onClick = ::edit).padding(end = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    title, Modifier.weight(1f), maxLines = 2,
                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleLarge,
                )
                Icon(Icons.Rounded.Edit, "编辑搜索", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
    ) {
        LiquidChoices(
            labels = ComicSearchOrderFilter.entries.map { it.label },
            selectedIndex = filter.order.ordinal,
            onSelect = { comicViewModel.changeSearchComicOrderFilter(ComicSearchOrderFilter.entries[it]) },
            modifier = Modifier.padding(horizontal = 14.dp),
        )
        key(filter) {
            PullRefreshAndLoadMoreGrid(
                modifier = Modifier.fillMaxWidth(),
                lazyPagingItems = pages,
                key = { it.id },
                columns = adaptiveComicGridCells(settings.searchGridColumns),
                state = rememberLazyGridState(),
                emptyMessage = if (filter.excludedTags.isEmpty()) "没有匹配的作品" else "没有符合这些筛选条件的作品",
                skeleton = { ComicSkeleton() },
            ) { Comic(it) }
        }
    }
}
