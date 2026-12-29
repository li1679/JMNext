package com.par9uet.jm.ui.feature.search

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.par9uet.jm.data.repository.nativecore.searchInput
import com.par9uet.jm.data.repository.nativecore.SearchInput
import com.par9uet.jm.core.designsystem.liquid.LocalMotionPolicy
import com.par9uet.jm.core.designsystem.liquid.jellyPress
import com.par9uet.jm.core.designsystem.liquid.liquidGlass
import com.par9uet.jm.core.designsystem.liquid.particleBurst
import com.par9uet.jm.data.storage.LocalSettingManager
import com.par9uet.jm.domain.store.HistorySearchManager
import com.par9uet.jm.navigation.LocalMainNavController
import com.par9uet.jm.ui.component.ComicSearchHistoryTag
import com.par9uet.jm.ui.component.SearchExclusionEditor
import com.par9uet.jm.ui.feature.home.ComicViewModel
import com.par9uet.jm.ui.feature.home.CatalogRefreshEffect
import org.koin.compose.getKoin
import org.koin.compose.viewmodel.koinActivityViewModel

@Composable
fun ComicSearchScreen(
    initialSearchContent: String = "",
    initialExcludedTags: List<String> = emptyList(),
    comicViewModel: ComicViewModel = koinActivityViewModel(),
    historySearchManager: HistorySearchManager = getKoin().get(),
    localSettingManager: LocalSettingManager = getKoin().get(),
) {
    val nav = LocalMainNavController.current
    val focus = LocalFocusManager.current
    val requester = remember { FocusRequester() }
    val filter by comicViewModel.searchComicFilterState.collectAsStateWithLifecycle()
    val hot by comicViewModel.hotTags.collectAsStateWithLifecycle()
    val settings by localSettingManager.localSettingState.collectAsStateWithLifecycle()
    val fromRoute = initialSearchContent.isNotBlank() || initialExcludedTags.isNotEmpty()
    val content = if (fromRoute) initialSearchContent else filter.searchContent
    val hidden = if (fromRoute) initialExcludedTags else filter.excludedTags
    val seed = remember(content, hidden) { searchInput(content, hidden) }
    val field = key(seed.visible) { rememberTextFieldState(initialText = seed.visible) }
    var excluded by rememberSaveable(content, hidden) {
        mutableStateOf(seed.excludes)
    }
    var filtersOpen by rememberSaveable { mutableStateOf(false) }
    var showAll by rememberSaveable { mutableStateOf(false) }
    var clearPulse by remember { mutableIntStateOf(0) }
    val query = field.text.toString().trim()
    val words = key(query, showAll) {
        remember(historySearchManager, query, showAll) { historySearchManager.suggestions(query, showAll) }
            .collectAsStateWithLifecycle(initialValue = emptyList()).value
    }
    val matched = if (query.isNotEmpty()) words else emptyList()
    val history = if (query.isEmpty()) words else emptyList()
    // Ordinary words need no synchronous parser call while the IME is composing.
    val preview = remember(query, excluded) {
        if (query.any(Char::isDigit)) searchInput(query, excluded) else null
    }
    val direct = preview?.direct

    fun leave() {
        comicViewModel.clearSearchState()
        nav.popBackStack()
    }

    fun perform(syntax: SearchInput) {
        val visible = syntax.visible
        if (visible.isBlank()) return
        focus.clearFocus()
        historySearchManager.addItem(visible)
        nav.navigate("comicSearchResult/${Uri.encode(visible)}?excludedTags=${Uri.encode(syntax.encoded)}") {
            launchSingleTop = true
        }
    }

    fun openId(id: Int) {
        focus.clearFocus()
        historySearchManager.addItem("JM$id")
        nav.navigate("comicDetail/$id") { launchSingleTop = true }
    }

    fun submit(syntax: SearchInput) {
        syntax.direct?.let(::openId) ?: perform(syntax)
    }

    fun search(raw: String) = submit(searchInput(raw, excluded))

    CatalogRefreshEffect(comicViewModel::ensureHotTags)
    LaunchedEffect(field) { requester.requestFocus() }
    BackHandler(onBack = ::leave)
    Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 820.dp).fillMaxSize()) {
            SearchBar(field, requester, ::leave) { submit(preview ?: searchInput(query, excluded)) }
            LazyColumn(
                contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 4.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                direct?.let { id ->
                    item(key = "direct") {
                        Row(
                            Modifier.fillMaxWidth().clickable { openId(id) }.heightIn(min = 50.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("打开 JM$id", Modifier.weight(1f), color = MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.titleMedium)
                            Icon(Icons.AutoMirrored.Rounded.ArrowForward, "查看作品")
                        }
                    }
                }
                item(key = "filters") {
                    Column {
                        Row(
                            Modifier.fillMaxWidth().clickable { filtersOpen = !filtersOpen }.heightIn(min = 48.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(Icons.Rounded.FilterList, null, Modifier.size(21.dp), tint = MaterialTheme.colorScheme.primary)
                            Text(
                                if (excluded.isEmpty()) "排除标签" else "已排除 ${excluded.size} 项",
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                excluded.joinToString("、"), Modifier.weight(1f),
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Icon(if (filtersOpen) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
                        }
                        AnimatedVisibility(filtersOpen) {
                            SearchExclusionEditor(
                                excludedTags = excluded,
                                templates = settings.blockedTagTemplateList,
                                onAddTag = { excluded = searchInput("", excluded + it).excludes },
                                onRemoveTag = { tag -> excluded = excluded.filterNot { it.equals(tag, ignoreCase = true) } },
                                onClearTags = { excluded = emptyList() },
                                onApplyTemplate = { excluded = searchInput("", excluded + it.tagList).excludes },
                                onOpenTemplateSettings = { nav.navigate("blockedTags") },
                            )
                        }
                    }
                }
                if (matched.isNotEmpty()) {
                    item(key = "matches") {
                        Terms("匹配的历史", matched, ::search)
                    }
                }
                if (query.isEmpty()) {
                    item(key = "recent") {
                        androidx.compose.animation.AnimatedVisibility(
                            visible = history.isNotEmpty(), exit = fadeOut(tween(340)),
                        ) {
                            Terms(
                                title = "最近搜索", words = if (showAll) history else history.take(9), onSelect = ::search,
                                actions = {
                                    if (history.size > 9) {
                                        TextButton(onClick = { showAll = !showAll }) { Text(if (showAll) "收起" else "全部") }
                                    }
                                    IconButton(
                                        modifier = Modifier.particleBurst(clearPulse),
                                        enabled = history.isNotEmpty(),
                                        onClick = {
                                            clearPulse++
                                            historySearchManager.clear()
                                            showAll = false
                                        },
                                    ) { Icon(Icons.Rounded.DeleteSweep, "清空搜索历史") }
                                }
                            )
                        }
                    }
                    if (hot.isNotEmpty()) item(key = "popular") { Terms("热门搜索", hot, ::search) }
                }
                item(key = "extract") {
                    TextButton(onClick = { nav.navigate("extractCode") }) {
                        Text("提取编号")
                        Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.padding(start = 6.dp).size(18.dp))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Terms(
    title: String,
    words: List<String>,
    onSelect: (String) -> Unit,
    actions: @Composable () -> Unit = {},
) {
    Column(Modifier.fillMaxWidth().animateContentSize(tween(180))) {
        Row(Modifier.heightIn(min = 46.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            actions()
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            words.forEach { word -> ComicSearchHistoryTag(word) { onSelect(word) } }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchBar(
    field: TextFieldState,
    requester: FocusRequester,
    onBack: () -> Unit,
    onSubmit: () -> Unit,
) {
    val expressive = LocalMotionPolicy.current.expressive
    val entry = remember { Animatable(if (expressive) 0f else 1f) }
    LaunchedEffect(Unit) { if (expressive) entry.animateTo(1f, tween(220)) }
    Row(
        Modifier.fillMaxWidth().padding(start = 6.dp, end = 14.dp, top = 8.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack, modifier = Modifier.jellyPress()) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回")
        }
        Row(
            Modifier.weight(1f).graphicsLayer {
                val offset = 1f - entry.value
                translationY = offset * 40.dp.toPx()
                scaleX = 1f + offset * 0.04f
            }.liquidGlass(28.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextField(
                state = field,
                modifier = Modifier.weight(1f).focusRequester(requester),
                lineLimits = TextFieldLineLimits.SingleLine,
                placeholder = {
                    Text("作品、作者或编号", maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                onKeyboardAction = { onSubmit() },
            )
            if (field.text.isNotEmpty()) IconButton(onClick = { field.edit { replace(0, length, "") } }) {
                Icon(Icons.Rounded.Cancel, "清空输入", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = onSubmit, enabled = field.text.isNotBlank(), modifier = Modifier.jellyPress()) {
                Icon(Icons.Rounded.Search, "搜索", tint = MaterialTheme.colorScheme.primary)
            }
        }
    }
}
