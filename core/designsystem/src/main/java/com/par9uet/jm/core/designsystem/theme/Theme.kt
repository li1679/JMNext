package com.par9uet.jm.core.designsystem.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

@Immutable
data class ColorFamily(
    val color: Color,
    val onColor: Color,
    val colorContainer: Color,
    val onColorContainer: Color
)

@Immutable
data class ExtendedColorScheme(
    val contentTag: ColorFamily,
    val roleTag: ColorFamily,
    val workTag: ColorFamily,
)

fun extendedColorSchemeFor(colorScheme: ColorScheme): ExtendedColorScheme {
    val neutral = ColorFamily(
        color = colorScheme.onSurfaceVariant,
        onColor = colorScheme.surface,
        colorContainer = colorScheme.surfaceContainerLow,
        onColorContainer = colorScheme.onSurfaceVariant,
    )
    return ExtendedColorScheme(
        contentTag = neutral,
        roleTag = ColorFamily(colorScheme.secondary, colorScheme.onSecondary, colorScheme.secondaryContainer, colorScheme.onSecondaryContainer),
        workTag = ColorFamily(colorScheme.tertiary, colorScheme.onTertiary, colorScheme.tertiaryContainer, colorScheme.onTertiaryContainer),
    )
}
