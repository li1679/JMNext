package com.par9uet.jm.ui.feature.download

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.ImageLoader
import coil.compose.AsyncImage
import com.par9uet.jm.core.common.ToastManager
import com.par9uet.jm.core.common.formatBytes
import com.par9uet.jm.core.designsystem.liquid.cardStack
import com.par9uet.jm.core.designsystem.liquid.jellyPress
import com.par9uet.jm.core.designsystem.liquid.lightSweep
import com.par9uet.jm.core.designsystem.liquid.liquidGlass
import com.par9uet.jm.data.database.model.DownloadComic
import com.par9uet.jm.domain.export.CachedComicInfo
import com.par9uet.jm.domain.export.PdfProgress
import com.par9uet.jm.domain.export.getCachedComicInfo
import com.par9uet.jm.domain.store.DownloadManager
import com.par9uet.jm.domain.store.ReadHistoryManager
import com.par9uet.jm.data.repository.nativecore.MediaPolicy
import com.par9uet.jm.domain.store.RemoteSettingManager
import com.par9uet.jm.navigation.LocalMainNavController
import com.par9uet.jm.ui.component.ChapterMultiSelectDialog
import com.par9uet.jm.ui.component.ChapterSingleSelectDialog
import com.par9uet.jm.ui.component.ComicContentTag
import com.par9uet.jm.ui.component.CommonScaffold
import com.par9uet.jm.ui.component.IslandTask
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.getKoin
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class DetailPanel { Chapters, Export, Leave }

@Composable
fun DownloadComicDetailScreen(
    id: Int,
    viewModel: DownloadComicDetailViewModel = koinViewModel(),
    imageLoader: ImageLoader = getKoin().get(),
    remoteSettingManager: RemoteSettingManager = getKoin().get(),
    toastManager: ToastManager = getKoin().get(),
    downloadManager: DownloadManager = getKoin().get(),
    readHistoryManager: ReadHistoryManager = getKoin().get()
) {
    val context = LocalContext.current
    val nav = LocalMainNavController.current
    val detail by viewModel.detailState.collectAsStateWithLifecycle()
    val progress by viewModel.exportProgress.collectAsStateWithLifecycle()
    val remote by remoteSettingManager.remoteSettingState.collectAsStateWithLifecycle()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var opening by remember(id) { mutableStateOf(false) }
    val readyIds = remember(detail.completeItems) { detail.completeItems.map { it.id } }
    val resume = remember(detail.remoteCoverComicId, readyIds) {
        readHistoryManager.observeTarget(detail.remoteCoverComicId, readyIds)
    }.collectAsStateWithLifecycle(initialValue = null).value
    val entry = resume?.progress
    var panel by remember { mutableStateOf<DetailPanel?>(null) }
    var exportIds by rememberSaveable(id) { mutableStateOf(intArrayOf()) }
    var separate by rememberSaveable(id) { mutableStateOf(false) }
    var inspected by remember(id) { mutableStateOf<Map<Int, CachedComicInfo>>(emptyMap()) }
    var scanError by remember(id) { mutableStateOf<String?>(null) }
    val exporting = progress != null
    IslandTask(exporting, "正在导出 PDF")
    BackHandler(enabled = exporting) { panel = DetailPanel.Leave }

    val destination = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) viewModel.exportPdf(context, uri, exportIds.toSet(), separate, toastManager)
    }
    LaunchedEffect(id) { viewModel.load(id) }
    LaunchedEffect(detail.completeItems) {
        val previous = inspected
        scanError = null
        try {
            inspected = withContext(Dispatchers.IO) {
                detail.completeItems.associate { item ->
                    currentCoroutineContext().ensureActive()
                    item.id to (previous[item.id] ?: getCachedComicInfo(context, item))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            scanError = "无法读取缓存大小：" + e.message
        }
    }

    fun openChapter(chapter: Int) {
        nav.navigate("localComicRead/$chapter") { launchSingleTop = true }
    }

    fun continueReading() {
        if (opening) return
        opening = true
        val album = detail.remoteCoverComicId
        val route = nav.currentBackStackEntry
        scope.launch {
            try {
                val last = readHistoryManager.target(album, readyIds) ?: return@launch
                if (route !== nav.currentBackStackEntry || album != detail.remoteCoverComicId) return@launch
                if (detail.completeItems.any { it.id == last.chapter }) openChapter(last.chapter)
            } finally {
                opening = false
            }
        }
    }

    when (panel) {
        DetailPanel.Chapters -> ChapterSingleSelectDialog(
            title = "已下载章节",
            chapters = detail.readableChapters,
            currentChapterId = entry?.lastChapterId,
            onDismiss = { panel = null },
            onSelect = { panel = null; openChapter(it.id) }
        )
        DetailPanel.Export -> ChapterMultiSelectDialog(
            title = "选择导出章节",
            chapters = detail.readableChapters,
            selectedChapterIds = exportIds.toSet(),
            onSelectedChange = { exportIds = it.toIntArray() },
            onDismiss = { panel = null },
            confirmText = if (detail.isMultiChapter) "合并导出" else "导出 PDF",
            onConfirm = {
                separate = false
                panel = null
                destination.launch(null)
            },
            secondaryConfirmText = if (detail.isMultiChapter) "分章导出" else null,
            onSecondaryConfirm = {
                separate = true
                panel = null
                destination.launch(null)
            }
        )
        DetailPanel.Leave -> AlertDialog(
            onDismissRequest = { panel = null },
            title = { Text("停止导出并退出？") },
            text = { Text("已完成的分卷会保留。") },
            confirmButton = { TextButton(onClick = { panel = null; nav.popBackStack() }) { Text("退出") } },
            dismissButton = { TextButton(onClick = { panel = null }) { Text("继续导出") } }
        )
        null -> Unit
    }

    CommonScaffold(
        title = "下载详情",
        onNavigateBack = { if (exporting) panel = DetailPanel.Leave else nav.popBackStack() },
        bottomBar = {
            if (readyIds.isNotEmpty()) {
                Row(
                    Modifier.navigationBarsPadding().padding(horizontal = 14.dp, vertical = 8.dp)
                        .fillMaxWidth().liquidGlass(28.dp).padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    TextButton(
                        modifier = Modifier.jellyPress().lightSweep(exporting),
                        enabled = !exporting,
                        onClick = {
                            exportIds = detail.completeItems.map { it.id }.toIntArray()
                            panel = DetailPanel.Export
                        }
                    ) {
                        Icon(Icons.Rounded.PictureAsPdf, null, Modifier.size(18.dp))
                        Text(if (exporting) " 导出中" else " 导出")
                    }
                    if (detail.isMultiChapter) IconButton(onClick = { panel = DetailPanel.Chapters }) {
                        Icon(Icons.AutoMirrored.Filled.MenuBook, "选择章节")
                    }
                    Button(
                        modifier = Modifier.weight(1f).jellyPress(),
                        onClick = ::continueReading
                    ) {
                        Text(if (resume?.resumed == true) "继续阅读" else "离线阅读", maxLines = 1)
                    }
                }
            }
        }
    ) {
        if (!detail.found) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (detail.loading) CircularProgressIndicator() else Text("没有找到下载记录")
            }
            return@CommonScaffold
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item(key = "summary") {
                DownloadSummary(detail, remote.imgHost, imageLoader, inspected, scanError)
            }
            progress?.let { item(key = "pdf") { ExportStatus(it) } }
            item(key = "chapters") {
                Row(
                    Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "章节", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    if (detail.hasError) TextButton(onClick = { downloadManager.retryGroup(detail.remoteCoverComicId) }) {
                        Text("重试失败章节")
                    }
                    Text(
                        detail.completeChapterCount.toString() + " / " + detail.totalChapterCount,
                        style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            itemsIndexed(detail.allItems, key = { _, chapter -> chapter.id }) { index, chapter ->
                ChapterRow(
                    chapter = chapter,
                    label = chapter.chapterName.ifBlank {
                        if (detail.totalChapterCount > 1) "第 " + (index + 1) + " 章" else chapter.name
                    },
                    cached = inspected[chapter.id],
                    page = entry?.takeIf { it.lastChapterId == chapter.id }?.let { it.lastPageIndex + 1 },
                    onAction = {
                        when (chapter.status) {
                            "complete" -> openChapter(chapter.id)
                            "paused" -> downloadManager.resumeDownloads(listOf(chapter.id))
                            "error" -> downloadManager.retryDownload(chapter.id)
                            else -> scope.launch { downloadManager.pauseDownloads(listOf(chapter.id)) }
                        }
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DownloadSummary(
    detail: DownloadComicDetailState,
    imgHost: String,
    loader: ImageLoader,
    cached: Map<Int, CachedComicInfo>,
    error: String?
) {
    val colors = MaterialTheme.colorScheme
    var showLocation by rememberSaveable { mutableStateOf(false) }
    val cover = remember(detail.coverPath, detail.remoteCoverComicId, imgHost) {
        if (detail.coverPath.isNotBlank()) File(detail.coverPath)
        else if (imgHost.isNotBlank()) MediaPolicy.cover(detail.remoteCoverComicId, imgHost)
        else null
    }
    val info = remember(cached) {
        val pages = cached.values.sumOf { it.imageCount }
        val bytes = formatBytes(cached.values.sumOf { it.totalBytes })
        "$pages 张 · $bytes"
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            AsyncImage(
                model = cover, imageLoader = loader, contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.width(104.dp).aspectRatio(0.75f)
                    .then(if (detail.totalChapterCount > 1) Modifier.cardStack() else Modifier)
                    .clip(RoundedCornerShape(14.dp)).background(colors.surfaceContainerHighest)
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text(detail.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                if (detail.authorList.isNotEmpty()) Text(
                    detail.authorList.joinToString("、"), maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant
                )
                Text(detail.statusSummary, style = MaterialTheme.typography.labelLarge, color = colors.primary)
                if (error != null) Text(error, style = MaterialTheme.typography.bodySmall, color = colors.error)
                else if (cached.isNotEmpty()) Text(
                    info, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant
                )
            }
        }
        if (detail.tagList.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                detail.tagList.forEach { ComicContentTag(it) }
            }
        }
        if (detail.isDownloading) {
            val ratio = detail.groupProgress.coerceIn(0f, 1f)
            val progress = animateFloatAsState(ratio, tween(340), label = "group")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("写入 " + formatBytes(detail.downloadSpeed.toLong()) + "/s", style = MaterialTheme.typography.labelLarge)
                Text((ratio * 100).toInt().toString() + "%", style = MaterialTheme.typography.labelLarge, color = colors.primary)
            }
            LinearProgressIndicator(progress = { progress.value }, modifier = Modifier.fillMaxWidth())
        }
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .clickable(role = Role.Button) { showLocation = !showLocation },
            verticalAlignment = Alignment.CenterVertically
        ) {
            val date = remember(detail.createTime) {
                SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(detail.createTime))
            }
            Text(date, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            Text("存储位置", style = MaterialTheme.typography.labelMedium, color = colors.primary)
            Icon(if (showLocation) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, tint = colors.primary)
        }
        if (showLocation) {
            Text(
                "封面：" + detail.coverPath.ifBlank { "尚未下载" } + "\n章节：" +
                    detail.cachePath.ifBlank { detail.zipPath.ifBlank { "尚未下载" } },
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ExportStatus(value: PdfProgress) {
    Column(
        Modifier.fillMaxWidth().lightSweep(active = true, radius = 16.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(16.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (value.total == 0) {
            Text("整理导出章节…")
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else {
            Text("PDF · 第 " + value.volume + "/" + value.volumes + " 卷 · " + value.page + "/" + value.total + " 页")
            LinearProgressIndicator(progress = { (value.page - 1).toFloat() / value.total }, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun ChapterRow(chapter: DownloadComic, label: String, cached: CachedComicInfo?, page: Int?, onAction: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val done = chapter.status == "complete"
    val (icon, action) = when (chapter.status) {
        "paused" -> Icons.Rounded.PlayArrow to "继续下载"
        "error" -> Icons.Rounded.Refresh to "重试"
        "complete" -> Icons.Rounded.Check to "离线阅读"
        else -> Icons.Rounded.Pause to "暂停"
    }
    val progress = (chapter.progress * 100).toInt().coerceIn(0, 100)
    val state = when (chapter.status) {
        "complete" -> cached?.let { it.imageCount.toString() + " 张 · " + formatBytes(it.totalBytes) } ?: "已下载"
        "error" -> "下载失败"
        "pending" -> "排队中"
        "paused" -> "已暂停 · $progress%"
        else -> "下载中 · $progress%"
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .background(if (done && page != null) colors.primaryContainer else colors.surfaceContainerLow)
            .clickable(role = Role.Button, onClickLabel = action, onClick = onAction)
            .heightIn(min = 62.dp).padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                if (done && page != null) "读到第 $page 页 · $state" else state,
                style = MaterialTheme.typography.labelMedium,
                color = if (chapter.status == "error") colors.error else colors.onSurfaceVariant
            )
        }
        Icon(icon, action, Modifier.size(22.dp), tint = if (chapter.status == "error") colors.error else colors.primary)
    }
}
