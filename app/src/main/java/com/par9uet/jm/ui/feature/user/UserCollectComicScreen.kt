package com.par9uet.jm.ui.feature.user

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.compose.collectAsLazyPagingItems
import com.par9uet.jm.core.designsystem.component.SelectDialog
import com.par9uet.jm.core.designsystem.component.SelectOption
import com.par9uet.jm.core.designsystem.liquid.*
import com.par9uet.jm.core.model.CollectComicOrderFilter
import com.par9uet.jm.data.storage.LocalSettingManager
import com.par9uet.jm.domain.store.UserManager
import com.par9uet.jm.navigation.LocalMainNavController
import com.par9uet.jm.ui.component.Comic
import com.par9uet.jm.ui.component.CommonScaffold
import com.par9uet.jm.ui.component.PullRefreshAndLoadMoreGrid
import com.par9uet.jm.ui.component.adaptiveComicGridCells
import com.par9uet.jm.ui.feature.home.OnTabScrollToTop
import org.koin.compose.getKoin
import org.koin.compose.viewmodel.koinActivityViewModel

private enum class Sheet { Order, Filter, Manage, Create, Rename, Delete, Move, Uncollect }

@Composable
fun UserCollectComicScreen(
    userViewModel: UserViewModel = koinActivityViewModel(),
    useScaffold: Boolean = true,
    localSettingManager: LocalSettingManager = getKoin().get(),
) {
    val account by getKoin().get<UserManager>().userState.collectAsStateWithLifecycle()
    if ((account.data?.id ?: 0) <= 0) {
        val nav = LocalMainNavController.current
        val signedOut: @Composable () -> Unit = {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (account.isLoading) CircularProgressIndicator()
                else Button(
                    onClick = { nav.navigate("login") { launchSingleTop = true } },
                    modifier = Modifier.jellyPress()
                ) { Text("登录后查看收藏") }
            }
        }
        if (useScaffold) CommonScaffold("我的收藏", content = signedOut) else signedOut()
        return
    }
    val pages = userViewModel.collectComicPager.collectAsLazyPagingItems()
    val grid = rememberLazyGridState()
    val filter by userViewModel.collectComicFilter.collectAsStateWithLifecycle()
    val order by userViewModel.collectOrder.collectAsStateWithLifecycle()
    val current by userViewModel.selectedFolderId.collectAsStateWithLifecycle()
    val rawFolders by userViewModel.folderList.collectAsStateWithLifecycle()
    val editing by userViewModel.collectEditState.collectAsStateWithLifecycle()
    val local by localSettingManager.localSettingState.collectAsStateWithLifecycle()
    val focus = LocalFocusManager.current
    var sheet by remember { mutableStateOf<Sheet?>(null) }
    var folderKey by remember { mutableStateOf("") }
    var folderName by remember { mutableStateOf("") }
    val folders = remember(rawFolders) {
        linkedMapOf("0" to "全部").apply { putAll(rawFolders) }
    }
    val selected = if (editing.editing) {
        remember(pages.itemSnapshotList, editing.selectedComicIds) {
            pages.itemSnapshotList.items.filter { it.id in editing.selectedComicIds }
        }
    } else emptyList()
    fun close() { sheet = null }
    fun open(dialog: Sheet) {
        focus.clearFocus()
        if (dialog == Sheet.Filter) userViewModel.refreshCollectTagCounts()
        sheet = dialog
    }
    fun changeFolder(id: String) {
        val target = id.toIntOrNull() ?: return
        if (current != target) {
            userViewModel.clearCollectSelection()
            userViewModel.changeFolder(target)
        }
        close()
    }

    OnTabScrollToTop("collect", enabled = !useScaffold) { grid.animateScrollToItem(0) }
    BackHandler(enabled = editing.editing) { userViewModel.clearCollectSelection() }
    DisposableEffect(userViewModel) { onDispose { userViewModel.clearCollectSelection() } }
    LaunchedEffect(Unit) { userViewModel.ensureCollectMeta() }
    // 不要在返回收藏页时重置滚动位置。
    var previous by remember { mutableStateOf(Triple(current, order, filter)) }
    LaunchedEffect(current, order, filter) {
        val now = Triple(current, order, filter)
        if (now != previous) {
            previous = now
            grid.scrollToItem(0)
        }
    }

    val body: @Composable () -> Unit = {
        PullRefreshAndLoadMoreGrid(
            modifier = Modifier.fillMaxSize(), state = grid,
            header = {
                CollectionHeader(
                    filter = filter, queryChanged = userViewModel::updateCollectSearchText,
                    order = order, folders = folders, current = current, changeFolder = ::changeFolder,
                    onOpen = ::open, enabled = !editing.editing
                )
            },
            lazyPagingItems = pages, key = { it.id },
            columns = adaptiveComicGridCells(local.collectGridColumns),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.Top),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(14.dp),
            enablePullRefresh = !editing.editing,
            onRefresh = userViewModel::refreshCollection,
            emptyMessage = if (filter.searchText.isNotEmpty() || filter.selectedTags.isNotEmpty() || filter.selectedAuthors.isNotEmpty())
                "没有符合条件的收藏" else "这个收藏夹还是空的",
            skeleton = { com.par9uet.jm.ui.component.ComicSkeleton(Modifier.fillMaxWidth()) }
        ) { comic ->
            Comic(
                comic = comic,
                editing = editing.editing,
                selected = comic.id in editing.selectedComicIds,
                onLongClick = {
                    if (editing.editing) userViewModel.toggleCollectSelected(comic.id)
                    else userViewModel.enterCollectEdit(comic.id)
                },
                onToggleSelected = { userViewModel.toggleCollectSelected(comic.id) },
                onBeforeOpenDetail = userViewModel::clearCollectSelection
            )
        }
    }
    val editBar: @Composable () -> Unit = {
        if (editing.editing) {
            CollectEditBottomAppBar(
                selectedCount = selected.size,
                onClose = userViewModel::clearCollectSelection,
                onCache = { userViewModel.cacheCollectedComics(selected) },
                onDelete = { open(Sheet.Uncollect) },
                onMove = { open(Sheet.Move) }
            )
        }
    }
    if (useScaffold) {
        CommonScaffold(
            title = "我的收藏",
            onNavigateBack = if (editing.editing) userViewModel::clearCollectSelection else null,
            bottomBar = editBar, content = body
        )
    } else {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) { body() }
            editBar()
        }
    }

    when (sheet) {
        null -> Unit
        Sheet.Order -> SelectDialog(
            title = "收藏排序", value = order.value,
            selectOptionList = CollectComicOrderFilter.entries.map { SelectOption(it.label, it.value) },
            onSelect = { key ->
                userViewModel.changeOrder(CollectComicOrderFilter.entries.first { it.value == key })
                close()
            },
            onDismissRequest = ::close
        )
        Sheet.Filter -> {
            val tags by userViewModel.collectTagCounts.collectAsStateWithLifecycle()
            val authors by userViewModel.collectAuthorCounts.collectAsStateWithLifecycle()
            val loading by userViewModel.collectStatsLoading.collectAsStateWithLifecycle()
            FilterDialog(
                filter, tags, authors, loading, ::close
            ) { selection ->
                userViewModel.applyCollectionFilter(selection)
                close()
            }
        }
        Sheet.Manage -> ManageFolders(
            folders, current, ::changeFolder, ::close, onCreate = { open(Sheet.Create) },
            onAction = { key, label, choice ->
                folderKey = key
                folderName = label
                open(choice)
            }
        )
        Sheet.Create, Sheet.Rename -> {
            val rename = sheet == Sheet.Rename
            var name by remember(rename) { mutableStateOf(if (rename) folderName else "") }
            val valid = name.isNotBlank() && (!rename || name.trim() != folderName)
            AlertDialog(
                onDismissRequest = ::close, title = { Text(if (rename) "重命名收藏夹" else "新建收藏夹") },
                text = {
                    OutlinedTextField(
                        name, onValueChange = { name = it }, singleLine = true,
                        label = { Text("收藏夹名称") }, shape = MaterialTheme.shapes.medium
                    )
                },
                confirmButton = {
                    TextButton(enabled = valid, onClick = {
                        if (rename) userViewModel.renameFolder(folderKey, name.trim())
                        else userViewModel.createFolder(name.trim())
                        close()
                    }) { Text(if (rename) "保存" else "创建") }
                },
                dismissButton = { TextButton(onClick = ::close) { Text("取消") } }
            )
        }
        Sheet.Delete -> AlertDialog(
            onDismissRequest = ::close,
            title = { Text("删除「$folderName」？") },
            text = { Text("只能删除空收藏夹。") },
            confirmButton = {
                TextButton(onClick = { userViewModel.deleteFolder(folderKey); close() }) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = ::close) { Text("取消") } }
        )
        Sheet.Uncollect -> AlertDialog(
            onDismissRequest = ::close,
            title = { Text("取消收藏 ${selected.size} 部作品？") },
            confirmButton = {
                TextButton(enabled = selected.isNotEmpty(), onClick = {
                    userViewModel.deleteCollectedComics(selected)
                    close()
                }) { Text("取消收藏", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = ::close) { Text("保留") } }
        )
        Sheet.Move -> MoveFolderSheet(
            folders, current, onMove = { folder ->
                userViewModel.moveCollectedToFolder(selected, folder)
                close()
            }, onDismiss = ::close
        )
    }
}

@Composable
private fun CollectionHeader(
    filter: CollectComicLocalFilter,
    queryChanged: (String) -> Unit,
    order: CollectComicOrderFilter,
    folders: Map<String, String>,
    current: Int,
    changeFolder: (String) -> Unit,
    onOpen: (Sheet) -> Unit,
    enabled: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    val count = filter.selectedTags.size + filter.selectedAuthors.size
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = filter.searchText, onValueChange = queryChanged, enabled = enabled,
                modifier = Modifier.weight(1f).liquidGlass(24.dp), singleLine = true,
                placeholder = { Text("搜索作品、作者、标签", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingIcon = { Icon(Icons.Rounded.Search, null) },
                trailingIcon = {
                    if (filter.searchText.isNotEmpty()) IconButton(onClick = { queryChanged("") }, enabled = enabled) {
                        Icon(Icons.Rounded.Close, "清除关键词")
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                shape = RoundedCornerShape(24.dp),
                colors = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = Color.Transparent)
            )
            IconButton(onClick = { onOpen(Sheet.Filter) }, enabled = enabled, modifier = Modifier.size(50.dp).jellyPress().liquidGlass(25.dp)) {
                BadgedBox(badge = { if (count > 0) Badge { Text(count.toString()) } }) {
                    Icon(Icons.Rounded.FilterList, "筛选收藏", tint = if (count > 0) colors.primary else colors.onSurfaceVariant)
                }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { onOpen(Sheet.Order) }, enabled = enabled, modifier = Modifier.jellyPress()) {
                Icon(Icons.AutoMirrored.Rounded.Sort, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(order.label)
            }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { onOpen(Sheet.Manage) }, enabled = enabled) { Text("管理收藏夹") }
            IconButton(onClick = { onOpen(Sheet.Create) }, enabled = enabled, modifier = Modifier.jellyPress()) {
                Icon(Icons.Rounded.Add, "新建收藏夹")
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            folders.forEach { (id, label) ->
                key(id) {
                    val active = id.toIntOrNull() == current
                    val tint by animateColorAsState(if (active) colors.primary else colors.surface, label = "folder")
                    Surface(
                        onClick = { changeFolder(id) }, enabled = enabled,
                        shape = RoundedCornerShape(14.dp), color = tint,
                        contentColor = if (active) colors.onPrimary else colors.onSurface,
                        modifier = Modifier.widthIn(max = 210.dp).heightIn(min = 48.dp)
                            .semantics { selected = active }.jellyPress().then(if (active) Modifier.cardStack() else Modifier)
                    ) {
                        Row(
                            Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(if (id == "0") Icons.Rounded.Bookmarks else Icons.Rounded.Folder, null, Modifier.size(18.dp))
                            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ManageFolders(
    folders: Map<String, String>, current: Int, select: (String) -> Unit, close: () -> Unit,
    onCreate: () -> Unit, onAction: (String, String, Sheet) -> Unit,
) {
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("管理收藏夹", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false)) {
                items(folders.entries.toList(), key = { it.key }) { (id, name) ->
                    ListItem(
                        modifier = Modifier.clickable { select(id) },
                        leadingContent = {
                            Icon(if (id.toIntOrNull() == current) Icons.Rounded.Check else Icons.Rounded.Folder,
                                null, tint = MaterialTheme.colorScheme.primary)
                        },
                        headlineContent = { Text(name) },
                        trailingContent = {
                            if (id != "0") Row {
                                IconButton(onClick = { onAction(id, name, Sheet.Rename) }) {
                                    Icon(Icons.Rounded.Edit, "重命名 $name")
                                }
                                IconButton(onClick = { onAction(id, name, Sheet.Delete) }) {
                                    Icon(Icons.Rounded.Delete, "删除 $name", tint = MaterialTheme.colorScheme.error)
                                }
                            }
                        },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
                    )
                }
            }
            Button(onClick = onCreate, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp).jellyPress()) {
                Icon(Icons.Rounded.Add, null, Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("新建收藏夹")
            }
        }
    }
}

