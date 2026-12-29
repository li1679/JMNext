package com.par9uet.jm.ui.feature.detail

import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.par9uet.jm.core.designsystem.liquid.*
import com.par9uet.jm.core.model.Comic
import com.par9uet.jm.data.network.model.NetWorkResult
import com.par9uet.jm.data.repository.UserRepository
import com.par9uet.jm.domain.store.DownloadManager
import com.par9uet.jm.domain.store.ReadHistoryManager
import com.par9uet.jm.domain.store.UserManager
import com.par9uet.jm.navigation.LocalMainNavController
import com.par9uet.jm.ui.component.ChapterMultiSelectDialog
import com.par9uet.jm.ui.feature.user.UserViewModel
import kotlinx.coroutines.launch
import org.koin.compose.getKoin
import org.koin.compose.viewmodel.koinActivityViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ComicDetailScreen(
    id: Int,
    comicDetailViewModel: ComicDetailViewModel = koinActivityViewModel(),
    readHistoryManager: ReadHistoryManager = getKoin().get(),
    downloadManager: DownloadManager = getKoin().get(),
    userManager: UserManager = getKoin().get(),
) {
    val nav = LocalMainNavController.current
    val scope = rememberCoroutineScope()
    var opening by remember(id) { mutableStateOf(false) }
    val detail by comicDetailViewModel.comicDetailState.collectAsStateWithLifecycle()
    val pending by comicDetailViewModel.pending.collectAsStateWithLifecycle()
    val account by userManager.userState.collectAsStateWithLifecycle()
    val uid = account.data?.id ?: 0
    val visible = comicDetailViewModel.isShowing(id, uid)
    val comic = detail.data.takeIf { visible }
    val album = comic?.historyId ?: 0
    val chapterIds = remember(comic?.comicChapterList) { comic?.comicChapterList.orEmpty().map { it.id } }
    val reading by remember(album, chapterIds) { readHistoryManager.observeTarget(album, chapterIds) }
        .collectAsStateWithLifecycle(initialValue = null)
    val source = remember(id) { CoverLaunch.consume(id) }
    val cover = comic ?: remember(id) { Comic.create(id, "", emptyList()) }
    val currentId = reading?.takeIf { it.resumed }?.chapter
    val downloaded by remember(cover.id) { comicDetailViewModel.downloadedChapters(cover.id) }
        .collectAsStateWithLifecycle(initialValue = emptySet())
    // 部分缓存时仍保留作品的完整章节序列，避免下一话直接跳过未下载的章节。
    val complete = remember(comic, downloaded) {
        comic != null && comic.comicChapterList.all { it.id in downloaded }
    }
    var chooseChapters by remember(id) { mutableStateOf<Set<Int>?>(null) }
    var choosingFolder by remember(id, uid) { mutableStateOf(false) }
    var footerHeight by remember { mutableIntStateOf(0) }
    val barInset = with(LocalDensity.current) { footerHeight.toDp() }
    val favoriteKey = "collect:${cover.id}"
    val likeKey = "like:${cover.id}"
    val busy = favoriteKey in pending || likeKey in pending

    fun loginOr(action: () -> Unit) {
        if (uid == 0) nav.navigate("login") { launchSingleTop = true } else action()
    }
    fun search(tag: String) { nav.navigate("comicSearchResult/${Uri.encode(tag)}") }
    fun read(chapterId: Int) {
        nav.navigate(if (complete && chapterId in downloaded) "localComicRead/$chapterId" else "comicRead/$chapterId") {
            launchSingleTop = true
        }
    }
    fun chapters() {
        nav.navigate("comicChapter/${cover.id}?currentChapterId=${currentId ?: -1}") { launchSingleTop = true }
    }

    fun resume() {
        if (comic == null || opening) return
        opening = true
        val route = nav.currentBackStackEntry
        scope.launch {
            try {
                val target = readHistoryManager.target(album, chapterIds) ?: return@launch
                if (route !== nav.currentBackStackEntry || !comicDetailViewModel.isShowing(id, uid)) return@launch
                read(target.chapter)
            } finally {
                opening = false
            }
        }
    }

    LaunchedEffect(id, uid) { comicDetailViewModel.open(id) }
    DisposableEffect(nav, id) {
        val previous = nav.previousBackStackEntry
        val listener = NavController.OnDestinationChangedListener { controller, _, _ ->
            if (previous != null && controller.currentBackStackEntry === previous) CoverLaunch.leave(id)
        }
        nav.addOnDestinationChangedListener(listener)
        onDispose { nav.removeOnDestinationChangedListener(listener) }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                title = { Text("作品详情", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = { nav.popBackStack() }, modifier = Modifier.jellyPress()) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回")
                    }
                },
                actions = {
                    if (comic != null && (comic.comicChapterList.size > 1 || (comic.seriesId.toIntOrNull() ?: 0) > 0)) {
                        key(uid, comic.id) {
                            TrackingAction(comic.id, uid, comicDetailViewModel, "track:${comic.id}" in pending)
                        }
                    }
                }
            )
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            if (visible && comic == null && detail.isError) {
                ComicDetailErrorPage(detail.errorMsg) { comicDetailViewModel.getComicDetail(id) }
                return@Box
            }
            LiquidBackdrop(
                content = {
                    PullToRefreshBox(
                        isRefreshing = detail.isLoading && comic != null,
                        onRefresh = {
                            if (!busy && !detail.isLoading) comicDetailViewModel.getComicDetail(id)
                        },
                        modifier = Modifier.fillMaxSize()
                    ) {
                        BoxWithConstraints(Modifier.fillMaxSize()) {
                            val wide = maxWidth >= 700.dp
                            Row(Modifier.fillMaxSize()) {
                                if (wide) {
                                    Box(
                                        modifier = Modifier.weight(.4f).padding(start = 22.dp, top = 16.dp, bottom = barInset + 8.dp),
                                        contentAlignment = Alignment.TopCenter
                                    ) {
                                        DetailCover(
                                            cover, source, Modifier.widthIn(max = 320.dp).fillMaxWidth()
                                        )
                                    }
                                }
                                LazyColumn(
                                    modifier = if (wide) Modifier.weight(.6f) else Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                    contentPadding = PaddingValues(bottom = barInset + 22.dp)
                                ) {
                                    item(key = "cover:$id") {
                                        if (!wide) {
                                            ComicDetailHeader(cover, comic == null, source, ::search)
                                        } else if (comic != null) {
                                            Column(
                                                Modifier.fillMaxWidth().padding(20.dp),
                                                verticalArrangement = Arrangement.spacedBy(12.dp)
                                            ) { DetailInformation(comic, ::search) }
                                        }
                                    }
                                    if (comic != null && detail.isError) item {
                                        Text(
                                            detail.errorMsg ?: "刷新失败",
                                            modifier = Modifier.padding(horizontal = 16.dp),
                                            color = MaterialTheme.colorScheme.error
                                        )
                                    }
                                    item(key = "sections:$id") {
                                        if (comic == null) ComicDetailSkeleton()
                                        else ComicDetailSections(
                                            comic, currentId, downloaded, ::read, ::chapters,
                                            onComments = { nav.navigate("comment/${comic.id}") { launchSingleTop = true } }
                                        )
                                    }
                                }
                            }
                        }
                    }
                },
                overlay = {
                    if (comic != null) {
                        val target = currentId ?: comic.comicChapterList.firstOrNull()?.id ?: comic.id
                        Box(
                            modifier = Modifier.align(Alignment.BottomCenter).onSizeChanged { footerHeight = it.height }
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            DetailActions(
                                comic, currentId, complete && downloaded.contains(target),
                                canLike = !detail.isLoading && likeKey !in pending,
                                canCollect = !detail.isLoading && favoriteKey !in pending,
                                onLike = { loginOr { comicDetailViewModel.likeComic(comic.id) } },
                                onCollect = {
                                    loginOr {
                                        if (comic.isCollect) comicDetailViewModel.unCollect(comic.id)
                                        else choosingFolder = true
                                    }
                                },
                                onDownload = {
                                    if (comic.comicChapterList.isEmpty()) downloadManager.downloadComic(comic)
                                    else chooseChapters = comic.comicChapterList.map { it.id }.toSet() - downloaded
                                },
                                onRead = ::resume, onChapters = ::chapters
                            )
                        }
                    }
                }
            )
        }
    }
    if (comic != null) {
        chooseChapters?.let { selection ->
            ChapterMultiSelectDialog(
                title = "选择缓存章节", chapters = comic.comicChapterList,
                selectedChapterIds = selection, onSelectedChange = { chooseChapters = it },
                onDismiss = { chooseChapters = null },
                confirmText = "开始缓存",
                onConfirm = {
                    downloadManager.downloadChapters(comic, comic.comicChapterList.filter { it.id in selection })
                    chooseChapters = null
                }
            )
        }
        if (choosingFolder && uid > 0) {
            FolderPickerSheet(
                onSelect = { folder, title ->
                    choosingFolder = false
                    comicDetailViewModel.collectWithFolder(comic.id, folder, title)
                },
                close = { choosingFolder = false }
            )
        }
    }
}

@Composable
private fun TrackingAction(id: Int, uid: Int, model: ComicDetailViewModel, busy: Boolean) {
    val nav = LocalMainNavController.current
    val users = getKoin().get<UserRepository>()
    var tracked by remember { mutableStateOf<Boolean?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(id, attempt) {
        if (uid <= 0) return@LaunchedEffect
        failure = null
        when (val check = users.isTracked(uid, id)) {
            is NetWorkResult.Success -> tracked = check.data
            is NetWorkResult.Error -> failure = check.message
        }
    }
    FilledTonalButton(
        onClick = {
            when {
                uid == 0 -> nav.navigate("login") { launchSingleTop = true }
                failure != null -> attempt++
                tracked != null -> model.toggleTracking(id) { result ->
                    when (result) {
                        is NetWorkResult.Success -> tracked = result.data
                        is NetWorkResult.Error -> {
                            tracked = null
                            failure = result.message
                        }
                    }
                }
            }
        },
        modifier = Modifier.padding(end = 12.dp).jellyPress().lightSweep(busy),
        enabled = !busy && (uid == 0 || tracked != null || failure != null),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
    ) {
        val text = when {
            failure != null -> "重试追更状态"
            tracked == true -> "已追更"
            else -> "追更"
        }
        Icon(if (tracked == true) Icons.Rounded.Check else Icons.Rounded.Add, null, Modifier.size(17.dp))
        Spacer(Modifier.width(4.dp))
        Text(text)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FolderPickerSheet(
    onSelect: (String, String) -> Unit,
    close: () -> Unit,
    model: UserViewModel = koinActivityViewModel()
) {
    val folders by model.folderList.collectAsStateWithLifecycle()
    var create by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { model.ensureCollectMeta() }
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("收藏到", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClick = { create = true }) {
                    Icon(Icons.Rounded.CreateNewFolder, null, Modifier.size(19.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("新建")
                }
            }
            LazyColumn(Modifier.weight(1f, fill = false).fillMaxWidth(), contentPadding = PaddingValues(vertical = 14.dp)) {
                val choices = listOf("0" to "默认收藏") + folders.filterKeys { it != "0" }.toList()
                items(choices, key = { it.first }) { (fid, title) ->
                    ListItem(
                        modifier = Modifier.clickable { onSelect(fid, title) },
                        leadingContent = { Icon(if (fid == "0") Icons.Rounded.Bookmarks else Icons.Rounded.Folder, null) },
                        headlineContent = { Text(title) },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
                    )
                }
            }
        }
    }
    if (create) {
        AlertDialog(
            onDismissRequest = { create = false }, title = { Text("新建收藏夹") },
            text = { OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("收藏夹名称") }, singleLine = true) },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    model.createFolder(name.trim())
                    create = false
                    name = ""
                }) { Text("创建") }
            },
            dismissButton = { TextButton(onClick = { create = false }) { Text("取消") } }
        )
    }
}

@Composable
private fun DetailActions(
    comic: Comic,
    lastId: Int?,
    offline: Boolean,
    canLike: Boolean,
    canCollect: Boolean,
    onLike: () -> Unit,
    onCollect: () -> Unit,
    onDownload: () -> Unit,
    onRead: () -> Unit,
    onChapters: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var previous by remember(comic.id) { mutableStateOf(comic.isCollect) }
    var burst by remember(comic.id) { mutableIntStateOf(0) }
    LaunchedEffect(comic.isCollect) {
        if (previous && !comic.isCollect) burst++
        previous = comic.isCollect
    }
    val buttons: @Composable RowScope.() -> Unit = {
        IconButton(onClick = onLike, enabled = canLike, modifier = Modifier.jellyPress()) {
            Icon(
                if (comic.isLike) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                if (comic.isLike) "取消喜欢" else "喜欢",
                tint = if (comic.isLike) colors.error else colors.onSurface
            )
        }
        IconButton(onClick = onCollect, enabled = canCollect, modifier = Modifier.jellyPress().particleBurst(burst)) {
            Icon(
                if (comic.isCollect) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                if (comic.isCollect) "取消收藏" else "收藏",
                tint = if (comic.isCollect) colors.primary else colors.onSurface
            )
        }
        IconButton(onClick = onDownload, modifier = Modifier.jellyPress()) { Icon(Icons.Rounded.Download, "缓存") }
        if (comic.comicChapterList.isNotEmpty()) {
            IconButton(onClick = onChapters, modifier = Modifier.jellyPress()) { Icon(Icons.AutoMirrored.Rounded.List, "全部章节") }
        }
    }
    val readButton: @Composable (Modifier) -> Unit = { buttonModifier ->
        Button(
            onClick = onRead, modifier = buttonModifier.heightIn(min = 50.dp).jellyPress(),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(if (lastId == null) "开始阅读" else "继续阅读", style = MaterialTheme.typography.titleSmall)
                val index = if (lastId == null) -1 else comic.comicChapterList.indexOfFirst { it.id == lastId }
                val position = when {
                    index >= 0 && comic.comicChapterList.size > 1 -> "第 ${comic.comicChapterList[index].sortOrder?.takeIf { it > 0 } ?: index + 1} 话"
                    offline -> "已缓存"
                    else -> null
                }
                if (position != null) Text(position, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
    BoxWithConstraints(Modifier.widthIn(max = 560.dp).fillMaxWidth().liquidGlass(32.dp).padding(8.dp)) {
        if (maxWidth < 308.dp || LocalDensity.current.fontScale > 1.3f) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, content = buttons)
                readButton(Modifier.fillMaxWidth())
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                buttons()
                Spacer(Modifier.width(4.dp))
                readButton(Modifier.weight(1f))
            }
        }
    }
}
