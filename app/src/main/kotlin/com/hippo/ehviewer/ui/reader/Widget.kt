package com.hippo.ehviewer.ui.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ehviewer.core.ui.component.Slider
import com.hippo.ehviewer.ui.theme.DarkSwitchTheme

@Composable
fun SpinnerChoice(
    title: String,
    entries: Array<String>,
    values: List<Int>,
    field: MutableState<Int>,
    onSelected: (Int) -> Unit = { field.value = it },
) {
    val value by field
    var dropdown by remember { mutableStateOf(false) }
    val data = entries zip values
    val selected = data.firstOrNull { it.second == value } ?: data.firstOrNull() ?: return
    Row(
        modifier = Modifier.fillMaxWidth().height(48.dp).clickable { dropdown = true }.padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = title, modifier = Modifier.weight(0.5f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(modifier = Modifier.weight(0.5f)) {
            Text(text = selected.first, modifier = Modifier.weight(1f))
            Icon(
                imageVector = Icons.Default.KeyboardArrowDown,
                contentDescription = null,
                modifier = Modifier.size(24.dp),
            )
            DropdownMenu(expanded = dropdown, onDismissRequest = { dropdown = false }) {
                data.forEach { (k, v) ->
                    DropdownMenuItem(
                        text = { Text(text = k) },
                        onClick = {
                            dropdown = false
                            onSelected(v)
                        },
                        modifier = Modifier.width(192.dp),
                        leadingIcon = {
                            if (selected.second == v) {
                                Icon(imageVector = Icons.Default.Check, contentDescription = null)
                            }
                        },
                    )
                }
            }
        }
    }
}

/** Multiple checked options; keep the menu open while changing selections. */
@Composable
fun ToggleMenuChoice(
    title: String,
    selectedValue: String,
    options: List<Pair<String, MutableState<Boolean>>>,
    onOptionChanged: (MutableState<Boolean>, Boolean) -> Unit = { _, _ -> },
) {
    var expanded by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth().height(48.dp).clickable { expanded = true }.padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(selectedValue, modifier = Modifier.weight(1f))
        Box {
            Icon(Icons.Default.KeyboardArrowDown, contentDescription = null, modifier = Modifier.size(24.dp))
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                options.forEach { (label, field) ->
                    DropdownMenuItem(
                        text = { Text(label) },
                        onClick = {
                            val checked = !field.value
                            field.value = checked
                            onOptionChanged(field, checked)
                        },
                        trailingIcon = {
                            Box(modifier = Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                                if (field.value) Icon(Icons.Default.Check, contentDescription = null)
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
fun SwitchChoice(
    title: String,
    field: MutableState<Boolean>,
    summary: String? = null,
    enabled: Boolean = true,
) {
    SwitchChoice(title, field.value, { field.value = it }, summary, enabled)
}

@Composable
fun SwitchChoice(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    summary: String? = null,
    enabled: Boolean = true,
) {
    val contentAlpha = if (enabled) 1f else 0.38f
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (summary == null) Modifier.height(48.dp) else Modifier)
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = if (summary == null) 0.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(text = title, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = contentAlpha))
            if (summary != null) {
                Text(
                    text = summary,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f * contentAlpha),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        DarkSwitchTheme {
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                enabled = enabled,
            )
        }
    }
}

@Composable
fun SliderChoice(
    startSlot: @Composable () -> Unit,
    endSlot: @Composable () -> Unit,
    range: IntRange,
    field: MutableState<Int>,
    steps: Int = range.last - range.first - 1,
) {
    var value by field
    val clamped = value.coerceIn(range.first, range.last)
    if (clamped != value) {
        SideEffect { value = clamped }
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        startSlot()
        Slider(
            value = clamped,
            onValueChange = { value = it },
            modifier = Modifier.weight(1f).padding(8.dp),
            valueRange = range,
            steps = steps,
        )
        endSlot()
    }
}

/**
 * Slider that writes [field] when the drag ends. The label follows the finger.
 * A live write would re-decode a camera RAW on every tick.
 */
@Composable
fun CommitSliderChoice(
    title: String,
    range: IntRange,
    field: MutableState<Int>,
    valueText: (Int) -> String,
    summary: String? = null,
    steps: Int = range.last - range.first - 1,
) {
    var value by field
    var drag by remember(value) { mutableIntStateOf(value.coerceIn(range.first, range.last)) }
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(text = title, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (summary != null) {
            Text(
                text = summary,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Slider(
                value = drag,
                onValueChange = { drag = it },
                modifier = Modifier.weight(1f).padding(end = 8.dp),
                valueRange = range,
                steps = steps,
                onValueChangeFinished = { value = drag },
            )
            Text(text = valueText(drag), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
