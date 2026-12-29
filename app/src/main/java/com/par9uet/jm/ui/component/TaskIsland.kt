package com.par9uet.jm.ui.component

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import com.par9uet.jm.core.common.DownloadSpeedTracker
import com.par9uet.jm.core.common.ToastManager
import com.par9uet.jm.core.common.formatBytes
import com.par9uet.jm.core.designsystem.liquid.LocalMotionPolicy
import com.par9uet.jm.core.designsystem.liquid.jellyPress
import com.par9uet.jm.core.designsystem.liquid.lightSweep
import com.par9uet.jm.core.designsystem.liquid.liquidGlass
import com.par9uet.jm.core.designsystem.liquid.overlayHitShield
import com.par9uet.jm.core.model.Comic
import com.par9uet.jm.data.database.model.WorkingDownload
import com.par9uet.jm.data.repository.nativecore.NativeCore
import com.par9uet.jm.domain.store.AppUpdateDownloadManager
import com.par9uet.jm.domain.store.AppUpdateDownloadState
import com.par9uet.jm.domain.store.AppUpdateDownloadStatus
import com.par9uet.jm.ui.feature.download.DownloadViewModel
import com.par9uet.jm.ui.feature.user.UserViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import org.koin.compose.getKoin
import org.koin.compose.viewmodel.koinActivityViewModel
import kotlin.math.roundToInt

internal class ForegroundTasks {
    val labels = mutableStateListOf<String>()
}

internal val LocalForegroundTasks = staticCompositionLocalOf<ForegroundTasks?> { null }

/** A screen can report a long-running foreground job without owning a global window. */
@Composable
fun IslandTask(active: Boolean, label: String) {
    val tasks = LocalForegroundTasks.current ?: return
    if (active) DisposableEffect(tasks, label) {
        tasks.labels.add(label)
        onDispose { tasks.labels.remove(label) }
    }
}

private enum class Kind { Quiet, Notice, Busy, Clipboard, Download, Update }
private data class Entry(
    val kind: Kind,
    val label: String = "",
    val download: State<WorkingDownload?>? = null,
    val update: State<AppUpdateDownloadState>? = null,
    val expanded: Boolean = false,
    val comic: Comic? = null,
    val groupId: Int? = null,
    val paused: Boolean = false,
    val batchThrough: Long = Long.MIN_VALUE,
    val version: String? = null,
) {
    // Keep fast-changing samples out of AnimatedContent's target. Only the label,
    // progress bar and expanded details read them, at their own display precision.
    val progress: Float
        get() = (update?.value?.progress ?: download?.value?.progress ?: 0f).coerceIn(0f, 1f)
}

private val quiet = Entry(Kind.Quiet)

/** Progress samples redraw this small overlay only. Reading stays free of persistent controls. */
@Composable
internal fun TaskIsland(
    nav: NavHostController,
    clipboard: Comic?,
    detecting: Boolean,
    clearClipboard: () -> Unit,
    userModel: UserViewModel,
    toastManager: ToastManager,
    locked: Boolean,
    editing: Boolean,
    downloads: DownloadViewModel? = null,
    updater: AppUpdateDownloadManager? = null,
    content: @Composable () -> Unit,
) {
    val current by nav.currentBackStackEntryAsState()
    val route = current?.destination?.route
    val reading = route == "comicRead/{id}" || route == "localComicRead/{id}"
    val accessibility = LocalAccessibilityManager.current
    var notice by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(toastManager, accessibility, locked) {
        if (locked) {
            notice = null
            return@LaunchedEffect
        }
        toastManager.message.collectLatest { text ->
            notice = text
            delay(accessibility?.calculateRecommendedTimeoutMillis(
                originalTimeoutMillis = 3_600L, containsIcons = true, containsText = true, containsControls = true,
            ) ?: 3_600L)
            notice = null
        }
    }
    val message = notice
    var open by remember(route) { mutableStateOf(false) }
    // A batch has multiple chapters. Dismissing it hides the whole existing queue, not
    // just the chapter whose progress happened to be visible when the user tapped.
    var hiddenThrough by rememberSaveable { mutableLongStateOf(Long.MIN_VALUE) }
    var hiddenUpdate by rememberSaveable { mutableStateOf<String?>(null) }
    // Do not create queue view models before navigation has a visible destination.
    val background = if (locked || reading || editing || route == null) quiet
        else backgroundEntry(
            route, downloads ?: koinActivityViewModel(), updater ?: getKoin().get(),
            open, hiddenThrough, hiddenUpdate,
        )
    val entry = when {
        locked -> quiet
        message != null -> Entry(Kind.Notice, message)
        reading || editing -> quiet
        clipboard != null -> Entry(Kind.Clipboard, comic = clipboard)
        else -> {
            val login by userModel.loginState.collectAsStateWithLifecycle()
            val signing by userModel.signInState.collectAsStateWithLifecycle()
            val network by NativeCore.routeStatus.collectAsStateWithLifecycle()
            val busy = LocalForegroundTasks.current?.labels?.lastOrNull() ?: network ?: when {
                signing.isLoading -> "正在签到"
                login.isLoading -> "正在登录"
                detecting -> "正在识别编号"
                else -> null
            }
            if (busy != null) Entry(Kind.Busy, busy) else background
        }
    }
    val canExpand = entry.kind == Kind.Download || entry.kind == Kind.Update
    LaunchedEffect(canExpand) { if (!canExpand) open = false }
    BackHandler(enabled = entry.expanded || entry.kind == Kind.Clipboard) {
        if (entry.kind == Kind.Clipboard) clearClipboard() else open = false
    }
    // Reserve a single compact row for long-lived transfers. Expanded details and
    // transient messages float; neither progress ticks nor notices move the catalogue.
    val bar = if (background.kind == Kind.Quiet) Modifier else {
        val line = MaterialTheme.typography.labelLarge.lineHeight
        val height = with(LocalDensity.current) { line.toDp() }.coerceAtLeast(48.dp)
        Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
            .padding(top = height + 14.dp)
    }
    val motion = LocalMotionPolicy.current.expressive
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Box(Modifier.fillMaxSize().then(bar)) { content() }
        if (locked || ((reading || editing) && entry.kind == Kind.Quiet)) return@Box
        // Content hides, the shell stretches, then the new content resolves. Crossfading
        // entire destinations would leave invisible controls active in the navigation tree.
        val transition = updateTransition(entry, label = "taskIsland")
        // Retain the zero-size target for the next entrance, but free its decoration
        // once the last exit (including any interrupted size animation) is complete.
        val resting = entry.kind == Kind.Quiet &&
            transition.currentState.kind == Kind.Quiet && !transition.isRunning
        val shell = if (resting) Modifier else Modifier
            .shadow(if (entry.kind == Kind.Quiet) 0.dp else 7.dp, remember { RoundedCornerShape(26.dp) }, clip = false)
            .lightSweep(entry.kind == Kind.Busy, 26.dp)
            .liquidGlass(26.dp)
            .then(if (entry.kind == Kind.Quiet) Modifier else Modifier.overlayHitShield())
        transition.AnimatedContent(
            contentKey = { it.kind to it.expanded },
            transitionSpec = {
                (fadeIn(tween(if (motion) 130 else 0, delayMillis = if (motion) 105 else 0))
                    togetherWith fadeOut(tween(if (motion) 80 else 0)))
                    .using(SizeTransform { _, _ -> tween(if (motion) 310 else 0) })
            },
            modifier = Modifier
                .align(if (editing) Alignment.BottomCenter else Alignment.TopCenter)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(
                    WindowInsetsSides.Horizontal + if (editing) WindowInsetsSides.Bottom else WindowInsetsSides.Top
                ))
                .padding(horizontal = 14.dp, vertical = 7.dp)
                .widthIn(max = 392.dp)
                .then(shell),
            contentAlignment = Alignment.TopCenter,
        ) { item ->
            val interactive = item.kind == entry.kind && item.expanded == entry.expanded
            when (item.kind) {
                Kind.Quiet -> Spacer(Modifier.size(0.dp))
                Kind.Notice -> Row(
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite }.padding(start = 15.dp, end = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    IslandIcon(Icons.Rounded.Info)
                    Text(item.label, modifier = Modifier.weight(1f, false).padding(vertical = 10.dp),
                        style = MaterialTheme.typography.bodyMedium)
                    IconButton(onClick = { notice = null }, enabled = interactive) {
                        Icon(Icons.Rounded.Close, "关闭提示", Modifier.size(18.dp))
                    }
                }
                Kind.Clipboard -> item.comic?.let { comic ->
                    ClipboardPreview(comic, interactive, onDismiss = clearClipboard) {
                        clearClipboard()
                        nav.navigate("comicDetail/${comic.id}") { launchSingleTop = true }
                    }
                }
                Kind.Busy -> Row(
                    Modifier.heightIn(min = 46.dp).padding(horizontal = 18.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (detecting) IslandIcon(Icons.Rounded.ContentPaste)
                    Text(item.label, style = MaterialTheme.typography.labelLarge)
                }
                Kind.Update, Kind.Download -> Transfer(
                    item, interactive,
                    toggle = { open = !open },
                    hide = {
                        open = false
                        if (item.kind == Kind.Update) hiddenUpdate = item.version
                        else hiddenThrough = item.batchThrough
                    },
                    control = {
                        if (item.kind == Kind.Update) {
                            val manager = updater ?: getKoin().get<AppUpdateDownloadManager>()
                            IconButton(
                                enabled = interactive,
                                onClick = { if (item.paused) manager.resume() else manager.pause() },
                            ) {
                                if (item.paused) Icon(Icons.Rounded.PlayArrow, "继续更新")
                                else Icon(Icons.Rounded.Pause, "暂停更新")
                            }
                        } else {
                            // Only subscribe to group aggregation when a command is visible.
                            val model = downloads ?: koinActivityViewModel<DownloadViewModel>()
                            val groups = model.activeGroups.collectAsStateWithLifecycle()
                            val canPause by remember(groups, item.groupId) {
                                derivedStateOf { groups.value.any { it.id == item.groupId && it.status != "paused" } }
                            }
                            if (canPause) {
                                IconButton(
                                    enabled = interactive,
                                    onClick = {
                                        groups.value.find { it.id == item.groupId && it.status != "paused" }?.let {
                                            model.toggleGroup(it)
                                            open = false
                                        }
                                    },
                                ) { Icon(Icons.Rounded.Pause, "暂停这部作品") }
                            }
                        }
                    },
                    navigate = {
                        open = false
                        nav.navigate(if (item.kind == Kind.Update) "checkUpdate" else "download") { launchSingleTop = true }
                    }
                )
            }
        }
    }
}

@Composable
private fun backgroundEntry(
    route: String?,
    downloads: DownloadViewModel,
    updater: AppUpdateDownloadManager,
    expanded: Boolean,
    hiddenThrough: Long,
    hiddenUpdate: String?,
): Entry {
    if (route != "checkUpdate") {
        val update = updater.state.collectAsStateWithLifecycle()
        val header by remember(update, expanded, hiddenUpdate) {
            derivedStateOf(structuralEqualityPolicy()) {
                val current = update.value
                val paused = current.status == AppUpdateDownloadStatus.Paused
                if (current.background && current.version != hiddenUpdate &&
                    (current.status == AppUpdateDownloadStatus.Downloading || (paused && expanded))) {
                    Entry(
                        Kind.Update, if (paused) "已暂停" else "更新", update = update,
                        expanded = expanded, paused = paused, version = current.version,
                    )
                } else null
            }
        }
        header?.let { return it }
    }
    if (route == "download" || route == "downloadComicDetail/{id}") return quiet
    val active = remember(downloads, hiddenThrough) { downloads.workingAfter(hiddenThrough) }
        .collectAsStateWithLifecycle(initialValue = null)
    val header by remember(active, expanded, hiddenThrough) {
        derivedStateOf(structuralEqualityPolicy()) {
            val current = active.value
            if (current == null || current.count <= 0 || current.through <= hiddenThrough) quiet
            else Entry(
                Kind.Download, if (current.status == "pending") "队列" else "本章",
                download = active, expanded = expanded,
                groupId = current.groupId, batchThrough = current.through,
            )
        }
    }
    return header
}

@Composable
private fun IslandIcon(icon: ImageVector) {
    Icon(icon, null, Modifier.size(19.dp), tint = MaterialTheme.colorScheme.primary)
}

@Composable
private fun Transfer(
    item: Entry,
    interactive: Boolean,
    toggle: () -> Unit,
    hide: () -> Unit,
    control: @Composable () -> Unit,
    navigate: () -> Unit,
) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f, fill = item.expanded).jellyPress().clickable(enabled = interactive, onClick = toggle)
                    .heightIn(min = 48.dp).padding(start = 16.dp, end = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IslandIcon(Icons.Rounded.Download)
                TransferLabel(item)
                Icon(
                    if (item.expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    if (item.expanded) "收起进度" else "展开进度",
                    Modifier.size(18.dp),
                )
            }
            IconButton(enabled = interactive, onClick = hide) {
                Icon(Icons.Rounded.Close, "暂隐进度", Modifier.size(18.dp))
            }
        }
        if (item.expanded) Column(Modifier.widthIn(max = 314.dp).fillMaxWidth().padding(horizontal = 17.dp)) {
            TransferProgress(item)
            Row(
                Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TransferDetail(item, Modifier.weight(1f))
                control()
                TextButton(onClick = navigate, enabled = interactive) { Text("查看") }
            }
        }
    }
}

@Composable
private fun TransferLabel(item: Entry) {
    val percent by remember(item) { derivedStateOf { (item.progress * 100).roundToInt() } }
    Text("${item.label} $percent%", style = MaterialTheme.typography.labelLarge, maxLines = 1)
}

@Composable
private fun TransferProgress(item: Entry) {
    val progress by animateFloatAsState(item.progress, tween(240), label = "transfer")
    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
}

@Composable
private fun TransferDetail(item: Entry, modifier: Modifier) {
    val detail = if (item.update != null) {
        val speed by remember(item) { derivedStateOf { item.update.value.speedBytesPerSecond } }
        "版本 ${item.version}  ·  ${formatBytes(speed)}/s"
    } else {
        val count by remember(item) { derivedStateOf { item.download?.value?.count ?: 0 } }
        val speeds by DownloadSpeedTracker.speedByGroup.collectAsStateWithLifecycle()
        "队列 $count 章  ·  写入 ${formatBytes(speeds.values.sum().toLong())}/s"
    }
    Text(detail, modifier = modifier, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun ClipboardPreview(comic: Comic, interactive: Boolean, onDismiss: () -> Unit, onOpen: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 15.dp, top = 13.dp, bottom = 13.dp, end = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ComicCoverImage(comic, Modifier.width(72.dp).clickable(enabled = interactive, onClick = onOpen))
        Column(Modifier.weight(1f).clickable(enabled = interactive, onClick = onOpen)) {
            Text("剪贴板  ·  JM${comic.id}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(4.dp))
            Text(comic.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
            val byline = comic.authorList.ifEmpty { comic.tagList }
            if (byline.isNotEmpty()) {
                Text(byline.joinToString("、"), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = onOpen, enabled = interactive) { Text("查看详情") }
        }
        IconButton(onClick = onDismiss, enabled = interactive) {
            Icon(Icons.Rounded.Close, "忽略剪贴板内容", Modifier.size(18.dp))
        }
    }
}
