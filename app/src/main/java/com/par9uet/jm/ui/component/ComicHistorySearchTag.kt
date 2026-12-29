package com.par9uet.jm.ui.component

import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import com.par9uet.jm.core.designsystem.liquid.jellyPress

@Composable
fun ComicSearchHistoryTag(label: String, onClick: () -> Unit = {}) {
    AssistChip(
        modifier = Modifier.jellyPress(),
        shape = MaterialTheme.shapes.large,
        border = null,
        onClick = onClick,
        label = {
            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        colors = AssistChipDefaults.assistChipColors(
            containerColor = MaterialTheme.colorScheme.surface,
            labelColor = MaterialTheme.colorScheme.onSurface,
        )
    )
}
