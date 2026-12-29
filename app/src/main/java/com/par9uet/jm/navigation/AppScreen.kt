package com.par9uet.jm.navigation

import com.par9uet.jm.ui.feature.user.UserHistoryCommentScreen

import com.par9uet.jm.ui.feature.user.UserHistoryComicScreen

import com.par9uet.jm.ui.feature.user.UserCollectComicScreen

import com.par9uet.jm.ui.feature.user.SignInScreen

import com.par9uet.jm.ui.feature.user.LoginScreen
import com.par9uet.jm.ui.feature.user.NotificationScreen
import com.par9uet.jm.ui.feature.user.TrackingScreen

import com.par9uet.jm.ui.feature.settings.LogViewerScreen

import com.par9uet.jm.ui.feature.settings.LocalSettingScreen

import com.par9uet.jm.ui.feature.settings.ColorPaletteScreen

import com.par9uet.jm.ui.feature.settings.CheckUpdateScreen

import com.par9uet.jm.ui.feature.settings.CacheCleanupScreen

import com.par9uet.jm.ui.feature.settings.BlockedTagsScreen

import com.par9uet.jm.ui.feature.settings.BackupRestoreScreen

import com.par9uet.jm.ui.feature.settings.AppLockSettingScreen

import com.par9uet.jm.ui.feature.settings.AboutScreen

import com.par9uet.jm.ui.feature.search.ExtractCodeScreen

import com.par9uet.jm.ui.feature.search.ComicSearchScreen

import com.par9uet.jm.ui.feature.search.ComicSearchResultScreen

import com.par9uet.jm.ui.feature.home.ComicWeekRecommendScreen


import com.par9uet.jm.ui.feature.detail.ComicDetailScreen

import com.par9uet.jm.ui.feature.detail.ComicCommentScreen

import com.par9uet.jm.ui.feature.detail.ComicChapterScreen

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.par9uet.jm.ui.feature.download.DownloadScreen
import com.par9uet.jm.ui.feature.download.DownloadComicDetailScreen
import com.par9uet.jm.ui.feature.reader.ComicReadScreen
import com.par9uet.jm.ui.feature.home.TabScreen
import com.par9uet.jm.ui.feature.home.ComicViewModel
import com.par9uet.jm.domain.notification.EXTRA_NAVIGATE_ROUTE
import com.par9uet.jm.data.repository.nativecore.deserializeExcludedTags
import org.koin.compose.viewmodel.koinActivityViewModel

@Composable
fun AppScreen(
    comicViewModel: ComicViewModel = koinActivityViewModel(),
    externalNavController: NavHostController? = null,
) {
    val mainNavController = externalNavController ?: rememberNavController()
    val context = LocalContext.current
    // 处理从通知点击进入时的目标路由（例如更新下载完成通知）
    LaunchedEffect(Unit) {
        val activity = context.findActivity()
        activity?.intent?.getStringExtra(EXTRA_NAVIGATE_ROUTE)?.let { route ->
            activity.intent.removeExtra(EXTRA_NAVIGATE_ROUTE)
            runCatching { mainNavController.navigate(route) }
        }
    }
    CompositionLocalProvider(
        LocalMainNavController provides mainNavController,
    ) {
        NavHost(
            modifier = Modifier.fillMaxSize(),
            navController = mainNavController,
            startDestination = "tab/home",
            // Navigation Compose 默认保留退出页面 700ms 做淡出；返回时它仍位于
            // 新页面上方并参与命中测试，会触发已经不可见的详情页按钮。
            // 页面切换立即完成，确保旧页面同步退出组合与点击命中树。
            enterTransition = { EnterTransition.None },
            exitTransition = { ExitTransition.None },
            popEnterTransition = { EnterTransition.None },
            popExitTransition = { ExitTransition.None },
        ) {
            composable(
                route = "tab/{tabName}?",
                arguments = listOf(
                    navArgument(name = "tabName") {
                        type = NavType.StringType; defaultValue = null; nullable = true
                    }
                ),
            ) { backStackEntry ->
                val tabName = backStackEntry.arguments?.getString("tabName") ?: "home"
                TabScreen(tabName = tabName)
            }
            composable("login") { LoginScreen() }
            composable("notifications") { NotificationScreen() }
            composable("tracking") { TrackingScreen() }
            composable(route = "userCollectComic") { UserCollectComicScreen() }
            composable(route = "userHistoryComic") { UserHistoryComicScreen() }
            composable(route = "userHistoryComment") { UserHistoryCommentScreen() }
            composable(route = "appLocalSetting") { LocalSettingScreen() }
            composable(route = "appLockSetting") { AppLockSettingScreen() }
            composable(route = "colorPalette") { ColorPaletteScreen() }
            composable(route = "blockedTags") { BlockedTagsScreen() }
            composable(route = "about") { AboutScreen() }
            composable(route = "checkUpdate") { CheckUpdateScreen() }
            composable(route = "logViewer") { LogViewerScreen() }
            composable(route = "cacheCleanup") { CacheCleanupScreen() }
            composable(route = "backupRestore") { BackupRestoreScreen() }
            composable(
                route = "comicDetail/{id}",
                arguments = listOf(
                    navArgument(name = "id") { type = NavType.IntType; defaultValue = -1 }
                ),
            ) { backStackEntry ->
                val id = backStackEntry.arguments?.getInt("id") ?: -1
                ComicDetailScreen(id = id)
            }
            composable(
                route = "comicChapter/{id}?currentChapterId={currentChapterId}",
                arguments = listOf(
                    navArgument(name = "id") { type = NavType.IntType; defaultValue = -1 },
                    navArgument(name = "currentChapterId") { type = NavType.IntType; defaultValue = -1 }
                ),
            ) { backStackEntry ->
                val id = backStackEntry.arguments?.getInt("id") ?: -1
                val currentChapterId = backStackEntry.arguments?.getInt("currentChapterId") ?: -1
                ComicChapterScreen(comicId = id, currentChapterId = currentChapterId)
            }
            composable(
                route = "comicRead/{id}",
                arguments = listOf(
                    navArgument(name = "id") { type = NavType.IntType; defaultValue = -1 }
                ),
            ) { backStackEntry ->
                val id = backStackEntry.arguments?.getInt("id") ?: -1
                ComicReadScreen(comicId = id)
            }
            composable(
                route = "comicSearch?searchContent={searchContent}&excludedTags={excludedTags}",
                arguments = listOf(
                    navArgument(name = "searchContent") {
                        type = NavType.StringType
                        defaultValue = ""
                    },
                    navArgument(name = "excludedTags") {
                        type = NavType.StringType
                        defaultValue = ""
                    }
                ),
            ) { backStackEntry ->
                val restoredSearchContent = backStackEntry.savedStateHandle
                    .get<String>("searchContent")
                val restoredExcludedTags = backStackEntry.savedStateHandle
                    .get<String>("excludedTags")
                val searchContent = restoredSearchContent
                    ?: backStackEntry.arguments?.getString("searchContent").orEmpty()
                val encoded = restoredExcludedTags ?: backStackEntry.arguments?.getString("excludedTags")
                val excludedTags = androidx.compose.runtime.remember(encoded) { deserializeExcludedTags(encoded) }
                ComicSearchScreen(
                    initialSearchContent = searchContent,
                    initialExcludedTags = excludedTags
                )
            }
            composable(route = "extractCode") { ExtractCodeScreen() }
            composable(
                route = "comicSearchResult/{searchContent}?excludedTags={excludedTags}",
                arguments = listOf(
                    navArgument(name = "searchContent") { type = NavType.StringType },
                    navArgument(name = "excludedTags") {
                        type = NavType.StringType
                        defaultValue = ""
                    }
                ),
            ) { backStackEntry ->
                val searchContent = backStackEntry.arguments?.getString("searchContent") ?: ""
                val excludedTagsValue = backStackEntry.arguments?.getString("excludedTags") ?: ""
                val excludedTags = androidx.compose.runtime.remember(excludedTagsValue) { deserializeExcludedTags(excludedTagsValue) }
                val filter by comicViewModel.searchComicFilterState.collectAsStateWithLifecycle()
                if (filter.searchContent == searchContent && filter.excludedTags == excludedTags) {
                    ComicSearchResultScreen()
                } else {
                    // Don't start an old/empty pager for the one frame before route arguments arrive.
                    LaunchedEffect(searchContent, excludedTagsValue) {
                        comicViewModel.changeSearchComicContent(searchContent, excludedTags)
                    }
                }
            }
            composable(route = "comicRecommend") { ComicWeekRecommendScreen() }
            composable(
                route = "comment/{comicId}",
                arguments = listOf(
                    navArgument(name = "comicId") { type = NavType.IntType }
                ),
            ) { backStackEntry ->
                val comicId = backStackEntry.arguments?.getInt("comicId") ?: -1
                ComicCommentScreen(comicId = comicId)
            }
            composable(route = "sign") { SignInScreen() }
            composable(route = "download") { DownloadScreen() }
            composable(
                route = "downloadComicDetail/{id}",
                arguments = listOf(
                    navArgument(name = "id") { type = NavType.IntType; defaultValue = -1 }
                ),
            ) { backStackEntry ->
                val id = backStackEntry.arguments?.getInt("id") ?: -1
                DownloadComicDetailScreen(id = id)
            }
            composable(
                route = "localComicRead/{id}",
                arguments = listOf(
                    navArgument(name = "id") { type = NavType.IntType; defaultValue = -1 }
                ),
            ) { backStackEntry ->
                val id = backStackEntry.arguments?.getInt("id") ?: -1
                ComicReadScreen(comicId = id, localOnly = true)
            }
        }
    }
}

val LocalMainNavController = staticCompositionLocalOf<NavHostController> {
    error("none")
}

private tailrec fun android.content.Context.findActivity(): android.app.Activity? {
    return when (this) {
        is android.app.Activity -> this
        is android.content.ContextWrapper -> baseContext.findActivity()
        else -> null
    }
}
