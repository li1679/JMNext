package com.par9uet.jm.ui.feature.settings

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil.ImageLoader
import com.par9uet.jm.core.common.formatBytes
import com.par9uet.jm.core.designsystem.liquid.*
import com.par9uet.jm.domain.cache.cacheSizes
import com.par9uet.jm.domain.cache.clearTemporary
import com.par9uet.jm.domain.store.DownloadManager
import com.par9uet.jm.ui.component.CommonScaffold
import com.par9uet.jm.ui.component.IslandTask
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.getKoin

private enum class Space(label: String, icon: ImageVector) {
    Covers("封面与头像", Icons.Rounded.Image),
    Reader("阅读缓存", Icons.Rounded.Cached),
    Pdf("PDF 临时文件", Icons.Rounded.PictureAsPdf),
    Other("其他临时文件", Icons.Rounded.Folder),
    Offline("离线漫画", Icons.Rounded.Download);

    val label = label
    val icon = icon
}

private val temporary = Space.entries.filterNot { it == Space.Offline }

@OptIn(coil.annotation.ExperimentalCoilApi::class)
private suspend fun sizes(context: Context, images: ImageLoader) = withContext(Dispatchers.IO) {
    val sizes = cacheSizes(context)
    mapOf(
        Space.Covers to (images.diskCache?.size ?: 0L),
        Space.Reader to sizes.reader, Space.Pdf to sizes.pdf,
        Space.Other to sizes.other, Space.Offline to sizes.offline,
    )
}

@OptIn(coil.annotation.ExperimentalCoilApi::class)
private suspend fun clear(
    selected: Set<Space>, context: Context, images: ImageLoader, downloads: DownloadManager
) = withContext(Dispatchers.IO) {
    if (Space.Offline in selected) check(downloads.clearDownloads()) { "部分离线文件未能清理" }
    if (Space.Covers in selected) {
        images.memoryCache?.clear()
        images.diskCache?.clear()
    }
    clearTemporary(context, Space.Reader in selected, Space.Pdf in selected, Space.Other in selected)
}

@Composable
fun CacheCleanupScreen(
    downloadManager: DownloadManager = getKoin().get(),
    images: ImageLoader = getKoin().get(),
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var storage by remember { mutableStateOf<Map<Space, Long>>(emptyMap()) }
    var selected by remember { mutableStateOf<Set<Space>>(emptySet()) }
    var confirm by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var cleaning by remember { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(true) }
    var scan by remember { mutableIntStateOf(0) }
    var burst by remember { mutableIntStateOf(0) }
    val available = temporary.filter { storage.getOrDefault(it, 0L) > 0L }.toSet()
    val selectedBytes = selected.sumOf { storage[it] ?: 0L }
    val busy = cleaning || scanning

    LaunchedEffect(scan) {
        scanning = true
        try {
            storage = sizes(context, images)
            selected = selected.filterTo(mutableSetOf()) { storage.getOrDefault(it, 0L) > 0L }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            error = "读取空间失败：${e.message}"
        } finally {
            scanning = false
        }
    }
    fun removeSelected() {
        val entries = selected
        val before = selectedBytes
        confirm = false
        cleaning = true
        error = null
        notice = null
        scope.launch {
            try {
                clear(entries, context, images, downloadManager)
                storage = sizes(context, images)
                val freed = (before - entries.sumOf { storage.getOrDefault(it, 0L) }).coerceAtLeast(0L)
                selected = emptySet()
                notice = "已释放 ${formatBytes(freed)}"
                if (freed > 0) burst++
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                error = e.message ?: "清理失败，请重试"
                scan++
            } finally {
                cleaning = false
            }
        }
    }
    IslandTask(cleaning, "正在清理缓存")
    CommonScaffold(
        title = "缓存清理",
        titleContent = {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("缓存清理", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                IconButton(onClick = { error = null; notice = null; scan++ }, enabled = !busy, modifier = Modifier.jellyPress()) {
                    Icon(Icons.Rounded.Refresh, "重新计算")
                }
            }
        },
        bottomBar = {
            Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp), contentAlignment = Alignment.Center) {
                Button(
                    enabled = selectedBytes > 0 && !busy,
                    onClick = { confirm = true },
                    modifier = Modifier.widthIn(max = 600.dp).fillMaxWidth().heightIn(min = 54.dp).jellyPress().lightSweep(cleaning),
                    colors = if (Space.Offline in selected) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError) else ButtonDefaults.buttonColors()
                ) {
                    Text(
                        when {
                            cleaning -> "正在清理…"
                            selectedBytes > 0 -> "清理 ${formatBytes(selectedBytes)}"
                            else -> "清理"
                        }
                    )
                }
            }
        }
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 640.dp).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                Column(
                    Modifier.fillMaxWidth().particleBurst(burst).liquidGlass(24.dp).lightSweep(scanning).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        if (scanning) "正在计算…" else formatBytes(storage.values.sum()),
                        style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold
                    )
                    Text(
                        notice ?: "缓存与下载",
                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium
                    )
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                SettingsSection("临时文件") {
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
                            .toggleable(available.isNotEmpty() && selected.containsAll(available), enabled = !busy && available.isNotEmpty(),
                                role = Role.Checkbox) { all -> selected = if (all) selected + available else selected - available }
                            .padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("全选临时文件", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                        Checkbox(available.isNotEmpty() && selected.containsAll(available), onCheckedChange = null,
                            enabled = !busy && available.isNotEmpty())
                    }
                    HorizontalDivider()
                    temporary.forEach { space ->
                        CacheRow(space, storage[space], selected, !busy) { selected = it }
                    }
                }
                SettingsSection {
                    CacheRow(Space.Offline, storage[Space.Offline], selected, !busy) { selected = it }
                }
            }
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(if (Space.Offline in selected) "删除已下载漫画？" else "清理选中的缓存？") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(selected.joinToString("、") { it.label } + "，共 ${formatBytes(selectedBytes)}。")
                    if (Space.Offline in selected) Text(
                        "将停止所有漫画下载。离线文件删除后需重新下载。",
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            confirmButton = { TextButton(onClick = ::removeSelected) { Text("确认清理", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } }
        )
    }
}

@Composable
private fun CacheRow(space: Space, bytes: Long?, selected: Set<Space>, active: Boolean, change: (Set<Space>) -> Unit) {
    val enabled = active && (bytes ?: 0L) > 0
    val checked = space in selected
    ListItem(
        modifier = Modifier.toggleable(checked, enabled = enabled, role = Role.Checkbox) { on ->
            change(if (on) selected + space else selected - space)
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        leadingContent = { Icon(space.icon, null, tint = MaterialTheme.colorScheme.primary) },
        headlineContent = { Text(space.label) },
        trailingContent = {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (bytes != null) Text(formatBytes(bytes), style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Checkbox(checked, onCheckedChange = null, enabled = enabled)
            }
        }
    )
}
