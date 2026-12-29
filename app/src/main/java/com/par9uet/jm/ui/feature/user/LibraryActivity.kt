package com.par9uet.jm.ui.feature.user

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Drafts
import androidx.compose.material.icons.rounded.Mail
import androidx.compose.material.icons.rounded.Subscriptions
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.par9uet.jm.core.designsystem.liquid.*
import com.par9uet.jm.core.model.Comic
import com.par9uet.jm.core.model.InboxItem
import com.par9uet.jm.data.network.model.NetWorkResult
import com.par9uet.jm.data.repository.UserRepository
import com.par9uet.jm.data.repository.CatalogCursor
import com.par9uet.jm.data.repository.nativecore.NativeCore
import com.par9uet.jm.data.storage.LocalSettingManager
import com.par9uet.jm.domain.store.UserManager
import com.par9uet.jm.navigation.LocalMainNavController
import com.par9uet.jm.ui.component.CommonScaffold
import com.par9uet.jm.ui.component.Comic
import com.par9uet.jm.ui.component.adaptiveComicGridCells
import kotlinx.coroutines.launch
import org.koin.compose.getKoin

@Composable
private fun SignedContent(title: String, content: @Composable (UserRepository) -> Unit) {
    val users = getKoin().get<UserManager>()
    val account by users.userState.collectAsStateWithLifecycle()
    val uid = account.data?.id ?: 0
    val nav = LocalMainNavController.current
    CommonScaffold(title = title) {
        when {
            uid > 0 -> key(uid) { content(getKoin().get()) }
            account.isLoading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Button(onClick = { nav.navigate("login") { launchSingleTop = true } }) { Text("登录后查看") }
            }
        }
    }
}

@Composable
internal fun ListMessage(icon: ImageVector, message: String, retry: (() -> Unit)? = null) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(icon, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
        if (retry != null) FilledTonalButton(onClick = retry, modifier = Modifier.jellyPress()) { Text("重试") }
    }
}

@Composable
fun NotificationScreen() {
    SignedContent("消息通知") { repository -> Inbox(repository) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Inbox(repository: UserRepository) {
    val nav = LocalMainNavController.current
    val scope = rememberCoroutineScope()
    var rows by remember { mutableStateOf<List<InboxItem>>(emptyList()) }
    var refresh by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var failure by remember { mutableStateOf<String?>(null) }
    var changing by remember { mutableStateOf<String?>(null) }
    var onlyUnread by rememberSaveable { mutableStateOf(false) }
    val visible = remember(rows, onlyUnread) { if (onlyUnread) rows.filterNot { it.read } else rows }

    LaunchedEffect(refresh) {
        loading = true
        failure = null
        when (val result = repository.notifications()) {
            is NetWorkResult.Error -> failure = result.message
            is NetWorkResult.Success -> rows = result.data
        }
        loading = false
    }

    fun change(item: InboxItem) {
        if (item.id.isEmpty() || changing != null || loading) return
        changing = item.id
        scope.launch {
            try {
                when (val result = repository.markNotification(item.id, !item.read)) {
                    is NetWorkResult.Error -> failure = result.message
                    is NetWorkResult.Success -> {
                        failure = null
                        rows = rows.map { if (it.id == item.id) it.copy(read = !item.read) else it }
                    }
                }
            } finally {
                changing = null
            }
        }
    }

    PullToRefreshBox(
        isRefreshing = loading && rows.isNotEmpty(),
        onRefresh = { if (changing == null && !loading) refresh++ },
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier.widthIn(max = 700.dp).fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (rows.isNotEmpty()) item(key = "filter") {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilterChip(
                        selected = !onlyUnread, onClick = { onlyUnread = false },
                        label = { Text("全部  ${rows.size}") }
                    )
                    FilterChip(
                        selected = onlyUnread, onClick = { onlyUnread = true },
                        label = { Text("未读  ${rows.count { !it.read }}") }
                    )
                }
            }
            failure?.let { error ->
                item(key = "failure") { ListMessage(Icons.Rounded.Mail, error) { refresh++ } }
            }
            if (loading && rows.isEmpty()) item(key = "load") {
                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            }
            if (!loading && visible.isEmpty() && failure == null) item(key = "empty") {
                ListMessage(Icons.Rounded.Drafts, if (onlyUnread) "没有未读消息" else "暂时没有消息")
            }
            itemsIndexed(visible, key = { index, item -> "message:${item.id}:$index" }) { _, item ->
                var expanded by rememberSaveable(item.id) { mutableStateOf(false) }
                var longText by remember(item.content) { mutableStateOf(false) }
                val busy = changing == item.id
                val colors = MaterialTheme.colorScheme
                Surface(
                    color = if (item.read) colors.surface else colors.primaryContainer.copy(alpha = .56f),
                    shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth().lightSweep(busy, 20.dp)
                ) {
                    Column(Modifier.padding(start = 16.dp, end = 12.dp, top = 16.dp, bottom = 6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Icon(
                                if (item.read) Icons.Rounded.Drafts else Icons.Rounded.Mail,
                                if (item.read) "已读" else "未读", Modifier.size(20.dp),
                                tint = if (item.read) colors.onSurfaceVariant else colors.primary
                            )
                            Text(
                                item.title.ifBlank { "消息" }, Modifier.weight(1f),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = if (item.read) FontWeight.Medium else FontWeight.Bold
                            )
                        }
                        if (item.content.isNotBlank()) {
                            Text(
                                item.content,
                                modifier = Modifier.padding(top = 10.dp).animateContentSize()
                                    .clickable(enabled = longText) { expanded = !expanded },
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = if (expanded) Int.MAX_VALUE else 5,
                                overflow = TextOverflow.Ellipsis,
                                onTextLayout = { if (!expanded) longText = it.hasVisualOverflow }
                            )
                        }
                        if (item.time.isNotBlank()) Text(
                            item.time, modifier = Modifier.padding(top = 8.dp),
                            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall
                        )
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End
                        ) {
                            if (longText) TextButton(onClick = { expanded = !expanded }) {
                                Text(if (expanded) "收起" else "展开")
                            }
                            if (item.id.isNotBlank()) TextButton(
                                onClick = { change(item) }, enabled = changing == null && !loading,
                                modifier = Modifier.jellyPress()
                            ) { Text(if (item.read) "标为未读" else "标为已读") }
                            item.comicId?.takeIf { it > 0 }?.let { id ->
                                TextButton(onClick = { nav.navigate("comicDetail/$id") { launchSingleTop = true } }) {
                                    Text("查看作品")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun TrackingScreen() {
    val revision by NativeCore.sourceRevision.collectAsStateWithLifecycle()
    SignedContent("我的追更") { repository -> key(revision) { TrackingList(repository) } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TrackingList(repository: UserRepository) {
    val localSettings = getKoin().get<LocalSettingManager>()
    val settings by localSettings.localSettingState.collectAsStateWithLifecycle()
    var comics by remember { mutableStateOf<List<Comic>>(emptyList()) }
    var nextPage by remember { mutableStateOf<Int?>(null) }
    var cursor by remember { mutableLongStateOf(CatalogCursor.next()) }
    var page by remember { mutableIntStateOf(1) }
    var retry by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(page, retry, cursor) {
        loading = true
        error = null
        when (val result = repository.tracking(page, cursor)) {
            is NetWorkResult.Error -> error = result.message
            is NetWorkResult.Success -> {
                if (result.data.cursorExpired) {
                    nextPage = null
                    page = 1
                    cursor = CatalogCursor.next()
                    return@LaunchedEffect
                }
                comics = if (page == 1) result.data.list else comics + result.data.list
                nextPage = result.data.nextPage
            }
        }
        loading = false
    }
    PullToRefreshBox(
        isRefreshing = loading && page == 1 && comics.isNotEmpty(),
        onRefresh = {
            if (!loading) {
                nextPage = null
                page = 1
                cursor = CatalogCursor.next()
            }
        },
        modifier = Modifier.fillMaxSize()
    ) {
        LazyVerticalGrid(
            columns = adaptiveComicGridCells(settings.collectGridColumns),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            items(comics, key = { it.id }) { comic ->
                Comic(
                    comic,
                    modifier = Modifier.semantics { stateDescription = "追更中" }
                )
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                when {
                    error != null -> ListMessage(Icons.Rounded.Subscriptions, error.orEmpty()) { retry++ }
                    loading -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(28.dp))
                    }
                    comics.isEmpty() -> ListMessage(Icons.Rounded.Subscriptions, "暂无追更")
                    nextPage != null -> LaunchedEffect(nextPage) {
                        nextPage?.let { page = it }
                    }
                }
            }
        }
    }
}
