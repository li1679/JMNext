package com.par9uet.jm.ui.feature.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Gavel
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.par9uet.jm.core.common.*
import com.par9uet.jm.core.designsystem.liquid.*
import com.par9uet.jm.navigation.LocalMainNavController
import com.par9uet.jm.ui.component.CommonScaffold
import org.koin.compose.getKoin

private const val GITHUB_REPO_URL = "https://github.com/li1679/JMNext"

@Composable
fun AboutScreen() {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val nav = LocalMainNavController.current
    val toast = getKoin().get<ToastManager>()
    val icon = remember(context) { loadAppIconBitmap(context)?.asImageBitmap() }
    val version = remember(context) { "v${appVersionName(context)} (${appVersionCode(context)})" }
    fun open(uri: String) {
        try {
            uriHandler.openUri(uri)
        } catch (_: IllegalArgumentException) {
            toast.showAsync("未找到可打开链接的浏览器")
        }
    }
    CommonScaffold(title = "关于") {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 640.dp).fillMaxSize().verticalScroll(rememberScrollState())
                    .padding(start = 16.dp, end = 16.dp, top = 22.dp, bottom = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(22.dp)
            ) {
                Column(
                    Modifier.fillMaxWidth().liquidGlass(26.dp).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (icon != null) Image(icon, "应用图标", Modifier.size(88.dp).clip(MaterialTheme.shapes.extraLarge))
                    Text("JMNext", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                    SelectionContainer { Text(version, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
                SettingsSection {
                    SettingsRow(Icons.Rounded.SystemUpdate, "检查更新") { nav.navigate("checkUpdate") }
                    SettingsRow(Icons.Rounded.Code, "GitHub") { open(GITHUB_REPO_URL) }
                    SettingsRow(Icons.Rounded.Gavel, "开源许可", "GPL-3.0") { open("$GITHUB_REPO_URL/blob/main/LICENSE") }
                }
            }
        }
    }
}
