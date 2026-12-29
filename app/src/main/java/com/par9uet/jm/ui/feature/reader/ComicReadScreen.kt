package com.par9uet.jm.ui.feature.reader

import android.app.Activity
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Message
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ZoomOutMap
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.par9uet.jm.core.designsystem.liquid.LiquidBackdrop
import com.par9uet.jm.core.designsystem.liquid.LocalMotionPolicy
import com.par9uet.jm.core.designsystem.liquid.jellyPress
import com.par9uet.jm.core.designsystem.liquid.lightSweep
import com.par9uet.jm.core.designsystem.liquid.liquidGlass
import com.par9uet.jm.core.designsystem.liquid.overlayHitShield
import com.par9uet.jm.core.designsystem.liquid.particleBurst
import com.par9uet.jm.core.model.Comic
import com.par9uet.jm.core.model.ComicChapter
import com.par9uet.jm.data.storage.LocalSettingManager
import com.par9uet.jm.data.repository.nativecore.Recovery
import com.par9uet.jm.core.common.ToastManager
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import com.par9uet.jm.domain.image.ImageResultState
import com.par9uet.jm.domain.store.DownloadManager
import com.par9uet.jm.domain.store.ReadHistoryManager
import com.par9uet.jm.domain.store.UserManager
import com.par9uet.jm.navigation.LocalMainNavController
import com.par9uet.jm.ui.component.ChapterMultiSelectDialog
import com.par9uet.jm.ui.component.InfoHint
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.getKoin

@Composable
fun ComicReadScreen(
    comicId: Int,
    localOnly: Boolean = false,
    comicReadViewModel: ComicReadViewModel = koinViewModel(),
    localSettingManager: LocalSettingManager = getKoin().get(),
    readHistoryManager: ReadHistoryManager = getKoin().get(),
    downloadManager: DownloadManager = getKoin().get(),
    userManager: UserManager = getKoin().get(),
    toast: ToastManager = getKoin().get(),
) {
    val model = comicReadViewModel
    val context = LocalContext.current
    val nav = LocalMainNavController.current
    val localSetting by localSettingManager.localSettingState.collectAsStateWithLifecycle()
    val loggedIn by userManager.isLoginState.collectAsStateWithLifecycle()
    val imageState by model.comicPicState.collectAsStateWithLifecycle()
    val detail by model.comicDetailState.collectAsStateWithLifecycle()
    val localChapters by model.localChapterList.collectAsStateWithLifecycle()

    var activeId by rememberSaveable(comicId) { mutableIntStateOf(comicId) }
    var attempt by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    var reconnecting by remember { mutableStateOf(false) }
    var jump by remember { mutableStateOf<Int?>(null) }
    var panel by remember { mutableStateOf<ReadPanel?>(null) }
    var selected by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var previousFrame by remember { mutableStateOf<ImageBitmap?>(null) }
    val zoom = rememberReaderZoomState()
    val index by model.currentIndexState
    val ready = model.loadedComicId.intValue == activeId
    val pages = imageState.data.orEmpty()
    val loading = imageState.isLoading || (!ready && !imageState.isError)
    val comic = detail.data
    val chapters = if (localOnly) localChapters else comic?.comicChapterList.orEmpty()
    val chapterIndex = remember(chapters, activeId) { chapters.indexOfFirst { it.id == activeId } }
    val currentChapter = chapters.getOrNull(chapterIndex)
    val previous = chapters.getOrNull(chapterIndex - 1)
    val next = if (chapterIndex >= 0) chapters.getOrNull(chapterIndex + 1) else null
    val showTip = ready && when (localSetting.readMode) {
        "scroll" -> localSetting.showComicScrollReadTip
        else -> localSetting.showComicPageReadTip
    }
    val controls = model.isShowToolBar.value && ready && !showTip
    val motion = LocalMotionPolicy.current.expressive

    fun changeChapter(chapter: ComicChapter?) {
        if (chapter == null || chapter.id == activeId) return
        // Keep one reference, not a copy of the old viewport or its touch tree.
        previousFrame = (pages.getOrNull(index)?.imageResultState as? ImageResultState.Success)?.decodeImageBitmap
        zoom.reset()
        jump = null
        model.hideToolBar()
        activeId = chapter.id
    }

    fun recover(page: Int?) {
        val action = if (page == null) model.chapterRecovery else
            (pages.getOrNull(page)?.imageResultState as? ImageResultState.Failure)?.recovery ?: return
        when (action) {
            Recovery.LOGIN -> nav.navigate("login") { launchSingleTop = true }
            Recovery.RELOAD -> attempt++
            Recovery.RETRY -> if (page == null) attempt++ else model.retryPage(page)
            Recovery.ROUTE -> {
                if (reconnecting) return
                reconnecting = true
                val chapter = activeId
                scope.launch {
                    try {
                        userManager.reconnect()
                        if (activeId == chapter) attempt++
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        toast.showAsync(e.message ?: "切换线路失败")
                    } finally {
                        reconnecting = false
                    }
                }
            }
        }
    }

    LaunchedEffect(activeId, localOnly, attempt) {
        model.loadChapter(activeId, localOnly, context.applicationContext) { zoom.reset() }
    }
    if (previousFrame != null) {
        val current = if (ready) pages.getOrNull(index)?.imageResultState else null
        LaunchedEffect(current, imageState.isError) {
            if (imageState.isError || (current != null && current !is ImageResultState.Loading)) {
                previousFrame = null
            }
        }
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, model) {
        val app = context.applicationContext
        val memory = object : ComponentCallbacks2 {
            override fun onConfigurationChanged(newConfig: Configuration) = Unit
            @Deprecated("Legacy Android memory callback")
            override fun onLowMemory() = model.trimReader()
            override fun onTrimMemory(level: Int) {
                if (level != ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) model.trimReader()
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> model.readerActive(true)
                Lifecycle.Event.ON_STOP -> {
                    previousFrame = null
                    model.readerActive(false)
                }
                else -> Unit
            }
        }
        app.registerComponentCallbacks(memory)
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            app.unregisterComponentCallbacks(memory)
        }
    }
    DisposableEffect(model) { onDispose { model.leaveReader() } }
    ReaderSystemBars(controls || imageState.isError)
    BackHandler(enabled = zoom.isZoomed || controls) {
        if (zoom.isZoomed) zoom.reset() else model.hideToolBar()
    }

    LiquidBackdrop(
        content = {
            Box(
                Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
                contentAlignment = Alignment.Center
            ) {
                when {
                    loading -> if (previousFrame == null) CircularProgressIndicator(strokeWidth = 2.dp)
                    !ready || pages.isEmpty() -> ReaderError(
                        imageState.errorMsg.orEmpty().ifBlank { "暂无可阅读图片" },
                        recovery = model.chapterRecovery,
                        onRetry = { recover(null) },
                        onExit = { nav.popBackStack() }
                    )
                    else -> key(activeId, attempt, localSetting.readMode) {
                        if (localSetting.readMode == "scroll") {
                            ComicScrollRead(
                                pages, model, jump, { jump = null }, zoom,
                                tapSides = localSetting.readTapMode == "side",
                                recover = { recover(it) },
                            )
                        } else {
                            ComicPageRead(
                                pages, model, jump, { jump = null }, zoom,
                                tapOnly = localSetting.readMode == "tap",
                                recover = { recover(it) },
                            )
                        }
                    }
                }
                previousFrame?.let { bitmap ->
                    Image(
                        bitmap, contentDescription = null, contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize().overlayHitShield().background(MaterialTheme.colorScheme.background),
                        alpha = 0.64f
                    )
                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(28.dp))
                }
            }
        },
        overlay = {
            AnimatedVisibility(
                visible = controls,
                modifier = Modifier.align(Alignment.TopCenter)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                enter = if (motion) slideInVertically(tween(210)) { -it / 2 } + fadeIn(tween(135)) else EnterTransition.None,
                exit = if (motion) slideOutVertically(tween(145)) { -it / 2 } + fadeOut(tween(100)) else ExitTransition.None,
            ) {
                ReaderHeader(
                    title = currentChapter?.name?.takeIf { it.isNotBlank() }
                        ?: comic?.name?.takeIf { it.isNotBlank() }
                        ?: if (localOnly) "本地阅读" else "阅读",
                    comic = comic,
                    localOnly = localOnly,
                    enabled = controls,
                    zoomed = zoom.isZoomed,
                    busy = model.changingFavorite.value,
                    onResetZoom = zoom::reset,
                    onExit = { nav.popBackStack() },
                    onFavorite = {
                        if (!loggedIn) nav.navigate("login")
                        else comic?.let { model.updateCollectState(it.id, !it.isCollect) }
                    },
                    onCache = {
                        comic?.let { item ->
                            if (item.comicChapterList.isEmpty()) downloadManager.downloadComic(item)
                            else {
                                selected = item.comicChapterList.map { it.id }.toSet()
                                panel = ReadPanel.Cache
                            }
                        }
                    },
                    onComment = {
                        if (!loggedIn) nav.navigate("login")
                        else nav.navigate("comment/" + (comic?.id ?: activeId))
                    }
                )
            }
            AnimatedVisibility(
                visible = controls,
                modifier = Modifier.align(Alignment.BottomCenter).displayCutoutPadding()
                    .navigationBarsPadding().padding(horizontal = 12.dp, vertical = 10.dp),
                enter = if (motion) slideInVertically(tween(210)) { it / 2 } + fadeIn(tween(135)) else EnterTransition.None,
                exit = if (motion) slideOutVertically(tween(145)) { it / 2 } + fadeOut(tween(100)) else ExitTransition.None,
            ) {
                ToolsBar(
                    currentIndex = index, pageCount = pages.size,
                    previousChapterEnabled = previous != null, nextChapterEnabled = next != null,
                    chaptersAvailable = chapters.isNotEmpty(), active = controls,
                    onPreviousChapter = { changeChapter(previous) },
                    onNextChapter = { changeChapter(next) },
                    onSelectChapter = { panel = ReadPanel.Chapter },
                    onMode = { panel = ReadPanel.Mode },
                    onPageSelected = { target -> zoom.reset(); jump = target }
                )
            }
            if (showTip) {
                Tip(
                    vertical = localSetting.readMode == "scroll" && localSetting.readTapMode != "side",
                    onDismiss = {
                        if (localSetting.readMode == "scroll") localSettingManager.closeShowComicScrollReadTip()
                        else localSettingManager.closeShowComicPageReadTip()
                    }
                )
            }
        }
    )

    when (panel) {
        ReadPanel.Cache -> if (comic != null) {
            ChapterMultiSelectDialog(
                title = "缓存章节", chapters = comic.comicChapterList,
                selectedChapterIds = selected, onSelectedChange = { selected = it },
                onDismiss = { panel = null }, confirmText = "下载 " + selected.size + " 章",
                onConfirm = {
                    downloadManager.downloadChapters(comic, comic.comicChapterList.filter { it.id in selected })
                    panel = null
                    selected = emptySet()
                }
            )
        }
        ReadPanel.Chapter -> {
            val groupId = model.readHistoryComicId.intValue
            val downloaded by remember(model, groupId) { model.downloadedChapters(groupId) }
                .collectAsStateWithLifecycle(initialValue = emptySet())
            val history by remember(groupId) { readHistoryManager.observeAlbum(groupId, opened = true) }
                .collectAsStateWithLifecycle(initialValue = null)
            val read = remember(history) { history?.readChapterIds.orEmpty().toSet() }
            ChapterSheet(chapters, chapterIndex, read, downloaded, onDismiss = { panel = null }) {
                panel = null
                changeChapter(it)
            }
        }
        ReadPanel.Mode -> ModeSheet(localSetting.readMode, localSetting.readTapMode,
            onMode = { mode ->
                zoom.reset()
                jump = null
                localSettingManager.updateReadMode(mode)
            },
            onTapMode = localSettingManager::updateReadTapMode,
            onDismiss = { panel = null })
        null -> Unit
    }
}

private enum class ReadPanel { Cache, Chapter, Mode }

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

@Composable
private fun ReaderSystemBars(visible: Boolean) {
    val view = LocalView.current
    val context = LocalContext.current
    val controller = remember(view, context) {
        context.activity()?.window?.let { WindowInsetsControllerCompat(it, view) }
    }
    DisposableEffect(controller) {
        val behavior = controller?.systemBarsBehavior
        controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        onDispose {
            controller?.show(WindowInsetsCompat.Type.systemBars())
            if (behavior != null) controller.systemBarsBehavior = behavior
        }
    }
    LaunchedEffect(controller, visible) {
        if (visible) controller?.show(WindowInsetsCompat.Type.systemBars())
        else controller?.hide(WindowInsetsCompat.Type.systemBars())
    }
}

@Composable
private fun ReaderHeader(
    title: String,
    comic: Comic?,
    localOnly: Boolean,
    enabled: Boolean,
    zoomed: Boolean,
    busy: Boolean,
    onResetZoom: () -> Unit,
    onExit: () -> Unit,
    onFavorite: () -> Unit,
    onCache: () -> Unit,
    onComment: () -> Unit
) {
    Row(
        Modifier.widthIn(max = 640.dp).fillMaxWidth().liquidGlass(26.dp).overlayHitShield().padding(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onExit, enabled = enabled, modifier = Modifier.jellyPress()) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, "退出阅读")
        }
        Text(
            title, modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
            style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis
        )
        if (zoomed) {
            IconButton(onClick = onResetZoom, enabled = enabled, modifier = Modifier.jellyPress()) {
                Icon(Icons.Rounded.ZoomOutMap, "还原画面")
            }
        }
        if (!localOnly) {
            IconButton(
                onClick = onFavorite, enabled = enabled && !busy && comic != null,
                modifier = Modifier.particleBurst(if (comic?.isCollect == true) 1 else 0)
                    .jellyPress().lightSweep(busy)
            ) {
                Icon(
                    if (comic?.isCollect == true) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                    if (comic?.isCollect == true) "取消收藏" else "收藏",
                    tint = if (comic?.isCollect == true) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurface
                )
            }
            IconButton(onClick = onCache, enabled = enabled && comic != null, modifier = Modifier.jellyPress()) {
                Icon(Icons.Default.Download, "下载章节")
            }
            IconButton(onClick = onComment, enabled = enabled && comic != null, modifier = Modifier.jellyPress()) {
                Icon(Icons.AutoMirrored.Outlined.Message, "查看评论")
            }
        }
    }
}

@Composable
private fun ReaderError(message: String, recovery: Recovery, onRetry: () -> Unit, onExit: () -> Unit) {
    Column(
        Modifier.padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(message, style = MaterialTheme.typography.bodyLarge)
        Button(onClick = onRetry, modifier = Modifier.jellyPress()) { Text(recovery.label) }
        TextButton(onClick = onExit) { Text("退出阅读") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChapterSheet(
    chapters: List<ComicChapter>,
    current: Int,
    read: Set<Int>,
    downloaded: Set<Int>,
    onDismiss: () -> Unit,
    onSelect: (ComicChapter) -> Unit,
) {
    val state = rememberLazyListState(initialFirstVisibleItemIndex = (current - 1).coerceAtLeast(0))
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Text(
            "目录 · " + chapters.size + " 章", modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold
        )
        LazyColumn(
            state = state,
            modifier = Modifier.fillMaxHeight(0.72f).navigationBarsPadding().padding(horizontal = 12.dp)
        ) {
            itemsIndexed(chapters, key = { _, item -> item.id }) { index, chapter ->
                val selected = index == current
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .background(if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow)
                        .clickable { onSelect(chapter) }
                        .heightIn(min = 54.dp).padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        chapter.name.ifBlank { "第 " + (index + 1) + " 章" },
                        modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                    )
                    if (chapter.id in downloaded) Icon(Icons.Default.Download, "已下载", Modifier.size(18.dp))
                    if (selected || chapter.id in read) Text(
                        if (selected) "正在阅读" else "已读", style = MaterialTheme.typography.labelMedium,
                        color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModeSheet(
    current: String,
    tapMode: String,
    onMode: (String) -> Unit,
    onTapMode: (String) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).selectableGroup()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("阅读模式", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                InfoHint("轻点中央显示工具栏，双击或双指缩放。放大后可拖动画面。")
            }
            listOf("scroll" to "卷轴", "page" to "左右翻页", "tap" to "点击翻页").forEach { (id, title) ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp)
                        .selectable(selected = id == current, role = Role.RadioButton, onClick = { onMode(id) }),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    RadioButton(selected = id == current, onClick = null)
                }
            }
            if (current == "scroll") {
                Text(
                    "点击翻页区域", modifier = Modifier.padding(top = 12.dp),
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(Modifier.fillMaxWidth().selectableGroup()) {
                    listOf("default" to "上下", "side" to "左右").forEach { (id, title) ->
                        Row(
                            Modifier.weight(1f).heightIn(min = 52.dp)
                                .selectable(selected = id == tapMode, role = Role.RadioButton, onClick = { onTapMode(id) }),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            RadioButton(selected = id == tapMode, onClick = null)
                            Text(title)
                        }
                    }
                }
            }
            Button(onClick = onDismiss, modifier = Modifier.align(Alignment.End).padding(bottom = 12.dp).jellyPress()) {
                Icon(Icons.Rounded.Check, null, Modifier.size(18.dp))
                Text("完成", Modifier.padding(start = 6.dp))
            }
        }
    }
}
