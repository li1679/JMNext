package com.par9uet.jm.ui.feature.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.par9uet.jm.core.designsystem.liquid.*
import com.par9uet.jm.data.repository.nativecore.NativeCore
import com.par9uet.jm.domain.store.UserManager
import org.koin.compose.getKoin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 只在用户打开线路信息时进行诊断。刷新是用户主动发起的重新选线。 */
@Composable
internal fun ConnectionPanel(userManager: UserManager = getKoin().get()) {
    var request by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var info by remember { mutableStateOf("") }
    var failure by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(request) {
        loading = true
        failure = null
        try {
            info = withContext(Dispatchers.IO) {
                if (request == 0) NativeCore.connectionInfo() else userManager.reconnect()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = e.message?.takeIf { it.isNotBlank() } ?: "连接失败，请稍后重试"
        } finally {
            loading = false
        }
    }
    Column(
        Modifier.fillMaxWidth().lightSweep(loading, 18.dp).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            when {
                loading -> CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                failure != null -> Icon(Icons.Rounded.CloudOff, null, tint = MaterialTheme.colorScheme.error)
                else -> Icon(Icons.Rounded.CloudDone, null, tint = MaterialTheme.colorScheme.primary)
            }
            Text(
                when {
                    loading -> "检测中…"
                    failure != null -> "连接失败"
                    else -> "已连接"
                },
                style = MaterialTheme.typography.titleMedium
            )
        }
        if (!loading) {
            Text(
                failure ?: info,
                style = MaterialTheme.typography.bodyMedium,
                color = if (failure == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error
            )
            FilledTonalButton(
                onClick = { request++ },
                modifier = Modifier.align(Alignment.End).jellyPress()
            ) {
                Icon(Icons.Rounded.Refresh, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("重新选线")
            }
        }
    }
}
