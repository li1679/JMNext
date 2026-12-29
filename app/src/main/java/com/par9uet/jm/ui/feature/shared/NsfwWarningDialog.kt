package com.par9uet.jm.ui.feature.shared

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.par9uet.jm.core.designsystem.liquid.jellyPress
import com.par9uet.jm.core.designsystem.liquid.liquidGlass

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NsfwWarningDialog(onAccept: (Boolean) -> Unit, onDismiss: () -> Unit) {
    var rememberChoice by remember { mutableStateOf(false) }
    BasicAlertDialog(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().liquidGlass(26.dp)
                .verticalScroll(rememberScrollState()).padding(22.dp),
        ) {
            Text("内容提醒", style = MaterialTheme.typography.headlineSmall)
            Text(
                "本应用含有成人内容，请确认周围环境适合阅读。",
                Modifier.padding(top = 10.dp, bottom = 14.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge,
            )
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .toggleable(rememberChoice, role = Role.Checkbox) { rememberChoice = it },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(rememberChoice, onCheckedChange = null)
                Text("不再提醒", Modifier.padding(start = 12.dp))
            }
            Row(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onDismiss) { Text("仅本次") }
                Button(onClick = { onAccept(rememberChoice) }, modifier = Modifier.jellyPress()) { Text("继续阅读") }
            }
        }
    }
}
