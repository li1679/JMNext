package com.par9uet.jm.core.designsystem.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.materialkolor.PaletteStyle
import com.materialkolor.rememberDynamicColorScheme
import com.par9uet.jm.core.common.LAUNCH_THEME_KEY_DARK
import com.par9uet.jm.core.common.LAUNCH_THEME_PREFS
import com.par9uet.jm.core.designsystem.liquid.MirrorHost
import com.par9uet.jm.core.designsystem.liquid.MotionEnvironment
import com.par9uet.jm.core.designsystem.util.PlaceholderHost
import com.par9uet.jm.core.model.COLOR_PALETTE_PRESET_DEFAULT
import com.par9uet.jm.core.model.COLOR_PALETTE_PRESET_FOREST
import com.par9uet.jm.core.model.COLOR_PALETTE_PRESET_LAVENDER
import com.par9uet.jm.core.model.COLOR_PALETTE_PRESET_MONET
import com.par9uet.jm.core.model.COLOR_PALETTE_PRESET_OCEAN
import com.par9uet.jm.core.model.COLOR_PALETTE_PRESET_SUNSET
import com.par9uet.jm.data.storage.LocalSettingManager
import org.koin.compose.getKoin

val LocalExtendedColors = staticCompositionLocalOf<ExtendedColorScheme> {
    error("No extended color scheme provided")
}

object ExtendedTheme {
    val colors: ExtendedColorScheme
        @Composable
        get() = LocalExtendedColors.current
}

/**
 * 各预设的种子色。整套 ColorScheme 由种子经 HCT 推导，不要手工逐个覆盖强调色，
 * 否则 surface 系列不跟着变、各预设观感趋同。默认预设走手写中性板，不在此列。
 */
private data class ThemeSelection(
    val theme: String,
    val colorPalettePreset: String,
    val customColorPrimary: String?,
    val customColorSecondary: String?,
    val customColorTertiary: String?,
    val customColorError: String?,
) {
    fun seedColor(): Color = customColorPrimary?.toColorOrNull() ?: when (colorPalettePreset) {
        COLOR_PALETTE_PRESET_OCEAN -> Color(0xFF00696D)
        COLOR_PALETTE_PRESET_SUNSET -> Color(0xFF8C5000)
        COLOR_PALETTE_PRESET_FOREST -> Color(0xFF2E6B3E)
        COLOR_PALETTE_PRESET_LAVENDER -> Color(0xFF6750A4)
        else -> Color(0xFF4F5F7F)
    }
}

@Composable
fun AppTheme(
    localSettingManager: LocalSettingManager = getKoin().get(),
    content: @Composable () -> Unit
) {
    val settings = localSettingManager.localSettingState.collectAsStateWithLifecycle()
    // Changes to reader, queue or privacy preferences don't invalidate the theme tree.
    val setting by remember(settings) {
        derivedStateOf {
            with(settings.value) {
                ThemeSelection(theme, colorPalettePreset, customColorPrimary, customColorSecondary,
                    customColorTertiary, customColorError)
            }
        }
    }
    val context = LocalContext.current
    val isDark = when (setting.theme) {
        "auto" -> isSystemInDarkTheme()
        "dark" -> true
        else -> false
    }
    // 仅当用户选择「莫奈取色」预设时才用系统动态色，其余一律走种子色推导
    val supportDynamic = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val useMonet = setting.colorPalettePreset == COLOR_PALETTE_PRESET_MONET && supportDynamic
    // 默认预设 + 未自定义主色时使用墨白配色；一旦用户自己取了色，
    // 说明他要的就是彩色，此时回到种子推导
    val useMinimal = setting.colorPalettePreset == COLOR_PALETTE_PRESET_DEFAULT &&
        setting.customColorPrimary.isNullOrBlank()

    val colorScheme: ColorScheme = when {
        useMonet && isDark -> remember(context, context.resources.configuration) { dynamicDarkColorScheme(context) }
        useMonet -> remember(context, context.resources.configuration) { dynamicLightColorScheme(context) }
        useMinimal && isDark -> MinimalDarkColorScheme
        useMinimal -> MinimalLightColorScheme
        else -> rememberDynamicColorScheme(
            seedColor = setting.seedColor(),
            isDark = isDark,
            isAmoled = false,
            // 用户未单独指定的 role 传 null，由种子和谐推导
            secondary = setting.customColorSecondary?.toColorOrNull(),
            tertiary = setting.customColorTertiary?.toColorOrNull(),
            error = setting.customColorError?.toColorOrNull(),
            style = PaletteStyle.TonalSpot,
        )
    }
    val extendedColorScheme = remember(colorScheme) { extendedColorSchemeFor(colorScheme) }

    // 明文标记供 MainActivity 在 onCreate 阶段挑选启动窗口背景，
    // 那里无法承受解密加密 prefs 的代价
    LaunchedEffect(isDark) {
        runCatching {
            val prefs = context.getSharedPreferences(LAUNCH_THEME_PREFS, Context.MODE_PRIVATE)
            if (prefs.getBoolean(LAUNCH_THEME_KEY_DARK, !isDark) != isDark) {
                prefs.edit().putBoolean(LAUNCH_THEME_KEY_DARK, isDark).apply()
            }
        }
    }

    // 切换深浅色时同步刷新系统栏图标颜色
    val view = LocalView.current
    if (!view.isInEditMode) {
        DisposableEffect(isDark) {
            // 必须走 findActivity()：view.context 未必是 Activity
            //（对话框窗口、ComposeView 容器等），直接转型会 ClassCastException
            val window = view.context.findActivity()?.window
            if (window != null) {
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = !isDark
                controller.isAppearanceLightNavigationBars = !isDark
            }
            onDispose {}
        }
    }

    CompositionLocalProvider(LocalExtendedColors provides extendedColorScheme) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = AppTypography,
            shapes = AppShapes,
        ) {
            MotionEnvironment {
                MirrorHost {
                    PlaceholderHost {
                        Surface(
                            modifier = Modifier.fillMaxSize(),
                            color = colorScheme.background,
                            content = content
                        )
                    }
                }
            }
        }
    }
}

private fun String.toColorOrNull(): Color? = runCatching {
    val hex = removePrefix("#")
    val value = if (hex.length == 6) "FF$hex".toLong(16) else hex.toLong(16)
    Color(value.toInt())
}.getOrNull()

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
