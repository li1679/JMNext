package com.par9uet.jm.ui.feature.detail

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.LoadState
import androidx.paging.compose.collectAsLazyPagingItems
import com.par9uet.jm.core.designsystem.liquid.*
import com.par9uet.jm.core.model.Comment
import com.par9uet.jm.domain.store.UserManager
import com.par9uet.jm.navigation.LocalMainNavController
import com.par9uet.jm.ui.component.Comment
import com.par9uet.jm.ui.component.CommentSkeleton
import com.par9uet.jm.ui.component.CommonScaffold
import com.par9uet.jm.ui.component.PullRefreshAndLoadMoreGrid
import org.koin.compose.getKoin
import org.koin.compose.viewmodel.koinActivityViewModel

@Composable
private fun ReplyComment(comment: Comment, onReply: () -> Unit) {
    val primary = MaterialTheme.colorScheme.primary
    val displayName = comment.nickname.ifBlank { comment.username }
    val text = remember(comment.content, displayName, primary) {
        buildAnnotatedString {
            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = primary)) { append("$displayName：") }
            append(comment.content)
        }
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        IconButton(onClick = onReply, modifier = Modifier.jellyPress()) {
            Icon(Icons.AutoMirrored.Outlined.Reply, "回复 $displayName", Modifier.size(20.dp))
        }
    }
}

@Composable
private fun Discussion(
    comment: Comment, liked: Boolean, confirmedCount: Int?, pending: Boolean,
    onReply: (Comment) -> Unit, onLike: () -> Unit
) {
    var visibleReplies by rememberSaveable(comment.id) { mutableIntStateOf(0) }
    var revealed by rememberSaveable(comment.id) { mutableStateOf(!comment.spoiler) }
    val replies = comment.replyCommentList
    if (!revealed) {
        TextButton(onClick = { revealed = true }, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Rounded.VisibilityOff, null, Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text("显示剧透内容")
        }
        return
    }
    Comment(comment) {
        Column {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    onClick = { onReply(comment) }, enabled = comment.id > 0,
                    contentPadding = PaddingValues(horizontal = 4.dp), modifier = Modifier.jellyPress()
                ) {
                    Icon(Icons.AutoMirrored.Outlined.Reply, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("回复")
                }
                Spacer(Modifier.weight(1f))
                TextButton(
                    onClick = onLike, enabled = !liked && !pending && comment.id > 0,
                    contentPadding = PaddingValues(horizontal = 6.dp),
                    modifier = Modifier.jellyPress().particleBurst(if (liked) 1 else 0)
                ) {
                    val tint = if (liked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    Icon(
                        if (liked) Icons.Rounded.ThumbUp else Icons.Rounded.ThumbUpOffAlt,
                        if (liked) "已点赞" else "点赞", Modifier.size(18.dp), tint = tint
                    )
                    Spacer(Modifier.width(5.dp))
                    Text((confirmedCount ?: comment.likeCount).toString(), color = tint)
                }
            }
            if (replies.isNotEmpty()) {
                HorizontalDivider(thickness = Dp.Hairline)
                // 长回复串按需展开，折叠时不创建所有子节点。
                repeat(minOf(visibleReplies, replies.size)) { index ->
                    val reply = replies[index]
                    key(reply.id, index) { ReplyComment(reply) { onReply(reply) } }
                }
                FlowRow {
                    if (visibleReplies < replies.size) {
                        TextButton(onClick = { visibleReplies += 5 }, contentPadding = PaddingValues(horizontal = 4.dp)) {
                            Icon(Icons.Rounded.ExpandMore, null, Modifier.size(18.dp))
                            Text(if (visibleReplies == 0) "查看回复 · ${replies.size}" else "再看 ${minOf(5, replies.size - visibleReplies)} 条")
                        }
                    }
                    if (visibleReplies > 0) TextButton(onClick = { visibleReplies = 0 }) {
                        Icon(Icons.Rounded.ExpandLess, null, Modifier.size(18.dp))
                        Text("收起")
                    }
                }
            }
        }
    }
}

@Composable
fun ComicCommentArea(
    comicId: Int,
    modifier: Modifier = Modifier,
    useScaffold: Boolean = false,
    comicDetailViewModel: ComicDetailViewModel = koinActivityViewModel(),
    userManager: UserManager = getKoin().get()
) {
    val focus = LocalFocusManager.current
    val nav = LocalMainNavController.current
    val account by userManager.userState.collectAsStateWithLifecycle()
    val uid = account.data?.id ?: 0
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val pages = comicDetailViewModel.commentPager.collectAsLazyPagingItems()
    val likes by comicDetailViewModel.likedComments.collectAsStateWithLifecycle()
    val pending by comicDetailViewModel.pending.collectAsStateWithLifecycle()
    val sending by comicDetailViewModel.commentComicState.collectAsStateWithLifecycle()
    val detail by comicDetailViewModel.comicDetailState.collectAsStateWithLifecycle()
    val comic = detail.data.takeIf { comicDetailViewModel.isShowing(comicId, uid) }
    var replyId by rememberSaveable(comicId, uid) { mutableStateOf<Int?>(null) }
    var replyName by rememberSaveable(comicId, uid) { mutableStateOf("") }
    var draft by rememberSaveable(comicId, uid) { mutableStateOf("") }

    LaunchedEffect(comicId, uid) {
        comicDetailViewModel.changeCommentComicId(comicId)
        comicDetailViewModel.open(comicId)
    }

    fun login() = nav.navigate("login") { launchSingleTop = true }
    fun send() {
        if (uid <= 0 || sending.isLoading || draft.isBlank()) return
        comicDetailViewModel.comment(draft.trim(), comicId, replyId) {
            draft = ""
            replyId = null
            focus.clearFocus()
            pages.refresh()
        }
    }
    val editor: @Composable () -> Unit = {
        CommentBar(
            isLogin = uid > 0, reply = replyName.takeIf { replyId != null },
            dismissReply = { replyId = null },
            text = draft, change = { draft = it },
            requester = requester, pending = sending.isLoading, login = ::login, send = ::send
        )
    }
    val title: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("评论 · JM$comicId", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                if (comic != null) Text(
                    comic.name, style = MaterialTheme.typography.bodySmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(
                onClick = { pages.refresh() }, enabled = pages.loadState.refresh !is LoadState.Loading,
                modifier = Modifier.jellyPress()
            ) { Icon(Icons.Rounded.Refresh, "刷新评论") }
        }
    }
    val content: @Composable (Modifier) -> Unit = { layout ->
        Box(layout, contentAlignment = Alignment.TopCenter) {
            val container = Modifier.widthIn(max = 700.dp).fillMaxSize()
            if (pages.loadState.refresh is LoadState.Loading && pages.itemCount == 0) {
                LazyColumn(
                    modifier = container, contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) { items(6) { CommentSkeleton() } }
            } else {
                PullRefreshAndLoadMoreGrid(
                    modifier = container, lazyPagingItems = pages,
                    key = { item -> "${item.id}:${item.time}:${item.content.hashCode()}" },
                    columns = GridCells.Fixed(1), contentPadding = PaddingValues(14.dp)
                ) { item ->
                    Discussion(
                        comment = item, liked = item.id in likes, confirmedCount = likes[item.id],
                        pending = "vote:${item.id}" in pending,
                        onReply = { target ->
                            if (uid <= 0) login()
                            else if (!sending.isLoading) {
                                replyId = target.id
                                replyName = target.nickname.ifBlank { target.username }
                                requester.requestFocus()
                                keyboard?.show()
                            }
                        },
                        onLike = {
                            if (uid <= 0) login() else comicDetailViewModel.likeComment(comicId, item.id)
                        }
                    )
                }
            }
        }
    }
    if (useScaffold) {
        CommonScaffold(title = "评论", titleContent = title, bottomBar = editor) { content(modifier.fillMaxSize()) }
    } else {
        Column(modifier) {
            title()
            content(Modifier.weight(1f).fillMaxWidth())
            editor()
        }
    }
}

@Composable
private fun CommentBar(
    isLogin: Boolean, reply: String?, dismissReply: () -> Unit,
    text: String, change: (String) -> Unit, requester: FocusRequester, pending: Boolean,
    login: () -> Unit, send: () -> Unit,
) {
    Box(Modifier.fillMaxWidth().imePadding().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(Modifier.widthIn(max = 700.dp).fillMaxWidth().lightSweep(pending).liquidGlass().padding(6.dp)) {
            if (reply != null) {
                Row(Modifier.fillMaxWidth().padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "回复 $reply", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.primary
                    )
                    IconButton(onClick = dismissReply, enabled = !pending) { Icon(Icons.Rounded.Close, "取消回复") }
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (!isLogin) {
                    Button(onClick = login, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).jellyPress()) {
                        Text("登录后评论")
                    }
                } else {
                    TextField(
                        value = text, onValueChange = change, readOnly = pending,
                        modifier = Modifier.weight(1f).focusRequester(requester),
                        placeholder = { Text(if (reply == null) "写评论" else "写回复") },
                        maxLines = 4,
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent
                        ),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { send() })
                    )
                    FilledIconButton(
                        enabled = !pending && text.isNotBlank(), onClick = send,
                        modifier = Modifier.size(48.dp).jellyPress()
                    ) {
                        if (pending) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        else Icon(Icons.AutoMirrored.Outlined.Send, "发送")
                    }
                }
            }
        }
    }
}

@Composable
fun ComicCommentScreen(comicId: Int) {
    ComicCommentArea(comicId = comicId, useScaffold = true)
}
