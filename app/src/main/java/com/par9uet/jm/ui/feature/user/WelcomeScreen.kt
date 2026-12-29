package com.par9uet.jm.ui.feature.user

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.par9uet.jm.R
import com.par9uet.jm.core.designsystem.liquid.*
import com.par9uet.jm.core.model.APP_LOCK_TYPE_PASSWORD
import com.par9uet.jm.core.model.APP_LOCK_TYPE_PATTERN
import com.par9uet.jm.data.storage.LocalSettingManager
import com.par9uet.jm.domain.store.UserManager
import com.par9uet.jm.ui.feature.settings.APP_LOCK_UNLOCK_MODE_BOTH
import com.par9uet.jm.ui.feature.settings.ConnectionPanel
import com.par9uet.jm.ui.feature.settings.SetAppLockPasswordDialog
import org.koin.compose.getKoin
import org.koin.compose.viewmodel.koinActivityViewModel

private enum class IntroPage(title: String) {
    Start("JMNext"),
    Warning("年龄确认"),
    Source("连接线路"),
    Notifications("下载通知"),
    Lock("应用锁"),
    Clipboard("漫画编号"),
    Login("登录"),
    Sign("每日签到");

    val title = title
}

@Composable
fun WelcomeScreen(
    onComplete: () -> Unit,
    localSettingManager: LocalSettingManager = getKoin().get(),
    userManager: UserManager = getKoin().get(),
    userViewModel: UserViewModel = koinActivityViewModel(),
) {
    val settings by localSettingManager.localSettingState.collectAsStateWithLifecycle()
    val isLogin by userManager.isLoginState.collectAsStateWithLifecycle()
    val login by userViewModel.loginState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    var page by rememberSaveable { mutableStateOf(IntroPage.Start) }
    var username by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var granted by remember {
        mutableStateOf(Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(
            context, Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    val steps = IntroPage.entries
    val progress by animateFloatAsState((page.ordinal + 1f) / steps.size, tween(210), label = "setupProgress")

    fun finish() {
        localSettingManager.updateOnboardingCompleted(true)
        onComplete()
    }
    fun previous() {
        focus.clearFocus()
        if (page.ordinal > 0) page = steps[page.ordinal - 1]
    }
    fun submit() {
        if (login.isLoading || username.isBlank() || password.isBlank() || isLogin) return
        focus.clearFocus()
        userViewModel.login(username, password)
    }

    BackHandler(enabled = page != IntroPage.Start) { previous() }
    LaunchedEffect(isLogin) {
        if (isLogin) password = ""
        if (!isLogin && page == IntroPage.Sign) page = IntroPage.Login
    }

    val typing = page == IntroPage.Login && !isLogin && WindowInsets.ime.getBottom(LocalDensity.current) > 0
    Column(
        modifier = Modifier.fillMaxSize().accountLight().safeDrawingPadding().imePadding().padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (!typing) {
            Row(
                Modifier.widthIn(max = 520.dp).fillMaxWidth().padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                if (page != IntroPage.Start) {
                    IconButton(onClick = ::previous, modifier = Modifier.jellyPress().liquidGlass()) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, "上一步")
                    }
                }
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.weight(1f).height(4.dp),
                    trackColor = MaterialTheme.colorScheme.primary.copy(alpha = .12f)
                )
                if (page != IntroPage.Sign && page != IntroPage.Login) {
                    TextButton(onClick = ::finish) { Text("跳过引导") }
                }
            }
        }

        // 每一步只保留一个可点击层，离场内容不保留触摸目标。
        key(page) {
            val expressive = LocalMotionPolicy.current.expressive
            val fold = remember { Animatable(if (expressive) 0f else 1f) }
            LaunchedEffect(Unit) { if (expressive) fold.animateTo(1f, tween(245)) }
            Column(
                modifier = Modifier.weight(1f).widthIn(max = 434.dp).fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .graphicsLayer {
                        val fraction = 1f - fold.value
                        transformOrigin = TransformOrigin(.5f, .5f)
                        rotationX = -9f * fraction
                        cameraDistance = 16 * density
                        translationY = 18.dp.toPx() * fraction
                        alpha = .4f + .6f * fold.value
                    }
                    .padding(vertical = 24.dp, horizontal = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                if (!typing) {
                    if (page == IntroPage.Start) {
                        Image(
                            painterResource(R.drawable.app_logo), null,
                            Modifier.size(94.dp).clip(MaterialTheme.shapes.extraLarge)
                        )
                    } else {
                        Box(Modifier.size(80.dp).liquidGlass(26.dp), contentAlignment = Alignment.Center) {
                            Icon(
                                when (page) {
                                    IntroPage.Start -> Icons.Rounded.WavingHand
                                    IntroPage.Warning -> Icons.Rounded.WarningAmber
                                    IntroPage.Source -> Icons.Rounded.CloudSync
                                    IntroPage.Notifications -> Icons.Rounded.Notifications
                                    IntroPage.Lock -> Icons.Rounded.Lock
                                    IntroPage.Clipboard -> Icons.Rounded.ContentPaste
                                    IntroPage.Login -> Icons.AutoMirrored.Rounded.Login
                                    IntroPage.Sign -> Icons.Rounded.CalendarMonth
                                }, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    Spacer(Modifier.height(24.dp))
                    Text(
                        if (page == IntroPage.Login && isLogin) "已登录" else page.title,
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold, textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(24.dp))
                }
                when (page) {
                    IntroPage.Warning -> Text(
                        "含成人内容。继续即表示你已满 18 岁，且已达到当地法定年龄。",
                        style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center
                    )
                    IntroPage.Source -> Surface(color = MaterialTheme.colorScheme.surface, shape = MaterialTheme.shapes.large) {
                        ConnectionPanel()
                    }
                    IntroPage.Notifications -> Text(
                        if (granted) "已允许通知" else "显示下载进度和完成提醒",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                    IntroPage.Lock -> SetupLock(localSettingManager)
                    IntroPage.Clipboard -> SetupSwitch(
                        "回到前台时识别剪贴板中的编号", settings.clipboardAutoDetectEnabled,
                        localSettingManager::updateClipboardAutoDetectEnabled
                    )
                    IntroPage.Login -> if (!isLogin) AccountFields(
                        username, password,
                        { username = it.filter { c -> c.code in 32..126 } },
                        { password = it.filter { c -> c.code in 32..126 } },
                        login.isLoading, login.errorMsg.takeIf { login.isError }, ::submit
                    )
                    IntroPage.Sign -> SetupSwitch(
                        "启动时自动签到", settings.autoSignInEnabled,
                        localSettingManager::updateAutoSignInEnabled
                    )
                    else -> Unit
                }
            }
        }
        Column(
            Modifier.widthIn(max = 430.dp).fillMaxWidth().padding(bottom = 14.dp, top = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (page == IntroPage.Login && !isLogin) {
                LoginAction(username.isNotBlank() && password.isNotBlank(), login.isLoading, false, ::submit)
                if (!typing) TextButton(onClick = ::finish) { Text("暂不登录") }
            } else {
                Button(
                    onClick = {
                        when {
                            page == IntroPage.Notifications && !granted && Build.VERSION.SDK_INT >= 33 ->
                                permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                            page == IntroPage.Sign -> finish()
                            else -> page = steps[page.ordinal + 1]
                        }
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp).jellyPress()
                ) {
                    Text(
                        when (page) {
                            IntroPage.Start -> "开始"
                            IntroPage.Warning -> "我已了解，继续"
                            IntroPage.Notifications -> if (granted) "下一步" else "允许通知"
                            IntroPage.Sign -> "完成"
                            else -> "下一步"
                        }, style = MaterialTheme.typography.titleMedium
                    )
                }
                if (page == IntroPage.Notifications && !granted) {
                    TextButton(onClick = { page = IntroPage.Lock }) { Text("稍后再说") }
                }
            }
        }
    }
}

@Composable
private fun SetupSwitch(title: String, enabled: Boolean, change: (Boolean) -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surface
    ) {
        Row(
            Modifier.toggleable(enabled, role = Role.Switch, onValueChange = change).padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Switch(enabled, onCheckedChange = null)
        }
    }
}

@Composable
private fun SetupLock(manager: LocalSettingManager) {
    val settings by manager.localSettingState.collectAsStateWithLifecycle()
    var setup by remember { mutableStateOf(settings.appLockEnabled) }
    var method by remember { mutableStateOf<String?>(null) }
    val pin = settings.appLockPassword.isNotEmpty()
    val pattern = settings.appLockPattern.isNotEmpty()
    SetupSwitch("返回应用时验证身份", setup) { enabled ->
        setup = enabled
        if (pin || pattern || !enabled) manager.updateAppLockEnabled(enabled)
    }
    AnimatedVisibility(visible = setup) {
        Column(Modifier.fillMaxWidth().padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!pin && !pattern) Text(
                "设置密码或图案后生效",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FilledTonalButton(
                    onClick = { method = APP_LOCK_TYPE_PASSWORD },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                ) { Text(if (pin) "重设密码" else "数字密码") }
                FilledTonalButton(
                    onClick = { method = APP_LOCK_TYPE_PATTERN },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                ) { Text(if (pattern) "重设图案" else "图案锁") }
            }
            if (pin && pattern) {
                listOf(
                    APP_LOCK_TYPE_PASSWORD to "仅密码",
                    APP_LOCK_TYPE_PATTERN to "仅图案",
                    APP_LOCK_UNLOCK_MODE_BOTH to "密码和图案都需要"
                ).forEach { (mode, title) ->
                    FilterChip(
                        selected = settings.appLockUnlockMode == mode,
                        onClick = { manager.updateAppLockUnlockMode(mode) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        label = { Text(title) }
                    )
                }
            }
        }
    }
    method?.let { type ->
        SetAppLockPasswordDialog(
            lockType = type, passwordLength = settings.appLockPasswordLength,
            onConfirm = { credential ->
                if (type == APP_LOCK_TYPE_PASSWORD) manager.updateAppLockPassword(credential)
                else manager.updateAppLockPattern(credential)
                if (!pin || !pattern) manager.updateAppLockUnlockMode(type)
                manager.updateAppLockEnabled(true)
                method = null
            },
            onDismiss = { method = null }
        )
    }
}
