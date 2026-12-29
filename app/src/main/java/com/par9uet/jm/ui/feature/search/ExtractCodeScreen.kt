package com.par9uet.jm.ui.feature.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.par9uet.jm.ui.component.rememberClipboard
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.par9uet.jm.core.designsystem.liquid.jellyPress
import com.par9uet.jm.core.designsystem.liquid.lightSweep
import com.par9uet.jm.core.model.Comic
import com.par9uet.jm.data.network.model.NetWorkResult
import com.par9uet.jm.data.repository.ComicRepository
import com.par9uet.jm.data.repository.nativecore.NativeCore
import com.par9uet.jm.navigation.LocalMainNavController
import com.par9uet.jm.ui.component.ComicCoverImage
import com.par9uet.jm.ui.component.CommonScaffold
import com.par9uet.jm.ui.component.InfoHint
import org.koin.compose.getKoin

/** Manual extraction intentionally joins separated digits; clipboard auto-detection does not. */
@Composable
fun ExtractCodeScreen(comicRepository: ComicRepository = getKoin().get()) {
    val nav = LocalMainNavController.current
    val clipboard = rememberClipboard()
    val focus = LocalFocusManager.current
    var text by rememberSaveable { mutableStateOf("") }
    var requested by rememberSaveable { mutableStateOf<Int?>(null) }
    var preview by remember { mutableStateOf<Comic?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val id = remember(text) { if (text.isBlank()) null else NativeCore.extractId(text, manual = true) }
    val loading = requested != null && preview == null

    fun extract(value: String) {
        text = value
        val number = NativeCore.extractId(value, manual = true)
        if (number != null && number == requested && preview != null) {
            focus.clearFocus()
            return
        }
        preview = null
        error = when {
            value.isBlank() -> "剪贴板里没有文字"
            number == null -> "未识别到有效编号"
            else -> null
        }
        requested = number
        if (number != null) focus.clearFocus()
    }

    LaunchedEffect(requested) {
        val code = requested ?: return@LaunchedEffect
        when (val result = comicRepository.getComicDetail(code)) {
            is NetWorkResult.Success -> preview = result.data
            is NetWorkResult.Error -> {
                error = result.message
                requested = null
            }
        }
    }
    CommonScaffold("提取编号", titleContent = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("提取编号", style = MaterialTheme.typography.titleLarge)
            InfoHint("按出现顺序合并所有数字。例如 12、3、456 会得到 JM123456。")
        }
    }) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(
                modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth().imePadding()
                    .verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        text = it
                        preview = null
                        requested = null
                        error = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 4, maxLines = 7,
                    placeholder = { Text("输入或粘贴文字") },
                    supportingText = { Text(error ?: id?.let { "JM$it" }.orEmpty()) },
                    isError = error != null,
                    shape = MaterialTheme.shapes.large,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(
                        onClick = { extract(clipboard.read()) },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).jellyPress(),
                        enabled = !loading,
                    ) {
                        Icon(Icons.Rounded.ContentPaste, null, Modifier.size(19.dp))
                        Text("粘贴", Modifier.padding(start = 7.dp))
                    }
                    Button(
                        onClick = { extract(text) },
                        enabled = text.isNotBlank() && !loading,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).jellyPress().lightSweep(loading),
                    ) {
                        Icon(Icons.Rounded.Search, null, Modifier.size(19.dp))
                        Text(if (loading) "查询中" else "提取", Modifier.padding(start = 7.dp))
                    }
                }
                preview?.let { comic ->
                    Surface(
                        onClick = { nav.navigate("comicDetail/${comic.id}") { launchSingleTop = true } },
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth().jellyPress(),
                    ) {
                        Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(15.dp)) {
                            ComicCoverImage(comic, Modifier.width(92.dp))
                            Column(
                                Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Text(comic.name, style = MaterialTheme.typography.titleMedium,
                                    maxLines = 3, overflow = TextOverflow.Ellipsis)
                                if (comic.authorList.isNotEmpty()) Text(
                                    comic.authorList.joinToString("、"),
                                    style = MaterialTheme.typography.bodySmall, maxLines = 2,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (comic.tagList.isNotEmpty()) Text(
                                    comic.tagList.take(6).joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall, maxLines = 2,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text("查看详情", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }
            }
        }
    }
}
