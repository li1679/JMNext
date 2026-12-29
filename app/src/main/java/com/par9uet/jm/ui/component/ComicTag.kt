package com.par9uet.jm.ui.component

import android.net.Uri
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.par9uet.jm.navigation.LocalMainNavController
import com.par9uet.jm.core.designsystem.theme.ColorFamily
import com.par9uet.jm.core.designsystem.theme.ExtendedTheme

/** Subtle semantic tints distinguish roles, works and general tags. */
@Composable
private fun ComicTag(label: String, family: ColorFamily) {
    val mainNavController = LocalMainNavController.current
    AssistChip(
        border = null,
        colors = AssistChipDefaults.assistChipColors(
            containerColor = family.colorContainer,
            labelColor = family.onColorContainer,
        ),
        onClick = {
            mainNavController.navigate("comicSearchResult/${Uri.encode(label)}")
        },
        label = { Text(text = label) }
    )
}

@Composable
fun ComicContentTag(label: String) = ComicTag(label, ExtendedTheme.colors.contentTag)

@Composable
fun ComicRoleTag(label: String) = ComicTag(label, ExtendedTheme.colors.roleTag)

@Composable
fun ComicWorkTag(label: String) = ComicTag(label, ExtendedTheme.colors.workTag)
