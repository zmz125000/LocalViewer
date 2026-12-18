package com.hippo.ehviewer.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.asMutableState

internal enum class PluginConsent(val title: Int, val warning: Int, val url: String, val setting: com.ehviewer.core.preferences.PrefDelegate<Boolean>) {
    EasyTier(R.string.enable_easytier, R.string.warn_easytier, "https://github.com/EasyTier/Easytier", Settings.enableEasyTier),
    OpenList(R.string.enable_openlist, R.string.warn_openlist, "https://github.com/OpenListTeam/OpenList/", Settings.enableOpenList),
}

@Composable
internal fun pluginAction(plugin: PluginConsent, action: () -> Unit): () -> Unit {
    var asking by remember(plugin) { mutableStateOf(false) }
    val browser = LocalUriHandler.current
    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text(stringResource(plugin.title)) },
            text = {
                Column {
                    Text(stringResource(plugin.warning))
                    Text(
                        plugin.url,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 12.dp).clickable {
                            runCatching { browser.openUri(plugin.url) }
                        },
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    asking = false
                    if (Settings.pluginsEnabled.value) {
                        plugin.setting.value = true
                        action()
                    }
                }) { Text(stringResource(R.string.enable_plugin)) }
            },
            dismissButton = { TextButton(onClick = { asking = false }) { Text(stringResource(android.R.string.cancel)) } },
        )
    }
    return {
        if (Settings.pluginsEnabled.value) {
            if (plugin.setting.value) action() else asking = true
        }
    }
}

@Composable
internal fun PluginPreferences() {
    val master = Settings.pluginsEnabled.asMutableState()
    SwitchPreference(stringResource(R.string.enable_plugins), state = master)
    if (master.value) {
        for (plugin in PluginConsent.entries) {
            val enabled = plugin.setting.asMutableState()
            val enable = pluginAction(plugin) {}
            SwitchPreference(
                stringResource(plugin.title),
                state = object : MutableState<Boolean> by enabled {
                    override fun component2(): (Boolean) -> Unit = { value = it }

                    override var value: Boolean
                        get() = enabled.value
                        set(value) {
                            if (value) enable() else enabled.value = false
                        }
                },
            )
        }
    }
}
