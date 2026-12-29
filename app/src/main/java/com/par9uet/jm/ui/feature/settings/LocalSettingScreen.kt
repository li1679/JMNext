package com.par9uet.jm.ui.feature.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.par9uet.jm.R
import com.par9uet.jm.core.designsystem.component.SelectDialog
import com.par9uet.jm.core.designsystem.component.SelectOption
import com.par9uet.jm.core.designsystem.liquid.*
import com.par9uet.jm.core.model.*
import com.par9uet.jm.data.storage.LocalSettingManager
import com.par9uet.jm.navigation.LocalMainNavController
import com.par9uet.jm.ui.component.CommonScaffold
import org.koin.compose.getKoin
import kotlin.math.roundToInt

private enum class Panel { Theme, Icon, Layout, Prefetch, ReadMode, TapMode, Notification, Decode, Source }

private val themeLabels = mapOf("auto" to "跟随系统", "light" to "日间模式", "dark" to "夜间模式")
private val readingModes = mapOf("scroll" to "卷轴滚动", "page" to "翻页", "tap" to "点击翻页")
private val tapModes = mapOf("default" to "默认区域", "side" to "左右两侧")
private val notificationLabels = mapOf("named" to "显示作品名称", "private" to "隐藏作品名称", "off" to "关闭通知")
private val prefetchLabels = (0..6).associate { it.toString() to if (it == 0) "关闭" else "$it 张" }
private val decodeLabels = (1..4).associate { it.toString() to if (it == 2) "2 张（推荐）" else "$it 张" }

private fun LocalSetting.notificationMode() = when {
    !showComicCacheNotification -> "off"
    showComicCacheNotificationName -> "named"
    else -> "private"
}

private fun LocalSetting.lockDescription() = when {
    !appLockEnabled -> "未开启"
    appLockUnlockMode == APP_LOCK_UNLOCK_MODE_BOTH -> "数字密码与图案"
    appLockUnlockMode == APP_LOCK_TYPE_PATTERN -> "图案"
    else -> "数字密码"
}

private fun gridColumnsText(columns: Int): String = if (columns == 0) "自适应" else "$columns 列"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocalSettingScreen(
    localSettingManager: LocalSettingManager = getKoin().get()
) {
    val nav = LocalMainNavController.current
    val current by localSettingManager.localSettingState.collectAsStateWithLifecycle()
    var panel by rememberSaveable { mutableStateOf<Panel?>(null) }
    val grid = listOf(current.homeGridColumns, current.collectGridColumns, current.downloadGridColumns,
        current.historyGridColumns, current.searchGridColumns)
    fun open(route: String) { nav.navigate(route) { launchSingleTop = true } }
    fun close() { panel = null }

    CommonScaffold(title = "设置") {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                modifier = Modifier.widthIn(max = 720.dp).fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(22.dp)
            ) {
                item {
                    SettingsSection("外观") {
                        SettingsRow(Icons.Rounded.DarkMode, "主题", themeLabels[current.theme].orEmpty()) {
                            panel = Panel.Theme
                        }
                        SettingsRow(Icons.Rounded.Palette, "调色板", presetLabel(current.colorPalettePreset)) {
                            open("colorPalette")
                        }
                        SettingsRow(Icons.Rounded.Image, "图标伪装", LauncherDisguise.fromId(current.launcherDisguise).label) {
                            panel = Panel.Icon
                        }
                        SettingsRow(
                            Icons.Rounded.GridView, "网格列数",
                            if (grid.distinct().size == 1) gridColumnsText(grid.first()) else "自定义"
                        ) { panel = Panel.Layout }
                    }
                }
                item {
                    SettingsSection("阅读") {
                        SettingsRow(Icons.AutoMirrored.Rounded.MenuBook, "阅读模式", readingModes[current.readMode].orEmpty()) {
                            panel = Panel.ReadMode
                        }
                        SettingsRow(Icons.Rounded.TouchApp, "点击翻页", tapModes[current.readTapMode].orEmpty()) {
                            panel = Panel.TapMode
                        }
                        SettingsRow(Icons.Rounded.Tune, "图片预加载", prefetchLabels[current.prefetchCount.toString()].orEmpty()) {
                            panel = Panel.Prefetch
                        }
                        SettingsRow(Icons.Rounded.Memory, "并发解码", "${current.readDecodeConcurrency} 张") {
                            panel = Panel.Decode
                        }
                        SettingsRow(Icons.Rounded.FilterAlt, "标签管理") { open("blockedTags") }
                    }
                }
                item {
                    SettingsSection("隐私与通知") {
                        SettingsRow(Icons.Rounded.Lock, "应用锁", current.lockDescription()) { open("appLockSetting") }
                        SettingsSwitchRow(
                            Icons.Rounded.ContentPaste, "自动识别剪贴板编号",
                            current.clipboardAutoDetectEnabled, localSettingManager::updateClipboardAutoDetectEnabled
                        )
                        SettingsRow(Icons.Rounded.Notifications, "下载通知", notificationLabels[current.notificationMode()].orEmpty()) {
                            panel = Panel.Notification
                        }
                        SettingsSwitchRow(
                            Icons.Rounded.EventAvailable, "启动时自动签到",
                            current.autoSignInEnabled, localSettingManager::updateAutoSignInEnabled
                        )
                    }
                }
                item {
                    SettingsSection("数据") {
                        SettingsRow(Icons.Rounded.Api, "数据源", "自动选线") { panel = Panel.Source }
                        SettingsRow(Icons.Rounded.CleaningServices, "缓存清理") { open("cacheCleanup") }
                        SettingsRow(Icons.Rounded.CloudSync, "备份与恢复") { open("backupRestore") }
                    }
                }
                item {
                    SettingsSection("应用") {
                        SettingsRow(Icons.Rounded.BugReport, "查看日志") { open("logViewer") }
                        SettingsRow(Icons.Rounded.SystemUpdate, "检查更新") { open("checkUpdate") }
                        SettingsRow(Icons.Rounded.Info, "关于 JMNext") { open("about") }
                    }
                }
            }
        }
        when (panel) {
            null -> Unit
            Panel.Layout -> GridDialog(grid, ::close) { sizes ->
                localSettingManager.setGridColumns(sizes[0], sizes[1], sizes[2], sizes[3], sizes[4])
                close()
            }
            Panel.Icon -> LauncherDialog(LauncherDisguise.fromId(current.launcherDisguise), ::close) {
                localSettingManager.updateLauncherDisguise(it.id)
                close()
            }
            Panel.Source -> ModalBottomSheet(
                onDismissRequest = ::close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ) {
                Column(Modifier.padding(horizontal = 18.dp, vertical = 6.dp).verticalScroll(rememberScrollState())) {
                    ConnectionPanel()
                }
            }
            else -> ChoicePanel(requireNotNull(panel), current, localSettingManager, ::close)
        }
    }
}

@Composable
private fun ChoicePanel(panel: Panel, value: LocalSetting, settings: LocalSettingManager, close: () -> Unit) {
    val (title, selected, choices) = when (panel) {
        Panel.Theme -> Triple("主题", value.theme, themeLabels.filterKeys { it in value.themeList })
        Panel.ReadMode -> Triple("阅读模式", value.readMode, readingModes)
        Panel.TapMode -> Triple("点击翻页", value.readTapMode, tapModes)
        Panel.Prefetch -> Triple("图片预加载", value.prefetchCount.toString(), prefetchLabels)
        Panel.Decode -> Triple("同时解码图片数", value.readDecodeConcurrency.toString(), decodeLabels)
        Panel.Notification -> Triple("下载通知", value.notificationMode(), notificationLabels)
        else -> return
    }
    SelectDialog(
        title = title, value = selected, selectOptionList = choices.map { (key, label) -> SelectOption(label, key) },
        mirrorSelection = panel == Panel.Theme,
        onSelect = { result ->
            when (panel) {
                Panel.Theme -> settings.updateTheme(result)
                Panel.ReadMode -> settings.updateReadMode(result)
                Panel.TapMode -> settings.updateReadTapMode(result)
                Panel.Prefetch -> settings.updatePrefetchCount(result)
                Panel.Decode -> settings.updateReadDecodeConcurrency(result.toInt())
                Panel.Notification -> settings.updateNotificationSettings(show = result != "off", showName = result == "named")
            }
            close()
        },
        onDismissRequest = close
    )
}

@Composable
private fun LauncherDialog(current: LauncherDisguise, close: () -> Unit, commit: (LauncherDisguise) -> Unit) {
    var selection by rememberSaveable { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = close, title = { Text("选择桌面图标") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                LauncherDisguise.entries.forEach { icon ->
                    Row(
                        modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
                            .selectable(selection == icon, role = Role.RadioButton, onClick = { selection = icon })
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        val resource = when (icon) {
                            LauncherDisguise.Default -> R.drawable.app_logo
                            LauncherDisguise.SystemTools -> R.drawable.ic_launcher_system_tools
                            LauncherDisguise.Gallery -> R.drawable.ic_launcher_gallery
                        }
                        Image(painterResource(resource), null, Modifier.size(44.dp).clip(MaterialTheme.shapes.medium))
                        Text(icon.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                        RadioButton(selected = selection == icon, onClick = null)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { commit(selection) }, enabled = selection != current) { Text("应用") } },
        dismissButton = { TextButton(onClick = close) { Text("取消") } }
    )
}

@Composable
private fun GridDialog(current: List<Int>, close: () -> Unit, commit: (List<Int>) -> Unit) {
    var sizes by remember { mutableStateOf(current) }
    val names = listOf("首页", "收藏", "下载", "历史", "搜索")
    AlertDialog(
        onDismissRequest = close, title = { Text("网格列数") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                names.forEachIndexed { index, title ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                        Text(gridColumnsText(sizes[index]), color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.labelLarge)
                    }
                    Slider(
                        value = sizes[index].toFloat(),
                        onValueChange = { position ->
                            val n = position.roundToInt()
                            if (n != sizes[index]) sizes = sizes.toMutableList().apply { set(index, n) }
                        },
                        valueRange = 0f..6f, steps = 5
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = { commit(sizes) }) { Text("应用") } },
        dismissButton = { TextButton(onClick = close) { Text("取消") } }
    )
}

@Composable
internal fun SettingsSection(title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        if (title != null) Text(title, Modifier.padding(horizontal = 6.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surface) {
            Column(content = content)
        }
    }
}

@Composable
internal fun SettingsRow(icon: ImageVector, title: String, value: String = "", onClick: () -> Unit) {
    SettingRowContent(icon, title, "", Modifier.clickable(onClick = onClick), value = value) {
        Icon(Icons.Rounded.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun SettingsSwitchRow(
    icon: ImageVector, title: String, value: Boolean, onCheckedChange: (Boolean) -> Unit,
    description: String = "", enabled: Boolean = true,
) {
    SettingRowContent(
        icon, title, description, Modifier.toggleable(value, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
    ) {
        Switch(checked = value, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun SettingRowContent(
    icon: ImageVector, title: String, subtitle: String, modifier: Modifier, value: String = "",
    accessory: @Composable () -> Unit
) {
    val stacked = value.isNotEmpty() && androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.2f
    val secondary = if (stacked) value else subtitle
    ListItem(
        modifier = modifier.heightIn(min = 56.dp),
        leadingContent = { Icon(icon, null, Modifier.size(23.dp), tint = MaterialTheme.colorScheme.primary) },
        headlineContent = { Text(title, style = MaterialTheme.typography.bodyLarge) },
        supportingContent = if (secondary.isNotBlank()) {
            { Text(secondary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        } else null,
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                if (!stacked && value.isNotEmpty()) Text(
                    value, modifier = Modifier.widthIn(max = 112.dp), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                accessory()
            }
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    )
}
