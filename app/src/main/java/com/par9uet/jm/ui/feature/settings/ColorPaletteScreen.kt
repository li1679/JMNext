package com.par9uet.jm.ui.feature.settings

import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Colorize
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.par9uet.jm.core.designsystem.liquid.*
import com.par9uet.jm.core.designsystem.theme.MinimalDarkColorScheme
import com.par9uet.jm.core.designsystem.theme.MinimalLightColorScheme
import com.par9uet.jm.core.model.*
import com.par9uet.jm.data.storage.LocalSettingManager
import com.par9uet.jm.ui.component.CommonScaffold
import org.koin.compose.getKoin
import kotlin.math.roundToInt

internal fun presetLabel(preset: String) = when (preset) {
    COLOR_PALETTE_PRESET_CUSTOM -> "自定义"
    COLOR_PALETTE_PRESET_OCEAN -> "海洋青"
    COLOR_PALETTE_PRESET_SUNSET -> "日落橙"
    COLOR_PALETTE_PRESET_FOREST -> "森林绿"
    COLOR_PALETTE_PRESET_LAVENDER -> "薰衣紫"
    COLOR_PALETTE_PRESET_MONET -> "莫奈取色"
    else -> "墨白"
}

private data class Preset(val id: String, val colors: List<Color>)
private val seeds = listOf(
    Preset(COLOR_PALETTE_PRESET_OCEAN, listOf(Color(0xFF00696D), Color(0xFF4A6364), Color(0xFF48607E))),
    Preset(COLOR_PALETTE_PRESET_SUNSET, listOf(Color(0xFF8C5000), Color(0xFF735C2D), Color(0xFF9C4146))),
    Preset(COLOR_PALETTE_PRESET_FOREST, listOf(Color(0xFF2E6B3E), Color(0xFF4F6352), Color(0xFF38656A))),
    Preset(COLOR_PALETTE_PRESET_LAVENDER, listOf(Color(0xFF6750A4), Color(0xFF625B71), Color(0xFF7D5260))),
)

private fun ColorScheme.roles() = listOf(primary, secondary, tertiary, error)
private val roles = listOf("主色", "辅助色", "强调色", "错误色")

@Composable
fun ColorPaletteScreen(localSettingManager: LocalSettingManager = getKoin().get()) {
    val settings by localSettingManager.localSettingState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val dark = when (settings.theme) {
        "dark" -> true
        "light" -> false
        else -> isSystemInDarkTheme()
    }
    val presets = remember(context, dark) {
        buildList {
            val base = if (dark) MinimalDarkColorScheme else MinimalLightColorScheme
            add(Preset(COLOR_PALETTE_PRESET_DEFAULT, base.roles().take(3)))
            if (Build.VERSION.SDK_INT >= 31) {
                val dynamic = if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
                add(Preset(COLOR_PALETTE_PRESET_MONET, dynamic.roles().take(3)))
            }
            addAll(seeds)
        }
    }
    val theme = MaterialTheme.colorScheme
    val applied = theme.roles()
    val custom = listOf(settings.customColorPrimary, settings.customColorSecondary, settings.customColorTertiary, settings.customColorError)
    val current = if (custom.any { it != null }) COLOR_PALETTE_PRESET_CUSTOM else settings.colorPalettePreset
    val values = custom.mapIndexed { index, raw -> raw?.toColorOrNull() ?: applied[index] }
    var editing by rememberSaveable { mutableStateOf<Int?>(null) }

    CommonScaffold(title = "调色板") {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                modifier = Modifier.widthIn(max = 640.dp).fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(22.dp)
            ) {
                item {
                    Column(
                        Modifier.fillMaxWidth().liquidGlass(24.dp).padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Text(presetLabel(current), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Row(Modifier.fillMaxWidth().height(64.dp).clip(MaterialTheme.shapes.medium)) {
                            applied.forEachIndexed { index, color ->
                                Box(Modifier.weight(if (index == 0) 2f else 1f).fillMaxHeight().background(color)
                                    .semantics { contentDescription = "${roles[index]} ${color.toArgbHex()}" })
                            }
                        }
                    }
                }
                item {
                    SettingsSection("预设方案") {
                        Column(Modifier.selectableGroup()) {
                            presets.forEach { preset ->
                                val selected = current == preset.id
                                val surface by animateColorAsState(
                                    if (selected) theme.primaryContainer else Color.Transparent,
                                    label = "preset"
                                )
                                Row(
                                    Modifier.fillMaxWidth().mirrorOrigin()
                                        .selectable(selected, role = Role.RadioButton) {
                                            if (!selected) localSettingManager.setPalette(preset.id)
                                        }
                                        .background(surface).heightIn(min = 58.dp).padding(horizontal = 18.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                                ) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        preset.colors.forEach { color ->
                                            Box(Modifier.size(22.dp).background(color, CircleShape))
                                        }
                                    }
                                    val tint = if (selected) theme.onPrimaryContainer else theme.onSurface
                                    Text(
                                        presetLabel(preset.id), modifier = Modifier.weight(1f), color = tint,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                                    )
                                    if (selected) Icon(Icons.Rounded.Check, null, tint = tint)
                                }
                            }
                        }
                    }
                }
                item {
                    SettingsSection("自定义颜色") {
                        roles.forEachIndexed { index, label ->
                            val color = values[index]
                            Row(
                                Modifier.fillMaxWidth().clickable { editing = index }.heightIn(min = 64.dp)
                                    .padding(horizontal = 18.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(Modifier.size(36.dp).background(color, MaterialTheme.shapes.small))
                                Column(Modifier.weight(1f)) {
                                    Text(label, style = MaterialTheme.typography.bodyLarge)
                                    Text(color.toArgbHex(), style = MaterialTheme.typography.labelMedium, color = theme.onSurfaceVariant)
                                }
                                Icon(Icons.Rounded.Colorize, null, tint = theme.primary)
                            }
                        }
                    }
                }
                if (current != COLOR_PALETTE_PRESET_DEFAULT) item {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        TextButton(
                            onClick = { localSettingManager.setPalette(COLOR_PALETTE_PRESET_DEFAULT) },
                            modifier = Modifier.mirrorOrigin().jellyPress()
                        ) {
                            Icon(Icons.Rounded.RestartAlt, null)
                            Spacer(Modifier.width(6.dp))
                            Text("恢复默认配色")
                        }
                    }
                }
            }
        }
    }
    editing?.let { index ->
        ColorPickerDialog(roles[index], values[index], onDismiss = { editing = null }) { color ->
            // 一次更新四项，避免切换到自定义主题时短暂闪回默认色。
            val selected = values.map { it.toArgbHex() }.toMutableList()
            selected[index] = color.toArgbHex()
            localSettingManager.setPalette(
                COLOR_PALETTE_PRESET_CUSTOM, selected[0], selected[1], selected[2], selected[3]
            )
            editing = null
        }
    }
}

@Composable
private fun ColorPickerDialog(label: String, initial: Color, onDismiss: () -> Unit, onConfirm: (Color) -> Unit) {
    val argb = initial.toArgb()
    var red by rememberSaveable { mutableIntStateOf((argb shr 16) and 255) }
    var green by rememberSaveable { mutableIntStateOf((argb shr 8) and 255) }
    var blue by rememberSaveable { mutableIntStateOf(argb and 255) }
    val color = Color(red, green, blue)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("调整$label") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(Modifier.fillMaxWidth().height(82.dp).background(color, MaterialTheme.shapes.large))
                Text(color.toArgbHex(), style = MaterialTheme.typography.labelLarge)
                ColorChannel("红", red, Color(0xFFDD4657)) { red = it }
                ColorChannel("绿", green, Color(0xFF18815B)) { green = it }
                ColorChannel("蓝", blue, Color(0xFF385BF0)) { blue = it }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(color) }, modifier = Modifier.mirrorOrigin()) { Text("应用") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

@Composable
private fun ColorChannel(label: String, value: Int, color: Color, change: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Slider(
            value.toFloat(), onValueChange = { change(it.roundToInt().coerceIn(0, 255)) },
            modifier = Modifier.weight(1f).semantics { contentDescription = "$label 色通道" }, valueRange = 0f..255f,
            colors = SliderDefaults.colors(thumbColor = color, activeTrackColor = color)
        )
        Text("$value", style = MaterialTheme.typography.labelLarge, modifier = Modifier.widthIn(min = 32.dp))
    }
}

private fun String.toColorOrNull(): Color? {
    val raw = removePrefix("#")
    return (if (raw.length == 6) "FF$raw" else raw).toLongOrNull(16)?.let { Color(it.toInt()) }
}

private fun Color.toArgbHex() = "#${toArgb().toUInt().toString(16).uppercase().padStart(8, '0')}"
