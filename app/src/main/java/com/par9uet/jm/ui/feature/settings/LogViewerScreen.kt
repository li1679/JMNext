package com.par9uet.jm.ui.feature.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.par9uet.jm.ui.component.rememberClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.par9uet.jm.core.common.LogBuffer
import com.par9uet.jm.core.common.LogEntry
import com.par9uet.jm.core.common.ToastManager
import com.par9uet.jm.core.designsystem.liquid.*
import com.par9uet.jm.ui.component.CommonScaffold
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.getKoin

@Composable
fun LogViewerScreen() {
    val clipboard = rememberClipboard()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val owner = LocalLifecycleOwner.current
    val toast = getKoin().get<ToastManager>()
    val list = rememberLazyListState()
    var logs by remember { mutableStateOf(LogBuffer.getLogs()) }
    var following by rememberSaveable { mutableStateOf(true) }
    var errorsOnly by rememberSaveable { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var burst by remember { mutableIntStateOf(0) }
    val rows = remember(logs, errorsOnly) { if (errorsOnly) logs.filter { it.level == "E" } else logs }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) {
            val snapshot = rows
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        val stream = requireNotNull(context.contentResolver.openOutputStream(uri)) { "无法打开文件" }
                        stream.bufferedWriter().use { writer ->
                            snapshot.forEach { writer.appendLine(it.formatted) }
                        }
                    }
                    toast.showAsync("已导出 ${snapshot.size} 条日志")
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    toast.showAsync("导出失败：${e.message}")
                }
            }
        }
    }

    // 没有新日志就不唤醒。高频追加合并为少量快照，暂停后屏幕与复制内容保持一致。
    LaunchedEffect(owner, following) {
        if (following) owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            LogBuffer.revision.collect {
                logs = LogBuffer.getLogs()
                delay(180)
            }
        }
    }
    LaunchedEffect(rows.lastOrNull(), following, errorsOnly) {
        if (following && rows.isNotEmpty()) list.scrollToItem(rows.lastIndex)
    }

    CommonScaffold(
        title = "日志",
        titleContent = {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("日志", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                IconButton(onClick = { logs = LogBuffer.getLogs(); following = true }) {
                    Icon(Icons.Rounded.Refresh, "刷新")
                }
                IconButton(
                    enabled = rows.isNotEmpty(),
                    onClick = {
                        clipboard.copy(rows.joinToString("\n") { it.formatted })
                        toast.showAsync("已复制 ${rows.size} 条日志")
                    }
                ) { Icon(Icons.Rounded.ContentCopy, "复制当前日志") }
                IconButton(enabled = rows.isNotEmpty(), onClick = { exporter.launch("JMNext-logs.txt") }) {
                    Icon(Icons.Rounded.FileDownload, "导出当前日志")
                }
                IconButton(enabled = logs.isNotEmpty(), onClick = { confirm = true }, modifier = Modifier.particleBurst(burst)) {
                    Icon(Icons.Rounded.DeleteSweep, "清空日志")
                }
            }
        }
    ) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(!errorsOnly, onClick = { errorsOnly = false }, label = { Text("全部 · ${logs.size}") })
                FilterChip(errorsOnly, onClick = { errorsOnly = true }, label = { Text("错误 · ${logs.count { it.level == "E" }}") })
                TextButton(onClick = { following = !following }, modifier = Modifier.jellyPress()) {
                    Icon(if (following) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null, Modifier.size(18.dp))
                    Text(if (following) "暂停" else "继续")
                }
            }
            LazyColumn(
                state = list, modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp)
            ) {
                if (rows.isEmpty()) item {
                    Text(
                        if (errorsOnly) "没有错误记录" else "暂无日志",
                        modifier = Modifier.padding(vertical = 24.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                items(rows) { entry -> LogItem(entry) }
            }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false }, title = { Text("清空全部日志？") },
        confirmButton = {
            TextButton(onClick = { LogBuffer.clear(); logs = emptyList(); burst++; confirm = false }) {
                Text("清空", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } }
    )
}

@Composable
private fun LogItem(entry: LogEntry) {
    val tint = if (entry.level == "E") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("${entry.timestamp}   ${entry.level} · ${entry.tag}", color = tint, style = MaterialTheme.typography.labelMedium)
        SelectionContainer {
            Text(
                entry.message,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
    HorizontalDivider(thickness = Dp.Hairline, color = MaterialTheme.colorScheme.outlineVariant)
}
