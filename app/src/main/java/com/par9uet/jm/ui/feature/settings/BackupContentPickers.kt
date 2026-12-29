package com.par9uet.jm.ui.feature.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Book
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.par9uet.jm.core.designsystem.liquid.*
import com.par9uet.jm.domain.store.BackupContentOptions
import com.par9uet.jm.domain.store.BackupFile
import java.text.DateFormat
import java.util.Date

@Composable
internal fun BackupContentPickerDialog(
    options: BackupContentOptions,
    onChange: (BackupContentOptions) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    ContentPicker(null, options, onChange, onConfirm, onDismiss)
}

@Composable
internal fun RestoreContentPickerDialog(
    backup: BackupFile,
    onConfirm: (BackupContentOptions) -> Unit,
    onDismiss: () -> Unit,
) {
    var options by remember(backup) {
        mutableStateOf(BackupContentOptions(backup.meta.includeLocalSetting, backup.meta.includeComicCache))
    }
    ContentPicker(backup, options, { options = it }, { onConfirm(options) }, onDismiss)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ContentPicker(
    backup: BackupFile?, options: BackupContentOptions, change: (BackupContentOptions) -> Unit,
    confirm: () -> Unit, dismiss: () -> Unit
) {
    val meta = backup?.meta
    BasicAlertDialog(onDismissRequest = dismiss) {
        Column(
            Modifier.widthIn(max = 460.dp).fillMaxWidth().liquidGlass(26.dp).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                if (meta == null) "选择备份内容" else "选择恢复内容",
                style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold
            )
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (meta != null && meta.timestamp > 0L) Text(
                    "备份时间  " + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(meta.timestamp)),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall
                )
                backup?.warning?.let { message ->
                    Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                }
                if (meta == null || meta.includeLocalSetting) ContentToggleRow(
                    Icons.Rounded.Tune, "本地设置",
                    if (meta == null) "不含应用锁密码与图案" else "替换本地偏好，保留本机应用锁",
                    options.includeLocalSetting
                ) { change(options.copy(includeLocalSetting = it)) }
                if (meta == null || meta.includeComicCache) ContentToggleRow(
                    Icons.Rounded.Book, "下载清单",
                    if (meta == null) "仅含目录，不含图片" else "共 ${meta.comicCacheCount} 部，恢复时重新下载",
                    options.includeComicCache
                ) { change(options.copy(includeComicCache = it)) }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = dismiss) { Text("取消") }
                Spacer(Modifier.width(12.dp))
                Button(onClick = confirm, enabled = !options.isEmpty, modifier = Modifier.jellyPress()) {
                    Text(if (meta != null && !options.includeComicCache) "恢复设置" else "下一步")
                }
            }
        }
    }
}

@Composable
private fun ContentToggleRow(
    icon: ImageVector, title: String, subtitle: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (checked) colors.primaryContainer else colors.surface
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox, onValueChange = onCheckedChange)
                .padding(horizontal = 12.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(icon, null, Modifier.size(20.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(subtitle, style = MaterialTheme.typography.bodySmall)
            }
            Checkbox(checked, onCheckedChange = null)
        }
    }
}

