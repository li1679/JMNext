package com.par9uet.jm

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.par9uet.jm.core.common.ToastManager
import com.par9uet.jm.core.model.Comic
import com.par9uet.jm.core.model.LocalSetting
import com.par9uet.jm.data.network.model.NetWorkResult
import com.par9uet.jm.data.repository.ComicRepository
import com.par9uet.jm.data.repository.nativecore.NativeCore
import com.par9uet.jm.data.storage.LocalSettingManager
import com.par9uet.jm.domain.store.UserManager
import com.par9uet.jm.navigation.AppScreen
import com.par9uet.jm.ui.component.ForegroundTasks
import com.par9uet.jm.ui.component.LocalForegroundTasks
import com.par9uet.jm.ui.component.ProvideCovers
import com.par9uet.jm.ui.component.TaskIsland
import com.par9uet.jm.ui.component.rememberClipboard
import com.par9uet.jm.ui.feature.settings.AppLockScreen
import com.par9uet.jm.ui.feature.shared.LoadingScreen
import com.par9uet.jm.ui.feature.shared.NsfwWarningDialog
import com.par9uet.jm.ui.feature.user.UserViewModel
import com.par9uet.jm.ui.feature.user.WelcomeScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.koin.compose.getKoin
import org.koin.compose.viewmodel.koinActivityViewModel

@Composable
fun App(localSettingManager: LocalSettingManager = getKoin().get()) {
    // Read the settings snapshot only after publication. On a warm start there
    // is no intermediate frame populated with default lock or warning flags.
    val loaded by localSettingManager.loaded.collectAsStateWithLifecycle()
    if (!loaded) {
        LoadingScreen()
        return
    }
    val settings by localSettingManager.localSettingState.collectAsStateWithLifecycle()
    val owner = LocalLifecycleOwner.current
    var onboarding by remember { mutableStateOf(!settings.onboardingCompleted) }
    var locked by remember { mutableStateOf(settings.appLockEnabled) }
    var warned by remember { mutableStateOf(settings.nsfwWarningDismissed) }
    var opened by remember { mutableStateOf(false) }

    DisposableEffect(owner, localSettingManager) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && localSettingManager.localSettingState.value.appLockEnabled) {
                locked = true
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    if (onboarding) {
        WelcomeScreen(onComplete = {
            val saved = localSettingManager.localSettingState.value
            locked = saved.appLockEnabled
            warned = saved.nsfwWarningDismissed
            onboarding = false
        })
        return
    }

    // The first lock/warning precedes even composing the catalogue. On a subsequent
    // background lock keep the destination alive and put a non-dismissible window above
    // *all* of its dialogs, so a reader position or an export isn't lost.
    val showLock = locked && localSettingManager.localSettingState.value.appLockEnabled
    if (showLock && !opened) {
        Lock(localSettingManager.localSettingState.value) { locked = false }
        return
    }
    if (!showLock && !warned && !settings.nsfwWarningDismissed) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            NsfwWarningDialog(
                onAccept = { persist ->
                    if (persist) localSettingManager.dismissNsfwWarning()
                    warned = true
                },
                onDismiss = { warned = true },
            )
        }
        return
    }
    LaunchedEffect(Unit) { opened = true }
    Catalogue(settings, showLock)

    if (showLock) {
        Dialog(
            onDismissRequest = {},
            properties = DialogProperties(
                dismissOnBackPress = false,
                dismissOnClickOutside = false,
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            )
        ) {
            Lock(settings) { locked = false }
        }
    }
}

@Composable
private fun Catalogue(
    settings: LocalSetting,
    showLock: Boolean,
    userViewModel: UserViewModel = koinActivityViewModel(),
    toastManager: ToastManager = getKoin().get(),
    userManager: UserManager = getKoin().get(),
    comicRepository: ComicRepository = getKoin().get(),
) {
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    val account by userManager.userState.collectAsStateWithLifecycle()
    val accountId = account.data?.id ?: 0
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(accountId, settings.autoSignInEnabled, lifecycle) {
        if (accountId <= 0 || !settings.autoSignInEnabled) return@LaunchedEffect
        delay(2_000L)
        lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
        userViewModel.autoSignIn(accountId)
    }

    var lastClipboardId by remember { mutableStateOf<Int?>(null) }
    var lookup by remember { mutableStateOf<Int?>(null) }
    var preview by remember { mutableStateOf<Comic?>(null) }
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    val typing by remember(ime, density) { derivedStateOf { ime.getBottom(density) > 0 } }
    val editor = typing || route?.startsWith("comicSearch") == true ||
        route?.startsWith("comment/") == true || route == "login" ||
        route == "extractCode" || route == "appLockSetting" || route == "blockedTags"
    val detect = settings.clipboardAutoDetectEnabled && !showLock && !editor && route != null &&
        route != "comicRead/{id}" && route != "localComicRead/{id}"
    val clipboard = if (detect) rememberClipboard() else null
    val focused = detect && LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(clipboard, focused) {
        if (clipboard == null) {
            lookup = null
            preview = null
        } else if (focused) {
            val id = withContext(Dispatchers.IO) {
                val text = clipboard.read()
                if (text.isBlank()) null else NativeCore.extractId(text)
            }
            if (id != lastClipboardId) {
                preview = null
                lookup = id
                lastClipboardId = id
            }
        }
    }
    LaunchedEffect(lookup) {
        val id = lookup ?: return@LaunchedEffect
        userManager.awaitRestored()
        lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
        when (val result = comicRepository.getComicDetail(id)) {
            is NetWorkResult.Success -> preview = result.data
            is NetWorkResult.Error -> toastManager.showAsync("无法打开 JM$id：${result.message}")
        }
        lookup = null
    }

    val tasks = remember { ForegroundTasks() }
    CompositionLocalProvider(LocalForegroundTasks provides tasks) {
        ProvideCovers {
            TaskIsland(
                nav = nav, clipboard = preview, detecting = lookup != null,
                clearClipboard = { preview = null }, userModel = userViewModel, toastManager = toastManager,
                locked = showLock, editing = editor,
            ) { AppScreen(externalNavController = nav) }
        }
    }
}

@Composable
private fun Lock(settings: LocalSetting, unlock: () -> Unit) {
    AppLockScreen(
        unlockMode = settings.appLockUnlockMode,
        correctPassword = settings.appLockPassword,
        correctPattern = settings.appLockPattern,
        passwordLength = settings.appLockPasswordLength,
        onUnlock = unlock,
    )
}
