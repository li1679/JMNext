package com.par9uet.jm.ui.feature.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.NavigateBefore
import androidx.compose.material.icons.automirrored.filled.NavigateNext
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.par9uet.jm.core.designsystem.liquid.jellyPress
import com.par9uet.jm.core.designsystem.liquid.liquidGlass
import com.par9uet.jm.core.designsystem.liquid.overlayHitShield
import kotlin.math.roundToInt

@Composable
internal fun ToolsBar(
    currentIndex: Int,
    pageCount: Int,
    previousChapterEnabled: Boolean,
    nextChapterEnabled: Boolean,
    chaptersAvailable: Boolean,
    active: Boolean,
    onPreviousChapter: () -> Unit,
    onNextChapter: () -> Unit,
    onSelectChapter: () -> Unit,
    onMode: () -> Unit,
    onPageSelected: (Int) -> Unit
) {
    val lastIndex = (pageCount - 1).coerceAtLeast(0)
    var preview by remember(active, pageCount) { mutableStateOf<Float?>(null) }
    val sliderValue = preview ?: currentIndex.coerceIn(0, lastIndex).toFloat()
    val shownPage = (sliderValue.roundToInt() + 1).coerceAtMost(pageCount)

    Column(
        modifier = Modifier
            .widthIn(max = 560.dp)
            .fillMaxWidth()
            .liquidGlass(26.dp)
            .overlayHitShield()
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Preview locally while scrubbing. A drag across 500 pages is one jump.
            Slider(
                value = sliderValue,
                onValueChange = { preview = it },
                onValueChangeFinished = {
                    preview?.roundToInt()?.let(onPageSelected)
                    preview = null
                },
                valueRange = 0f..lastIndex.coerceAtLeast(1).toFloat(),
                enabled = active && lastIndex > 0,
                modifier = Modifier.weight(1f).semantics {
                    contentDescription = "阅读进度，第 $shownPage 页，共 $pageCount 页"
                }
            )
            Text(
                text = "$shownPage / $pageCount",
                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.SemiBold,
                color = if (preview != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                maxLines = 1
            )
        }
        Row(Modifier.fillMaxWidth()) {
            ReaderAction(Modifier.weight(1f), Icons.AutoMirrored.Filled.NavigateBefore,
                "上一章", active && previousChapterEnabled, onPreviousChapter)
            ReaderAction(Modifier.weight(1f), Icons.AutoMirrored.Filled.MenuBook,
                "目录", active && chaptersAvailable, onSelectChapter)
            ReaderAction(Modifier.weight(1f), Icons.Rounded.Tune, "模式", active, onMode)
            ReaderAction(Modifier.weight(1f), Icons.AutoMirrored.Filled.NavigateNext,
                "下一章", active && nextChapterEnabled, onNextChapter)
        }
    }
}

@Composable
private fun ReaderAction(
    modifier: Modifier,
    image: ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.38f)
    Column(
        modifier = modifier.heightIn(min = 52.dp)
            .jellyPress()
            .clip(MaterialTheme.shapes.large)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
    ) {
        Icon(image, contentDescription = null, tint = color, modifier = Modifier.size(22.dp))
        Text(
            text = label,
            color = color,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
