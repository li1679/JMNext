package com.par9uet.jm.ui.feature.home

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.par9uet.jm.core.designsystem.liquid.LiquidBackdrop
import com.par9uet.jm.domain.store.UserManager
import com.par9uet.jm.navigation.LocalMainNavController
import com.par9uet.jm.ui.feature.category.CategoryScreen
import com.par9uet.jm.ui.feature.user.UserCollectComicScreen
import com.par9uet.jm.ui.feature.user.UserScreen
import com.par9uet.jm.ui.feature.user.UserViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import org.koin.compose.getKoin
import org.koin.compose.viewmodel.koinActivityViewModel

internal val LocalDockInset = staticCompositionLocalOf { 0.dp }

@Composable
fun TabScreen(
    tabName: String,
    userManager: UserManager = getKoin().get(),
) {
    val tabNavController = rememberNavController()
    val scrollEvents = remember { MutableSharedFlow<String>(extraBufferCapacity = 1) }
    val mainNavController = LocalMainNavController.current
    val entry by tabNavController.currentBackStackEntryAsState()
    val route = entry?.destination?.route ?: tabName
    val isLogin by userManager.isLoginState.collectAsStateWithLifecycle()
    val restoring by userManager.restoringSession.collectAsStateWithLifecycle()
    val editing = route == "collect" &&
        koinActivityViewModel<UserViewModel>().collectEditState.collectAsStateWithLifecycle().value.editing
    val density = LocalDensity.current
    var dockPx by remember(density) { mutableIntStateOf(with(density) { 84.dp.roundToPx() }) }
    CompositionLocalProvider(
        LocalTabNavController provides tabNavController,
        LocalTabScrollEvents provides scrollEvents,
    ) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
            val rail = maxWidth >= 700.dp
            val dock = !rail && !editing && WindowInsets.ime.getBottom(density) == 0
            val bottom = if (dock) with(density) { dockPx.toDp() } else 0.dp
            val behindDock = route == "home" || route == "category"
            Row(Modifier.fillMaxSize()) {
                if (rail) NavigationRailComponent()
                Column(Modifier.weight(1f)) {
                    TopBarComponent()
                    LiquidBackdrop(
                        content = {
                            CompositionLocalProvider(LocalDockInset provides if (behindDock) bottom else 0.dp) {
                                NavHost(
                                    modifier = Modifier.fillMaxSize().padding(bottom = if (behindDock) 0.dp else bottom),
                                    navController = tabNavController,
                                    startDestination = tabName,
                                    // Only the passive dock indicator crosses between destinations.
                                    // A retained outgoing destination can intercept taps after back.
                                    enterTransition = { EnterTransition.None },
                                    exitTransition = { ExitTransition.None },
                                    popEnterTransition = { EnterTransition.None },
                                    popExitTransition = { ExitTransition.None }
                                ) {
                                    composable("home") { HomeScreen() }
                                    composable("category") { CategoryScreen() }
                                    composable("user") { UserScreen() }
                                    composable("collect") {
                                        LaunchedEffect(isLogin, restoring) {
                                            if (!isLogin && !restoring) {
                                                tabNavController.navigate("home") {
                                                    popUpTo("collect") { inclusive = true }
                                                    launchSingleTop = true
                                                }
                                                mainNavController.navigate("login")
                                            }
                                        }
                                        if (isLogin) UserCollectComicScreen(useScaffold = false)
                                        else if (restoring) androidx.compose.material3.LinearProgressIndicator()
                                    }
                                }
                            }
                        },
                        overlay = {
                            if (dock) BottomNavigationBarComponent(
                                Modifier.align(Alignment.BottomCenter).onSizeChanged { dockPx = it.height },
                            )
                        }
                    )
                }
            }
        }
    }
}

val LocalTabNavController = staticCompositionLocalOf<NavHostController> {
    error("none")
}
