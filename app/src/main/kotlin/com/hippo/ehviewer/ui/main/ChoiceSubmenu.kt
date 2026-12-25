package com.hippo.ehviewer.ui.main

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

@Composable
internal fun <T> ChoiceSubmenu(
    title: String,
    selected: T,
    choices: Iterable<T>,
    label: @Composable (T) -> String,
    enabled: (T) -> Boolean = { true },
    header: @Composable (() -> Unit)? = null,
    choiceRow: (@Composable (T, () -> Unit, () -> Unit) -> Unit)? = null,
    onSelect: (T) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        DropdownMenuItem(
            text = {
                Column {
                    Text(title)
                    Text(label(selected), style = MaterialTheme.typography.bodySmall)
                }
            },
            onClick = { expanded = true },
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            header?.invoke()
            choices.forEach { choice ->
                if (choiceRow != null) {
                    choiceRow(choice, {
                        expanded = false
                        onSelect(choice)
                    }, { expanded = false })
                    return@forEach
                }
                DropdownMenuItem(
                    text = { Text(label(choice)) },
                    trailingIcon = { if (choice == selected) Icon(Icons.Default.Check, null) },
                    enabled = enabled(choice),
                    onClick = {
                        expanded = false
                        onSelect(choice)
                    },
                )
            }
        }
    }
}
