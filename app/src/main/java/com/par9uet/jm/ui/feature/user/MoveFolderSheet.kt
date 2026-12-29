package com.par9uet.jm.ui.feature.user

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.par9uet.jm.core.designsystem.liquid.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MoveFolderSheet(
    folders: Map<String, String>,
    currentFolderId: Int?,
    onMove: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val available = remember(folders, currentFolderId) {
        folders.filterKeys { it != "0" && it.toIntOrNull() != currentFolderId }
    }
    var selected by remember(available) { mutableStateOf<String?>(null) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("移动到收藏夹", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            if (available.isEmpty()) {
                Text(
                    "暂无其他收藏夹",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 18.dp)
                )
            } else {
                LazyColumn(Modifier.weight(1f, fill = false).selectableGroup()) {
                    items(available.entries.toList(), key = { it.key }) { (id, title) ->
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .selectable(selected == id, role = Role.RadioButton) { selected = id }
                                .heightIn(min = 56.dp).padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(Icons.Rounded.Folder, null, tint = MaterialTheme.colorScheme.primary)
                            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                            RadioButton(selected = selected == id, onClick = null)
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(onClick = onDismiss, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("取消") }
                Button(
                    onClick = { selected?.let(onMove) }, enabled = selected != null,
                    modifier = Modifier.weight(1.5f).heightIn(min = 48.dp).jellyPress()
                ) { Text("移动") }
            }
        }
    }
}

