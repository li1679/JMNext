package com.par9uet.jm.ui.feature.settings

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.par9uet.jm.core.common.formatBytes
import com.par9uet.jm.core.designsystem.liquid.*
import com.par9uet.jm.domain.store.AppUpdateDownloadState
import com.par9uet.jm.domain.store.AppUpdateDownloadStatus
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun UpdateDownloadDialog(
    onDismiss: () -> Unit, onPauseResume: () -> Unit, onCancel: () -> Unit,
    onBackground: () -> Unit, downloadState: AppUpdateDownloadState
) {
    val status = downloadState.status
    val paused = status == AppUpdateDownloadStatus.Paused
    val downloading = status == AppUpdateDownloadStatus.Downloading
    val done = status == AppUpdateDownloadStatus.Completed
    val message = when (status) {
        AppUpdateDownloadStatus.Downloading -> "正在下载更新"
        AppUpdateDownloadStatus.Paused -> "下载已暂停"
        AppUpdateDownloadStatus.Completed -> "安装包已就绪"
        AppUpdateDownloadStatus.Canceled -> "下载已取消"
        AppUpdateDownloadStatus.Error -> "下载失败"
        AppUpdateDownloadStatus.Idle -> "等待下载"
    }
    val ratio = if (done) 1f else downloadState.progress.coerceIn(0f, 1f)
    val progress by animateFloatAsState(ratio, tween(200), label = "downloadProgress")
    BasicAlertDialog(onDismissRequest = { if (paused || downloading) onBackground() else onDismiss() }) {
        Column(
            Modifier.fillMaxWidth().lightSweep(downloading, 26.dp).liquidGlass(26.dp)
                .verticalScroll(rememberScrollState()).padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(message, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(downloadState.fileName, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (status == AppUpdateDownloadStatus.Error) {
                Text(downloadState.errorMessage, color = MaterialTheme.colorScheme.error)
            } else if (downloading && downloadState.totalBytes <= 0L) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            }
            FlowRow(
                Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (downloadState.totalBytes > 0 || done) {
                    Text("${(ratio * 100).roundToInt()}%", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                }
                val size = formatBytes(downloadState.downloadedBytes)
                Text(
                    if (downloadState.totalBytes > 0) "$size / ${formatBytes(downloadState.totalBytes)}" else size,
                    style = MaterialTheme.typography.labelMedium
                )
                if (downloading) Text("${formatBytes(downloadState.speedBytesPerSecond)}/s", style = MaterialTheme.typography.labelMedium)
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                if (paused || downloading) {
                    TextButton(onClick = onCancel) { Text("取消下载", color = MaterialTheme.colorScheme.error) }
                    TextButton(onClick = onBackground) { Text("收起") }
                    FilledTonalButton(onClick = onPauseResume, modifier = Modifier.jellyPress()) {
                        Icon(if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (paused) "继续" else "暂停")
                    }
                } else TextButton(onClick = onDismiss) { Text("关闭") }
            }
        }
    }
}

