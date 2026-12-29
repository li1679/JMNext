package com.par9uet.jm.ui.feature.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.par9uet.jm.core.common.normalizeBlockedTagList
import com.par9uet.jm.core.designsystem.liquid.*
import com.par9uet.jm.core.model.BlockedTagTemplate
import com.par9uet.jm.data.storage.LocalSettingManager
import com.par9uet.jm.domain.store.UserManager
import com.par9uet.jm.navigation.LocalMainNavController
import com.par9uet.jm.ui.component.CommonScaffold
import org.koin.compose.getKoin

@Composable
fun BlockedTagsScreen(localSettingManager: LocalSettingManager = getKoin().get()) {
    val settings by localSettingManager.localSettingState.collectAsStateWithLifecycle()
    val templates = settings.blockedTagTemplateList
    val account by getKoin().get<UserManager>().userState.collectAsStateWithLifecycle()
    val uid = account.data?.id ?: 0
    val nav = LocalMainNavController.current
    var online by remember(uid) { mutableStateOf(false) }
    var edit by rememberSaveable { mutableStateOf<Int?>(null) }
    var remove by remember { mutableStateOf<Int?>(null) }
    var burst by remember { mutableIntStateOf(0) }
    CommonScaffold(
        title = "标签管理",
        titleContent = {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("本地排除模板", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f).particleBurst(burst))
                TextButton(
                    onClick = {
                        if (uid > 0) online = true
                        else nav.navigate("login") { launchSingleTop = true }
                    },
                    modifier = Modifier.jellyPress()
                ) {
                    Icon(Icons.Rounded.CloudSync, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("账号标签")
                }
            }
        },
        bottomBar = {
            Box(
                modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp),
                contentAlignment = Alignment.Center
            ) {
                Button(
                    onClick = { edit = -1 },
                    modifier = Modifier.widthIn(max = 580.dp).fillMaxWidth().heightIn(min = 52.dp).jellyPress()
                ) {
                    Icon(Icons.Rounded.Add, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("新建模板")
                }
            }
        }
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                modifier = Modifier.widthIn(max = 620.dp).fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                if (templates.isEmpty()) item {
                    Box(Modifier.fillParentMaxSize(), contentAlignment = Alignment.Center) {
                        Text("暂无本地模板", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                itemsIndexed(templates) { index, template ->
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    template.name, style = MaterialTheme.typography.titleMedium,
                                    modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis
                                )
                                IconButton(onClick = { edit = index }, modifier = Modifier.jellyPress()) {
                                    Icon(Icons.Rounded.Edit, "编辑 ${template.name}")
                                }
                                IconButton(onClick = { remove = index }, modifier = Modifier.jellyPress()) {
                                    Icon(Icons.Rounded.Delete, "删除 ${template.name}", tint = MaterialTheme.colorScheme.error)
                                }
                            }
                            Text(
                                template.tagList.joinToString("  ·  "), color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                }
            }
        }
    }
    if (online && uid > 0) key(uid) { AccountTagsSheet(onDismiss = { online = false }) }
    edit?.let { index ->
        Editor(
            templates.getOrNull(index), onCancel = { edit = null },
            onSave = { name, tags ->
                localSettingManager.saveBlockedTagTemplate(
                    index.takeIf { it >= 0 }, name.ifBlank { "排除模板 ${templates.size + 1}" }, tags
                )
                edit = null
            }
        )
    }
    remove?.let { index ->
        val entry = templates.getOrNull(index) ?: return@let
        AlertDialog(
            onDismissRequest = { remove = null },
            title = { Text("删除「${entry.name}」？") },
            text = { Text("将移除模板中的 ${entry.tagList.size} 个标签。") },
            confirmButton = {
                TextButton(onClick = {
                    localSettingManager.removeBlockedTagTemplate(index)
                    remove = null
                    burst++
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { remove = null }) { Text("取消") } }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Editor(
    template: BlockedTagTemplate?, onCancel: () -> Unit, onSave: (String, List<String>) -> Unit
) {
    var name by rememberSaveable { mutableStateOf(template?.name.orEmpty()) }
    var tags by rememberSaveable { mutableStateOf(template?.tagList.orEmpty()) }
    var input by rememberSaveable { mutableStateOf("") }
    val newTags = remember(input) { input.split(',', '，', '、', '\n').map { it.trim() }.filter(String::isNotBlank) }
    fun add() {
        tags = normalizeBlockedTagList(tags + newTags)
        input = ""
    }
    ModalBottomSheet(
        onDismissRequest = onCancel,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(Modifier.fillMaxWidth().imePadding().padding(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                if (template == null) "新建排除模板" else "编辑排除模板",
                style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold
            )
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedTextField(
                    value = name, onValueChange = { name = it }, modifier = Modifier.fillMaxWidth(),
                    label = { Text("模板名称") }, shape = MaterialTheme.shapes.medium, singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next)
                )
                OutlinedTextField(
                    value = input, onValueChange = { input = it }, modifier = Modifier.fillMaxWidth(),
                    label = { Text("添加标签") }, placeholder = { Text("多个标签用逗号隔开") },
                    shape = MaterialTheme.shapes.medium, singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { add() }),
                    trailingIcon = {
                        IconButton(onClick = ::add, enabled = newTags.isNotEmpty()) { Icon(Icons.Rounded.Add, "加入模板") }
                    }
                )
                if (tags.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    tags.forEach { tag ->
                        key(tag) {
                            InputChip(
                                selected = true,
                                onClick = { tags = tags - tag },
                                label = { Text(tag) },
                                trailingIcon = { Icon(Icons.Rounded.Close, "移除 $tag", Modifier.size(16.dp)) }
                            )
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(onClick = onCancel, modifier = Modifier.weight(1f)) { Text("取消") }
                Button(
                    enabled = tags.isNotEmpty() || newTags.isNotEmpty(),
                    onClick = { onSave(name.trim(), normalizeBlockedTagList(tags + newTags)) },
                    modifier = Modifier.weight(1.6f).heightIn(min = 48.dp).jellyPress()
                ) { Text("保存模板") }
            }
        }
    }
}
