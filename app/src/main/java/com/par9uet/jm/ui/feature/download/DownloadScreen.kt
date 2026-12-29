package com.par9uet.jm.ui.feature.download

import com.par9uet.jm.data.database.model.DownloadComicGroup

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.par9uet.jm.core.designsystem.liquid.jellyPress
import com.par9uet.jm.core.designsystem.liquid.liquidGlass
import com.par9uet.jm.core.designsystem.liquid.particleBurst
import com.par9uet.jm.data.storage.LocalSettingManager
import com.par9uet.jm.navigation.LocalMainNavController
import com.par9uet.jm.ui.component.CommonScaffold
import com.par9uet.jm.ui.component.adaptiveComicGridCells
import org.koin.compose.getKoin
import org.koin.compose.viewmodel.koinActivityViewModel

@Composable
fun DownloadScreen(
    downloadViewModel: DownloadViewModel = koinActivityViewModel(),
    localSettingManager: LocalSettingManager = getKoin().get()
) {
    val nav = LocalMainNavController.current
    val model = downloadViewModel
    val complete by model.completeGroups.collectAsStateWithLifecycle()
    val active by model.activeGroups.collectAsStateWithLifecycle()
    val failed by model.errorGroups.collectAsStateWithLifecycle()
    val edit by model.editState.collectAsStateWithLifecycle()
    val setting by localSettingManager.localSettingState.collectAsStateWithLifecycle()
    var showComplete by rememberSaveable { mutableStateOf(true) }
    var showActive by rememberSaveable { mutableStateOf(true) }
    var showFailed by rememberSaveable { mutableStateOf(true) }
    var toDelete by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var reDownload by remember { mutableStateOf(false) }
    var burst by remember { mutableIntStateOf(0) }
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(setting.showComicCacheNotification) {
        if (setting.showComicCacheNotification && Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    BackHandler(enabled = edit.editing) { model.clearSelection() }

    fun open(group: DownloadComicGroup) {
        if (edit.editing) model.toggleSelected(group.itemIds)
        else nav.navigate("downloadComicDetail/" + group.id) { launchSingleTop = true }
    }

    CommonScaffold(
        title = "下载",
        titleContent = {
            Text(
                if (edit.editing) "已选 " + edit.selectedIds.size + " 章" else "下载",
                modifier = Modifier.particleBurst(burst),
                fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge,
            )
        },
        onNavigateBack = { if (edit.editing) model.clearSelection() else nav.popBackStack() },
        bottomBar = {
            if (edit.editing) {
                val chosen = active.filter { it.itemIds.any(edit.selectedIds::contains) }
                DownloadEditBar(
                    pause = chosen.any { it.status != "paused" },
                    resume = chosen.any { it.status == "paused" },
                    onClose = model::clearSelection,
                    onDelete = { toDelete = edit.selectedIds },
                    onPause = model::pauseSelected,
                    onStart = model::startSelected,
                    onRedownload = { reDownload = true }
                )
            }
        }
    ) {
        if (active.isEmpty() && failed.isEmpty() && complete.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(
                    modifier = Modifier.padding(horizontal = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        Icons.AutoMirrored.Rounded.MenuBook, null,
                        tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(44.dp)
                    )
                    Text("还没有离线漫画", style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = { nav.popBackStack() }) { Text("返回浏览") }
                }
            }
        } else {
            // One virtualized layout, even for thousands of completed covers.
            LazyVerticalGrid(
                columns = adaptiveComicGridCells(setting.downloadGridColumns),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (active.isNotEmpty()) {
                    item(key = "queue", span = { GridItemSpan(maxLineSpan) }) {
                        DownloadSectionHeader("下载队列", active.size, showActive) { showActive = !showActive }
                    }
                    if (showActive) items(active, key = { "queue:" + it.id }, span = { GridItemSpan(maxLineSpan) }) { group ->
                        DownloadRowItem(
                            group, edit.editing, edit.selectedIds.containsAll(group.itemIds),
                            onClick = { open(group) }, onLongClick = { model.enterEdit(group.itemIds) },
                            onToggle = { model.toggleGroup(group) }, onCancel = { toDelete = group.itemIds }
                        )
                    }
                }
                if (failed.isNotEmpty()) {
                    item(key = "errors", span = { GridItemSpan(maxLineSpan) }) {
                        DownloadSectionHeader("下载失败", failed.size, showFailed) { showFailed = !showFailed }
                    }
                    if (showFailed) items(failed, key = { "error:" + it.id }, span = { GridItemSpan(maxLineSpan) }) { group ->
                        DownloadRowItem(
                            group, edit.editing, edit.selectedIds.containsAll(group.itemIds),
                            onClick = { open(group) }, onLongClick = { model.enterEdit(group.itemIds) },
                            onToggle = { model.toggleGroup(group) }, onCancel = { toDelete = group.itemIds }
                        )
                    }
                }
                if (complete.isNotEmpty()) {
                    item(key = "library", span = { GridItemSpan(maxLineSpan) }) {
                        DownloadSectionHeader("已下载", complete.size, showComplete) { showComplete = !showComplete }
                    }
                    if (showComplete) items(complete, key = { "done:" + it.id }) { group ->
                        DownloadCoverGridItem(
                            group, edit.editing, edit.selectedIds.containsAll(group.itemIds),
                            onClick = { open(group) }, onLongClick = { model.enterEdit(group.itemIds) }
                        )
                    }
                }
            }
        }
    }
    if (toDelete.isNotEmpty() || reDownload) {
        val dismiss = { toDelete = emptySet<Int>(); reDownload = false }
        AlertDialog(
            onDismissRequest = dismiss,
            title = { Text(if (reDownload) "重新下载整部作品？" else "删除 " + toDelete.size + " 章下载？") },
            text = {
                Text(if (reDownload) "所选作品的全部本地章节都将清除并重新下载。"
                else "将移除所选章节的离线文件和下载任务，线上收藏不受影响。")
            },
            confirmButton = {
                TextButton(onClick = {
                    if (reDownload) model.redownloadSelected() else model.deleteMany(toDelete) { burst++ }
                    dismiss()
                }) {
                    Text(if (reDownload) "重新下载" else "删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = dismiss) { Text("取消") } }
        )
    }
}

@Composable
private fun DownloadSectionHeader(title: String, count: Int, expanded: Boolean, onClick: () -> Unit) {
    val rotation = animateFloatAsState(if (expanded) 180f else 0f, label = "section")
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(
            "$count 部", modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Icon(
            Icons.Rounded.ExpandMore, if (expanded) "收起" else "展开",
            Modifier.graphicsLayer { rotationZ = rotation.value },
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun DownloadEditBar(
    pause: Boolean,
    resume: Boolean,
    onClose: () -> Unit,
    onDelete: () -> Unit,
    onPause: () -> Unit,
    onStart: () -> Unit,
    onRedownload: () -> Unit
) {
    Row(
        Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp)
            .fillMaxWidth().liquidGlass(28.dp).padding(4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceEvenly
    ) {
        IconButton(modifier = Modifier.jellyPress(), onClick = onClose) { Icon(Icons.Rounded.Close, "取消选择") }
        if (resume) IconButton(modifier = Modifier.jellyPress(), onClick = onStart) { Icon(Icons.Rounded.PlayArrow, "继续") }
        if (pause) IconButton(modifier = Modifier.jellyPress(), onClick = onPause) { Icon(Icons.Rounded.Pause, "暂停") }
        IconButton(modifier = Modifier.jellyPress(), onClick = onRedownload) { Icon(Icons.Rounded.Refresh, "重新下载整部作品") }
        IconButton(modifier = Modifier.jellyPress(), onClick = onDelete) {
            Icon(Icons.Rounded.DeleteOutline, "删除下载", tint = MaterialTheme.colorScheme.error)
        }
    }
}
