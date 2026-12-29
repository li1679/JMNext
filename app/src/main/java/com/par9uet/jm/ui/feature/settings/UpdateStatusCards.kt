package com.par9uet.jm.ui.feature.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.par9uet.jm.core.designsystem.liquid.*

@Composable
internal fun InstallCard(version: String, onInstall: () -> Unit) {
    Button(onClick = onInstall, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).jellyPress()) {
        Icon(Icons.Rounded.SystemUpdate, null, Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text("安装 ${version.removePrefix("v")}")
    }
}

@Composable
internal fun CurrentVersionCard(appIcon: android.graphics.Bitmap?, appVersion: String, versionCode: String) {
    Row(
        Modifier.fillMaxWidth().liquidGlass(26.dp).padding(20.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        if (appIcon != null) Image(
            appIcon.asImageBitmap(), null, Modifier.size(64.dp).clip(MaterialTheme.shapes.large)
        )
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("JMNext", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(
                "v$appVersion ($versionCode)", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
internal fun UpdateStatusCard(
    updateState: UpdateState,
    onRetry: () -> Unit,
    onViewRelease: () -> Unit,
    onOpenReleases: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth().lightSweep(updateState == UpdateState.Checking),
        shape = MaterialTheme.shapes.extraLarge, color = colors.surface
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when (updateState) {
                UpdateState.Idle, UpdateState.Checking -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text("正在检查更新…", style = MaterialTheme.typography.titleMedium)
                    }
                }
                is UpdateState.Success -> {
                    Text(
                        if (updateState.hasUpdate) "发现新版本 ${updateState.release.version}" else "已是最新版本",
                        style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold
                    )
                    FilledTonalButton(onClick = onViewRelease, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).jellyPress()) {
                        Text("更新说明")
                    }
                }
                is UpdateState.Error -> {
                    Text("检查失败", color = colors.error, style = MaterialTheme.typography.titleMedium)
                    Text(updateState.message, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = onOpenReleases) { Text("打开 GitHub 发布页") }
                }
            }
            if (updateState !is UpdateState.Checking) TextButton(
                onClick = onRetry, modifier = Modifier.align(Alignment.CenterHorizontally).jellyPress()
            ) {
                Icon(Icons.Rounded.Refresh, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("重新检查")
            }
        }
    }
}
