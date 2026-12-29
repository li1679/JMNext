package com.par9uet.jm.core.designsystem.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.par9uet.jm.core.designsystem.liquid.liquidGlass
import com.par9uet.jm.core.designsystem.liquid.mirrorOrigin

data class SelectOption(val label: String, val value: String)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SelectDialog(
    title: String,
    value: String?,
    selectOptionList: List<SelectOption> = listOf(),
    onSelect: (String) -> Unit = {},
    onDismissRequest: () -> Unit = {},
    mirrorSelection: Boolean = false,
) {
    BasicAlertDialog(onDismissRequest = onDismissRequest) {
        val windowHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
        val colors = MaterialTheme.colorScheme
        Column(Modifier.liquidGlass(26.dp)) {
            Text(title, modifier = Modifier.fillMaxWidth().padding(22.dp), style = MaterialTheme.typography.titleLarge)
            HorizontalDivider(thickness = 0.5.dp)
            LazyColumn(
                state = rememberLazyListState((selectOptionList.indexOfFirst { it.value == value } - 2).coerceAtLeast(0)),
                modifier = Modifier.fillMaxWidth().heightIn(max = windowHeight * 0.58f)
                    .weight(1f, fill = false).selectableGroup(),
            ) {
                items(selectOptionList, key = { it.value }) { option ->
                    val selected = option.value == value
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .then(if (mirrorSelection) Modifier.mirrorOrigin() else Modifier)
                            .selectable(
                                selected = selected,
                                onClick = { onSelect(option.value) },
                                role = Role.RadioButton,
                            )
                            .heightIn(min = 52.dp)
                            .padding(horizontal = 22.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = option.label,
                            modifier = Modifier.weight(1f),
                            style = if (selected) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge,
                            color = if (selected) colors.primary else colors.onSurface,
                        )
                        if (selected) Icon(Icons.Rounded.Check, null, tint = colors.primary)
                    }
                }
            }
            HorizontalDivider(thickness = 0.5.dp)
            Row(Modifier.padding(vertical = 6.dp, horizontal = 12.dp)) {
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onDismissRequest) { Text("取消") }
            }
        }
    }
}
