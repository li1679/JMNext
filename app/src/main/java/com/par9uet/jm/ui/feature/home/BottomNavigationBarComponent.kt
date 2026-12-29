package com.par9uet.jm.ui.feature.home

import android.os.SystemClock
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.PersonOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import com.par9uet.jm.core.designsystem.theme.AppShapes
import com.par9uet.jm.core.designsystem.theme.AppTypography
import com.par9uet.jm.core.designsystem.theme.MinimalLightColorScheme
import com.par9uet.jm.core.designsystem.liquid.jellyPress
import com.par9uet.jm.core.designsystem.liquid.liquidGlass
import com.par9uet.jm.core.designsystem.liquid.overlayHitShield
import com.par9uet.jm.ui.component.DockAnchors

/** 底部导航的目标页，NavigationBar 与 NavigationRail 共用 */
private enum class TabDestination(route: String, label: String) {
    Home("home", "首页"),
    Category("category", "分类"),
    Collect("collect", "收藏"),
    User("user", "我的");

    val route = route
    val label = label
}

/** 图标不设 contentDescription：文字标签已提供无障碍名称，重复会被读两遍 */
@Composable
private fun TabDestination.TabIcon() {
    when (this) {
        TabDestination.Home -> Icon(Icons.Rounded.Home, contentDescription = null)
        TabDestination.Category -> Icon(Icons.Rounded.GridView, contentDescription = null)
        TabDestination.Collect -> Icon(Icons.Rounded.BookmarkBorder, contentDescription = null)
        TabDestination.User -> Icon(Icons.Rounded.PersonOutline, contentDescription = null)
    }
}

@Composable
private fun currentTabRoute(navController: NavHostController): String? {
    val backStackEntryState by navController.currentBackStackEntryAsState()
    return backStackEntryState?.destination?.route
}

/**
 * 切换主 Tab，三个参数缺一不可：
 * saveState/restoreState 保住各 Tab 的滚动位置与已加载数据；
 * popUpTo 起始页避免来回切换把返回栈堆满；launchSingleTop 防止重复入栈。
 */
private fun NavHostController.switchTab(route: String) {
    navigate(route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

@Composable
private fun rememberTabClick(navController: NavHostController): (String) -> Unit {
    val events = LocalTabScrollEvents.current
    val timeout = LocalViewConfiguration.current.doubleTapTimeoutMillis
    return remember(navController, events, timeout) {
        val tracker = TabDoubleTapTracker(timeout)
        val onClick: (String) -> Unit = { route ->
            if (tracker.click(route, SystemClock.uptimeMillis())) {
                events?.tryEmit(route)
            }
            if (navController.currentDestination?.route != route) navController.switchTab(route)
        }
        onClick
    }
}

@Composable
fun BottomNavigationBarComponent(modifier: Modifier = Modifier) {
    val tabNavController = LocalTabNavController.current
    val onTabClick = rememberTabClick(tabNavController)
    val currentRoute = currentTabRoute(tabNavController)
    LiquidDock(modifier, currentRoute, onTabClick)
}

@Composable
private fun LiquidDock(modifier: Modifier, currentRoute: String?, onTabClick: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val anchors = remember { DockAnchors() }
    val selectedIndex = TabDestination.entries.indexOfFirst { it.route == currentRoute }.coerceAtLeast(0)
    Row(
        modifier.widthIn(max = 454.dp).fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 10.dp)
            .shadow(8.dp, CircleShape, clip = false)
            .liquidGlass(radius = 64.dp)
            .overlayHitShield()
            .padding(5.dp)
            .then(anchors.indicator(selectedIndex, colors.primaryContainer, 0.dp))
            .selectableGroup(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TabDestination.entries.forEachIndexed { index, destination ->
            val selected = index == selectedIndex
            Column(
                modifier = Modifier.weight(1f).then(anchors.item(index))
                    .heightIn(min = 54.dp).jellyPress().clip(CircleShape)
                    .selectable(selected = selected, role = Role.Tab) { onTabClick(destination.route) }
                    .padding(vertical = 5.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                destination.DockLabel(selected)
            }
        }
    }
}

/** Keep tint animation frames local to the changing tab, not the lens and layout. */
@Composable
private fun TabDestination.DockLabel(selected: Boolean) {
    val colors = MaterialTheme.colorScheme
    val tint by animateColorAsState(
        if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant,
        label = "navigationInk",
    )
    CompositionLocalProvider(LocalContentColor provides tint) { TabIcon() }
    Text(
        label, style = MaterialTheme.typography.labelSmall,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
        color = tint, maxLines = 1,
    )
}

@Preview(widthDp = 390, heightDp = 136, showBackground = true)
@Composable
fun DockPreview() {
    MaterialTheme(colorScheme = MinimalLightColorScheme, typography = AppTypography, shapes = AppShapes) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), contentAlignment = Alignment.Center) {
            LiquidDock(Modifier, "home") {}
        }
    }
}

@Composable
fun NavigationRailComponent() {
    val tabNavController = LocalTabNavController.current
    val onTabClick = rememberTabClick(tabNavController)
    val currentRoute = currentTabRoute(tabNavController)

    val itemColors = NavigationRailItemDefaults.colors(
        selectedIconColor = MaterialTheme.colorScheme.onSecondaryContainer,
        selectedTextColor = MaterialTheme.colorScheme.onSurface,
        indicatorColor = MaterialTheme.colorScheme.secondaryContainer,
        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    NavigationRail(
        modifier = Modifier.padding(start = 12.dp, top = 10.dp, bottom = 10.dp).liquidGlass(),
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
    ) {
        TabDestination.entries.forEach { destination ->
            NavigationRailItem(
                modifier = Modifier.jellyPress(),
                colors = itemColors,
                icon = { destination.TabIcon() },
                label = { Text(destination.label) },
                selected = currentRoute == destination.route,
                onClick = { onTabClick(destination.route) }
            )
        }
    }
}
