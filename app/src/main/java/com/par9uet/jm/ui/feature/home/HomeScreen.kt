package com.par9uet.jm.ui.feature.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.EventAvailable
import androidx.compose.material.icons.rounded.Pin
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.par9uet.jm.core.designsystem.component.TabSkeleton
import com.par9uet.jm.core.designsystem.liquid.LocalMotionPolicy
import com.par9uet.jm.core.designsystem.liquid.jellyPress
import com.par9uet.jm.core.designsystem.liquid.liquidGlass
import com.par9uet.jm.core.model.HomeComicSwiperItem
import com.par9uet.jm.data.storage.LocalSettingManager
import com.par9uet.jm.data.repository.nativecore.NativeCore
import com.par9uet.jm.domain.store.UserManager
import com.par9uet.jm.navigation.LocalMainNavController
import com.par9uet.jm.ui.component.Comic
import com.par9uet.jm.ui.component.ComicSkeleton
import com.par9uet.jm.ui.component.LiquidChoices
import com.par9uet.jm.ui.component.adaptiveComicGridCells
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import org.koin.compose.getKoin
import org.koin.compose.viewmodel.koinActivityViewModel

@Composable
fun HomeScreen(
    comicViewModel: ComicViewModel = koinActivityViewModel(),
    userManager: UserManager = getKoin().get(),
    localSettingManager: LocalSettingManager = getKoin().get(),
) {
    val nav = LocalMainNavController.current
    // Capture this composition's revision: the old effect's finally must not
    // pause the next account after sourceRevision changes.
    val sourceVersion = NativeCore.sourceRevision.collectAsStateWithLifecycle().value
    val feed = comicViewModel.homeComicState.collectAsStateWithLifecycle()
    // Never show another session's rows while the local snapshot is being opened.
    val state = feed.value.takeIf { it.sourceVersion == sourceVersion }
        ?: ComicViewModel.HomeComicUIState(sourceVersion = sourceVersion)
    val isLogin by userManager.isLoginState.collectAsStateWithLifecycle()
    val localSetting by localSettingManager.localSettingState.collectAsStateWithLifecycle()
    val columns = remember(localSetting.homeGridColumns) { adaptiveComicGridCells(localSetting.homeGridColumns) }
    val expressive = LocalMotionPolicy.current.expressive
    val scope = rememberCoroutineScope()
    val sections = state.list
    val ids = remember(sections) { sections.map { it.id } }
    // A shelf patch normally changes only cards. Reuse the tab list so the entire
    // scrollable indicator and all of its gesture handlers can skip recomposition.
    val titles by remember(feed) {
        derivedStateOf(structuralEqualityPolicy()) { feed.value.list.map { it.title } }
    }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    val pager = rememberPagerState(
        initialPage = ids.indexOf(selectedId).coerceAtLeast(0),
        pageCount = { sections.size },
    )
    val gridStates = rememberSaveableStateHolder()
    var visibleId by remember(sourceVersion) { mutableStateOf<String?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(comicViewModel, lifecycle, sourceVersion) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (sourceVersion != NativeCore.sourceRevision.value) return@repeatOnLifecycle
            comicViewModel.ensureHomeComic(sourceVersion)
            try {
                // Open is disk-only. Don't race auto-login by starting a guest connection.
                userManager.awaitRestored()
                snapshotFlow { visibleId }.collect { id ->
                    if (id != null && sourceVersion == NativeCore.sourceRevision.value) {
                        comicViewModel.selectHomeSection(id)
                    }
                }
            } finally {
                comicViewModel.pauseHomeComic(sourceVersion)
            }
        }
    }
    // Arrival of a neighbouring shelf must not re-create a pager or discard the current grid.
    val firstReady = sections.firstOrNull { it.list.isNotEmpty() }?.id
    LaunchedEffect(ids, firstReady, sourceVersion) {
        if (ids.isEmpty()) return@LaunchedEffect
        val index = ids.indexOf(selectedId ?: firstReady).coerceAtLeast(0)
        if (!pager.isScrollInProgress && index != pager.currentPage) {
            // A gesture may cancel restoration, but must not cancel the page observer.
            launch { pager.scrollToPage(index) }.join()
        }
        snapshotFlow { if (pager.isScrollInProgress) null else pager.settledPage }.collect { page ->
            if (page == null) return@collect
            ids.getOrNull(page)?.let { id ->
                // Don't pin the placeholder if another shelf becomes readable first.
                if (firstReady != null || page != 0) selectedId = id
                visibleId = id
            }
        }
    }

    var headerOffset by rememberSaveable { mutableFloatStateOf(0f) }
    var headerHeight by remember { mutableIntStateOf(0) }
    var viewportHeight by remember { mutableIntStateOf(0) }
    var tabsHeight by remember { mutableIntStateOf(0) }
    OnTabScrollToTop("home") { headerOffset = 0f }
    val minimumContentHeight = with(LocalDensity.current) { 96.dp.roundToPx() }
    val scroll = remember(minimumContentHeight) {
        object : NestedScrollConnection {
            private fun consume(delta: Float): Offset {
                val limit = minOf(
                    headerHeight,
                    (viewportHeight - tabsHeight - minimumContentHeight).coerceAtLeast(0),
                ).toFloat()
                val previous = headerOffset.coerceIn(-limit, 0f)
                headerOffset = (previous + delta).coerceIn(-limit, 0f)
                return Offset(0f, headerOffset - previous)
            }

            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
                if (available.y < 0) consume(available.y) else Offset.Zero

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
                if (available.y > 0) consume(available.y) else Offset.Zero
        }
    }
    HomeLayout(
        modifier = Modifier.fillMaxSize().onSizeChanged { viewportHeight = it.height },
        headerOffset = { headerOffset },
        header = {
            HomeHeader(
                modifier = Modifier.onSizeChanged { headerHeight = it.height },
                onSearch = {
                    comicViewModel.clearSearchState()
                    nav.navigate("comicSearch") { launchSingleTop = true }
                },
                onRecommend = { nav.navigate("comicRecommend") },
                onDownload = { nav.navigate("download") },
                onSign = { nav.navigate(if (isLogin) "sign" else "login") },
                onExtract = { nav.navigate("extractCode") },
            )
        },
        tabs = {
            Box(Modifier.fillMaxWidth().onSizeChanged { tabsHeight = it.height }.padding(horizontal = 12.dp)) {
                if (sections.isEmpty() && state.isLoading) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) { repeat(4) { TabSkeleton(it) } }
                } else if (sections.isNotEmpty()) {
                    LiquidChoices(
                        labels = titles,
                        selectedIndex = pager.currentPage,
                        prominent = true,
                        onSelect = { index ->
                            if (index != pager.currentPage || pager.isScrollInProgress) {
                                scope.launch {
                                    if (expressive && abs(index - pager.currentPage) == 1) {
                                        pager.animateScrollToPage(index)
                                    } else pager.scrollToPage(index)
                                }
                            }
                        },
                    )
                }
            }
        }
    ) {
        PullToRefreshBox(
            modifier = Modifier.fillMaxSize(),
            isRefreshing = state.isLoading && sections.isNotEmpty(),
            onRefresh = comicViewModel::refreshHomeComic,
        ) {
            Box(Modifier.fillMaxSize().nestedScroll(scroll)) {
                if (sections.isEmpty()) {
                    ShelfGrid(columns, null, state.isLoading, state.errorMsg, true, comicViewModel::refreshHomeComic)
                } else HorizontalPager(state = pager, key = { ids[it] }) { index ->
                    val section = sections[index]
                    gridStates.SaveableStateProvider(section.id) {
                        Box(
                            Modifier.fillMaxSize().graphicsLayer {
                                if (expressive) {
                                    // Fold only the visible page surfaces around their shared edge.
                                    val delta = ((pager.currentPage - index) + pager.currentPageOffsetFraction)
                                        .coerceIn(-1f, 1f)
                                    transformOrigin = TransformOrigin(if (delta > 0) 1f else 0f, 0.5f)
                                    rotationY = -delta * 9f
                                    cameraDistance = 32f * density
                                    scaleY = 1f - abs(delta) * 0.026f
                                }
                            }
                        ) {
                            ShelfGrid(
                                columns, section,
                                loading = section.pending && section.list.isEmpty(),
                                error = section.errorMessage ?: state.errorMsg,
                                active = index == pager.currentPage,
                                retry = comicViewModel::refreshHomeComic,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeLayout(
    modifier: Modifier,
    headerOffset: () -> Float,
    header: @Composable () -> Unit,
    tabs: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    Layout(
        modifier = modifier.clipToBounds(),
        content = {
            Box { header() }
            Box { tabs() }
            Box { content() }
        },
    ) { measurables, constraints ->
        val loose = constraints.copy(minHeight = 0)
        val masthead = measurables[0].measure(loose)
        val choices = measurables[1].measure(loose)
        val expanded = minOf(masthead.height, (constraints.maxHeight - choices.height - 96.dp.roundToPx()).coerceAtLeast(0))
        val offset = headerOffset().roundToInt().coerceIn(-expanded, 0)
        val contentTop = expanded + offset + choices.height
        val height = (constraints.maxHeight - contentTop).coerceAtLeast(0)
        val grid = measurables[2].measure(constraints.copy(minHeight = height, maxHeight = height))
        layout(constraints.maxWidth, constraints.maxHeight) {
            masthead.placeRelative(0, expanded - masthead.height + offset)
            choices.placeRelative(0, expanded + offset)
            grid.placeRelative(0, contentTop)
        }
    }
}

@Composable
private fun ShelfGrid(
    columns: GridCells,
    section: HomeComicSwiperItem?,
    loading: Boolean,
    error: String?,
    active: Boolean,
    retry: () -> Unit,
) {
    val grid = rememberLazyGridState()
    val items = section?.list.orEmpty()
    OnTabScrollToTop("home", active) { grid.animateScrollToItem(0) }
    LazyVerticalGrid(
        modifier = Modifier.fillMaxSize(),
        columns = columns,
        state = grid,
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = LocalDockInset.current + 12.dp),
    ) {
        if (!error.isNullOrBlank()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(error, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                    Button(onClick = retry) { Text("重新加载") }
                }
            }
        }
        if (loading) {
            items(18, key = { "skeleton-$it" }, contentType = { "placeholder" }) { ComicSkeleton() }
        }
        items(items, key = { it.id }, contentType = { "cover" }) { Comic(it) }
        if (items.isEmpty() && !loading && error.isNullOrBlank()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 36.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("暂无作品", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(onClick = retry) { Text("刷新") }
                }
            }
        }
    }
}

@Composable
private fun HomeHeader(
    modifier: Modifier,
    onSearch: () -> Unit,
    onDownload: () -> Unit,
    onRecommend: () -> Unit,
    onExtract: () -> Unit,
    onSign: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val short = LocalConfiguration.current.screenHeightDp < 340
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "JMNext", Modifier.weight(1f).padding(start = 2.dp),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.ExtraBold, maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (short) IconButton(onClick = onSearch, modifier = Modifier.jellyPress()) {
                Icon(Icons.Rounded.Search, "搜索")
            }
            TextButton(onClick = onRecommend, modifier = Modifier.jellyPress()) {
                Icon(Icons.Rounded.AutoStories, null, Modifier.size(19.dp))
                Text("周刊", Modifier.padding(start = 5.dp))
            }
            IconButton(onClick = onDownload, modifier = Modifier.jellyPress()) {
                Icon(Icons.Rounded.Download, "下载中心")
            }
            IconButton(onClick = onSign, modifier = Modifier.jellyPress()) {
                Icon(Icons.Rounded.EventAvailable, "每日签到")
            }
            if (short) IconButton(onClick = onExtract, modifier = Modifier.jellyPress()) {
                Icon(Icons.Rounded.Pin, "提取编号")
            }
        }
        if (!short) Row(
            Modifier.align(Alignment.CenterHorizontally).padding(top = 9.dp).widthIn(max = 820.dp)
                .fillMaxWidth().liquidGlass(26.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier.weight(1f).jellyPress().clickable(onClick = onSearch)
                    .heightIn(min = 52.dp).padding(start = 17.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(Icons.Rounded.Search, null, tint = colors.primary)
                Text(
                    "搜索作品、作者或编号", color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium, maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onExtract, modifier = Modifier.padding(end = 4.dp).jellyPress()) {
                Icon(Icons.Rounded.Pin, "提取编号", tint = colors.onSurface)
            }
        }
    }
}
