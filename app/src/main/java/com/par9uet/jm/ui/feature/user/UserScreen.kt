package com.par9uet.jm.ui.feature.user

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import com.par9uet.jm.data.repository.nativecore.MediaPolicy
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Comment
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.tooling.preview.Preview
import com.par9uet.jm.core.designsystem.theme.AppShapes
import com.par9uet.jm.core.designsystem.theme.AppTypography
import com.par9uet.jm.core.designsystem.theme.MinimalLightColorScheme
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.ImageLoader
import coil.compose.AsyncImage
import com.par9uet.jm.core.designsystem.liquid.*
import com.par9uet.jm.core.model.User
import com.par9uet.jm.domain.store.RemoteSettingManager
import com.par9uet.jm.domain.store.UserManager
import com.par9uet.jm.navigation.LocalMainNavController
import kotlinx.coroutines.launch
import org.koin.compose.getKoin
import org.koin.compose.viewmodel.koinActivityViewModel

@Composable
private fun UserHeader(user: User?, imgHost: String, open: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().liquidGlass(26.dp).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Box(
                modifier = Modifier.size(68.dp).clip(CircleShape).background(colors.primaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Rounded.Person, null, modifier = Modifier.size(34.dp), tint = colors.onPrimaryContainer)
                if (user != null && user.avatar.isNotBlank()) {
                    val avatar = remember(user.avatar, imgHost) { MediaPolicy.avatar(user.avatar, imgHost) }
                    AsyncImage(
                        avatar, null, imageLoader = getKoin().get<ImageLoader>(), contentScale = ContentScale.Crop,
                        modifier = Modifier.matchParentSize()
                    )
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    user?.username ?: "未登录",
                    fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge,
                    maxLines = 2, overflow = TextOverflow.Ellipsis
                )
                if (user != null) Text(
                    "Lv.${user.level}   ${user.levelName}",
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant
                )
            }
            if (user == null) Button(
                onClick = { open("login") }, modifier = Modifier.heightIn(min = 48.dp).jellyPress()
            ) { Text("登录") }
        }
        if (user != null) {
            val progress = if (user.nextLevelExp > 0) {
                (user.currentLevelExp.toFloat() / user.nextLevelExp.toFloat()).coerceIn(0f, 1f)
            } else 0f
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "经验   ${user.currentLevelExp} / ${user.nextLevelExp}",
                    style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant
                )
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth().height(5.dp),
                    color = colors.primary, trackColor = colors.primary.copy(alpha = .14f)
                )
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                ProfileCount("金币", user.jCoin.toString(), Modifier.weight(1f))
                ProfileCount("收藏", "${user.currentCollectCount}/${user.maxCollectCount}", Modifier.weight(1.4f))
                FilledTonalButton(
                    onClick = { open("sign") },
                    contentPadding = PaddingValues(horizontal = 15.dp, vertical = 10.dp),
                    modifier = Modifier.heightIn(min = 48.dp).jellyPress(),
                ) {
                    Icon(Icons.Rounded.CalendarMonth, null, Modifier.size(19.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("签到")
                }
            }
        }
    }
}

@Composable
private fun ProfileCount(title: String, value: String, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    }
}

private data class Entry(val icon: ImageVector, val label: String, val route: String, val needsLogin: Boolean = true)

private val shelves = listOf(
    Entry(Icons.Rounded.Download, "下载中心", "download", false),
    Entry(Icons.Rounded.Bookmarks, "收藏", "userCollectComic"),
    Entry(Icons.Rounded.Subscriptions, "追更", "tracking"),
    Entry(Icons.Rounded.History, "阅读历史", "userHistoryComic"),
)
private val activity = listOf(
    Entry(Icons.Rounded.NotificationsNone, "通知", "notifications"),
    Entry(Icons.AutoMirrored.Rounded.Comment, "我的评论", "userHistoryComment"),
)
private val preferences = listOf(
    Entry(Icons.Rounded.Tune, "标签管理", "blockedTags", false),
    Entry(Icons.Rounded.Settings, "设置", "appLocalSetting", false)
)

@Composable
private fun MenuGroup(entries: List<Entry>, isLogin: Boolean, open: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp), color = colors.surface) {
        Column {
            entries.forEachIndexed { index, entry ->
                if (index != 0) {
                    HorizontalDivider(Modifier.padding(start = 56.dp), thickness = Dp.Hairline, color = colors.outlineVariant)
                }
                ListItem(
                    modifier = Modifier.clickable { open(if (entry.needsLogin && !isLogin) "login" else entry.route) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    leadingContent = { Icon(entry.icon, null, Modifier.size(23.dp), tint = colors.primary) },
                    headlineContent = { Text(entry.label, style = MaterialTheme.typography.bodyLarge) },
                    trailingContent = { Icon(Icons.Rounded.ChevronRight, null, tint = colors.onSurfaceVariant) }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UserScreen(
    userManager: UserManager = getKoin().get(),
    remoteSettingManager: RemoteSettingManager = getKoin().get(),
    userViewModel: UserViewModel = koinActivityViewModel()
) {
    val scope = rememberCoroutineScope()
    val userState by userManager.userState.collectAsStateWithLifecycle()
    val isLogin by userManager.isLoginState.collectAsStateWithLifecycle()
    val remote by remoteSettingManager.remoteSettingState.collectAsStateWithLifecycle()
    val nav = LocalMainNavController.current
    val user = userState.data.takeIf { isLogin }
    var logout by remember { mutableStateOf(false) }
    fun open(route: String) { nav.navigate(route) { launchSingleTop = true } }

    PullToRefreshBox(
        isRefreshing = userState.isLoading,
        onRefresh = {
            if (user != null && !userState.isLoading) scope.launch { userManager.autoLogin(user.username, user.password) }
        },
        modifier = Modifier.fillMaxSize().accountLight(),
        contentAlignment = Alignment.TopCenter
    ) {
        LibraryContent(user, remote.imgHost, userState.errorMsg.takeIf { userState.isError }, ::open) {
            logout = true
        }
    }
    if (logout && isLogin) {
        AlertDialog(
            onDismissRequest = { logout = false },
            title = { Text("退出当前账号？") },
            confirmButton = {
                TextButton(onClick = { logout = false; userViewModel.logout() }) {
                    Text("退出登录", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { logout = false }) { Text("取消") } }
        )
    }
}

@Composable
private fun LibraryContent(
    user: User?, imgHost: String, error: String?, open: (String) -> Unit, logout: () -> Unit
) {
    val signedIn = user != null
    Column(
        modifier = Modifier.widthIn(max = 636.dp).fillMaxSize().verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        UserHeader(user, imgHost, open)
        if (!error.isNullOrBlank()) {
            Text(error, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 8.dp))
        }
        MenuGroup(shelves, signedIn, open)
        MenuGroup(if (signedIn) activity else activity + Entry(Icons.Rounded.CalendarMonth, "签到", "sign"), signedIn, open)
        MenuGroup(preferences, signedIn, open)
        if (signedIn) TextButton(
            onClick = logout, modifier = Modifier.align(Alignment.CenterHorizontally).jellyPress(),
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
        ) {
            Icon(Icons.AutoMirrored.Rounded.Logout, null, Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text("退出登录")
        }
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 760)
@Composable
fun UserPreview() {
    MaterialTheme(colorScheme = MinimalLightColorScheme, typography = AppTypography, shapes = AppShapes) {
        Surface(color = MaterialTheme.colorScheme.background) {
            Box(Modifier.fillMaxSize().accountLight(), contentAlignment = Alignment.TopCenter) {
                LibraryContent(null, "", null, {}, {})
            }
        }
    }
}
