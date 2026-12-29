package com.par9uet.jm.ui.feature.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BookmarkRemove
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.par9uet.jm.core.designsystem.liquid.*
import com.par9uet.jm.core.model.BlockForm
import com.par9uet.jm.data.network.model.NetWorkResult
import com.par9uet.jm.data.repository.UserRepository
import kotlinx.coroutines.launch
import org.koin.compose.getKoin

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AccountTagsSheet(onDismiss: () -> Unit) {
    val repository = getKoin().get<UserRepository>()
    var blocked by remember { mutableStateOf(false) }
    var writing by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val state = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { it != SheetValue.Hidden || !writing }
    )
    ModalBottomSheet(
        onDismissRequest = { if (!writing) onDismiss() },
        sheetState = state,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            Modifier.fillMaxSize().imePadding().padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("账号标签", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                IconButton(enabled = !writing, onClick = onDismiss) { Icon(Icons.Rounded.Close, "关闭") }
            }
            PrimaryTabRow(selectedTabIndex = if (blocked) 1 else 0, containerColor = Color.Transparent) {
                Tab(
                    selected = !blocked, enabled = !writing,
                    onClick = { blocked = false }, text = { Text("收藏标签") }
                )
                Tab(
                    selected = blocked, enabled = !writing,
                    onClick = { focus.clearFocus(); blocked = true }, text = { Text("账号屏蔽") }
                )
            }
            if (blocked) AccountBlocks(repository, writing) { writing = it }
            else AccountBookmarks(repository, writing) { writing = it }
        }
    }
}

@Composable
private fun ColumnScope.AccountBookmarks(repository: UserRepository, writing: Boolean, setWriting: (Boolean) -> Unit) {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var input by remember { mutableStateOf("") }
    var tags by remember { mutableStateOf<List<String>?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var removal by remember { mutableStateOf<String?>(null) }
    val clean = input.trim()
    val invalid = ',' in clean || '，' in clean
    val duplicate = tags?.any { it.equals(clean, true) } == true
    val addable = clean.isNotBlank() && !invalid && !duplicate && !writing && !loading && tags != null

    LaunchedEffect(revision) {
        loading = true
        error = null
        when (val result = repository.favoriteTags()) {
            is NetWorkResult.Error -> error = result.message
            is NetWorkResult.Success -> tags = result.data.distinct()
        }
        loading = false
    }
    fun update(tag: String, add: Boolean) {
        if (writing || loading || tag.isBlank() || ',' in tag) return
        setWriting(true)
        focus.clearFocus()
        scope.launch {
            try {
                when (val result = repository.changeFavoriteTag(tag, add)) {
                    is NetWorkResult.Error -> error = result.message
                    is NetWorkResult.Success -> {
                        error = null
                        tags = if (add) listOf(tag) + tags.orEmpty() else tags.orEmpty() - tag
                        if (add) input = ""
                    }
                }
            } finally {
                setWriting(false)
            }
        }
    }
    OutlinedTextField(
        input, onValueChange = { input = it }, modifier = Modifier.fillMaxWidth().lightSweep(writing, 16.dp),
        readOnly = writing, singleLine = true, shape = MaterialTheme.shapes.large,
        label = { Text("添加标签") },
        isError = invalid || duplicate,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { if (addable) update(clean, true) }),
        trailingIcon = {
            IconButton(onClick = { update(clean, true) }, enabled = addable) { Icon(Icons.Rounded.Add, "添加收藏标签") }
        }
    )
    if (invalid || duplicate) Text(
        if (duplicate) "已收藏" else "一次只能添加一个标签",
        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall
    )
    if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
    error?.let { msg -> RefreshPrompt(msg) { revision++ } }
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(bottom = 22.dp)) {
        if (tags?.isEmpty() == true) item { Text("暂无收藏标签", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        items(tags.orEmpty(), key = { it }) { tag ->
            Row(Modifier.fillMaxWidth().heightIn(min = 54.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(tag, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                IconButton(
                    onClick = { removal = tag }, enabled = !writing && !loading && ',' !in tag,
                    modifier = Modifier.jellyPress()
                ) { Icon(Icons.Rounded.BookmarkRemove, "取消收藏 $tag", tint = MaterialTheme.colorScheme.primary) }
            }
            HorizontalDivider(thickness = .5.dp)
        }
    }
    removal?.let { tag ->
        AlertDialog(
            onDismissRequest = { removal = null },
            title = { Text("取消收藏「$tag」？") },
            confirmButton = { TextButton(onClick = { removal = null; update(tag, false) }) { Text("取消收藏") } },
            dismissButton = { TextButton(onClick = { removal = null }) { Text("保留") } }
        )
    }
}

@Composable
private fun RefreshPrompt(message: String, refresh: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(message, Modifier.weight(1f), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = refresh) { Text("重新读取") }
    }
}

@Composable
private fun ColumnScope.AccountBlocks(repository: UserRepository, writing: Boolean, setWriting: (Boolean) -> Unit) {
    var form by remember { mutableStateOf<BlockForm?>(null) }
    var choices by remember { mutableStateOf<Set<String>>(emptySet()) }
    var revision by remember { mutableIntStateOf(0) }
    var failure by remember { mutableStateOf<String?>(null) }
    var success by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var confirm by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(revision) {
        loading = true
        failure = null
        when (val result = repository.blockedTags()) {
            is NetWorkResult.Success -> {
                form = result.data
                choices = result.data.saved.toSet()
            }
            is NetWorkResult.Error -> failure = result.message
        }
        loading = false
    }
    if (success) Text("已提交", color = MaterialTheme.colorScheme.primary)
    if (loading || writing) LinearProgressIndicator(Modifier.fillMaxWidth())
    failure?.let { error -> RefreshPrompt(error) { revision++ } }
    val data = form ?: return
    val editable = data.editable && data.unlocked
    val original = remember(data) { data.saved.toSet() }
    val labels = remember(data) {
        // 服务端已保存的标签可能不在本次选项里。完整替换时不可隐式移除它们。
        val entries = data.options.associate { it.tag to it.label.ifBlank { it.tag } }.toMutableMap()
        data.saved.forEach { entries.putIfAbsent(it, it) }
        entries
    }
    val canEdit = editable && !writing && !loading && failure == null
    val canSubmit = canEdit && choices != original
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            Text(
                if (editable) "已选 ${choices.size} 项" else data.lockReason.ifBlank { "当前账号暂不可修改" },
                style = MaterialTheme.typography.titleMedium
            )
            val limit = if (editable) data.confirmNextPreview else data.nextEditableAt
            if (limit.isNotBlank()) Text(
                if (editable) limit else "下次可编辑：$limit",
                Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium
            )
            if (!editable && labels.isEmpty()) Text("暂无屏蔽记录", Modifier.padding(vertical = 10.dp))
        }
        items(labels.entries.toList(), key = { it.key }) { (key, label) ->
            val selected = key in choices
            Row(
                modifier = Modifier.fillMaxWidth().toggleable(selected, enabled = canEdit, role = Role.Checkbox) {
                    choices = if (it) choices + key else choices - key
                }.heightIn(min = 54.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                Checkbox(checked = selected, enabled = canEdit, onCheckedChange = null)
            }
        }
    }
    if (editable) {
        Button(
            onClick = { confirm = true },
            enabled = canSubmit,
            modifier = Modifier.fillMaxWidth().padding(bottom = 18.dp).heightIn(min = 52.dp).jellyPress()
        ) { Text(if (choices.isEmpty()) "清空账号屏蔽" else "保存屏蔽设置") }
    }
    if (confirm && canSubmit) {
        val toSave = choices.toList()
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(if (toSave.isEmpty()) "清空账号屏蔽？" else "替换账号屏蔽设置？") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        if (toSave.isEmpty()) "将移除账号全部 ${original.size} 个屏蔽标签。"
                        else "仅保留以下 ${toSave.size} 个标签，其余将解除屏蔽："
                    )
                    if (toSave.isNotEmpty()) Text(toSave.joinToString("、") { labels[it] ?: it })
                    Text("保存可能消耗一次修改机会并进入冷却期。", color = MaterialTheme.colorScheme.error)
                    if (data.confirmNextPreview.isNotBlank()) Text(data.confirmNextPreview)
                    if (data.nextEditableAt.isNotBlank()) Text("下次可编辑：${data.nextEditableAt}")
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (!confirm) return@TextButton
                    confirm = false
                    setWriting(true)
                    scope.launch {
                        try {
                            when (val result = repository.setBlockedTags(toSave)) {
                                is NetWorkResult.Error -> failure = result.message
                                is NetWorkResult.Success -> {
                                    success = true
                                    form = null
                                    revision++
                                }
                            }
                        } finally {
                            setWriting(false)
                        }
                    }
                }) { Text(if (toSave.isEmpty()) "确认清空" else "确认替换") }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } }
        )
    }
}
