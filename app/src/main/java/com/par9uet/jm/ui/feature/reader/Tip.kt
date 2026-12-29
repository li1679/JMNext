package com.par9uet.jm.ui.feature.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.par9uet.jm.core.designsystem.liquid.jellyPress

@Composable
internal fun Tip(vertical: Boolean, onDismiss: () -> Unit) {
    Box(
        Modifier.fillMaxSize()
            .background(Color.Black.copy(alpha = 0.73f))
            .clickable(onClickLabel = "关闭手势提示", onClick = onDismiss)
            .drawBehind {
                val line = Color.White.copy(alpha = 0.42f)
                for (i in 1..2) {
                    val x = size.width * i / 3
                    val y = size.height * i / 3
                    if (vertical) drawLine(line, Offset(0f, y), Offset(size.width, y))
                    else drawLine(line, Offset(x, 0f), Offset(x, size.height))
                }
            },
        contentAlignment = Alignment.Center
    ) {
        if (vertical) {
            Column(Modifier.fillMaxHeight(), verticalArrangement = Arrangement.SpaceAround) {
                Hint(Icons.Rounded.KeyboardArrowUp, "上一页")
                Hint(Icons.Rounded.Tune, "工具栏")
                Hint(Icons.Rounded.KeyboardArrowDown, "下一页")
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
                Hint(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "上一页")
                Hint(Icons.Rounded.Tune, "工具栏")
                Hint(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "下一页")
            }
        }
        Button(
            modifier = Modifier.align(if (vertical) Alignment.CenterEnd else Alignment.BottomCenter)
                .navigationBarsPadding().padding(16.dp).jellyPress(),
            onClick = onDismiss,
        ) { Text("开始阅读") }
    }
}

@Composable
private fun Hint(image: ImageVector, label: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(image, contentDescription = null, tint = Color.White, modifier = Modifier.size(26.dp))
        Text(label, color = Color.White, style = MaterialTheme.typography.titleSmall)
    }
}
