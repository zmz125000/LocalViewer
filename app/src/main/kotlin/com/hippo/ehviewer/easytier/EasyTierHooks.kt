package com.hippo.ehviewer.easytier

import android.app.Application
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.ehviewer.core.i18n.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.ui.destinations.EasyTierScreenDestination
import com.hippo.ehviewer.ui.easytier.EasyTierDialog
import com.hippo.ehviewer.ui.easytier.rememberEasyTierStartButtonAction
import com.hippo.ehviewer.ui.settings.PluginConsent
import com.hippo.ehviewer.ui.settings.PreferenceHeader
import com.hippo.ehviewer.ui.settings.pluginAction
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import com.ramcosta.composedestinations.spec.DestinationSpec
import com.ramcosta.composedestinations.spec.Direction
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.channels.AsynchronousSocketChannel

internal object EasyTierHooks {
    val settingsNestedDestinations: Set<DestinationSpec> = setOf(EasyTierScreenDestination)

    val proxyActive: Boolean
        get() = EasyTierProxy.active

    fun init(app: Application) = EasyTierRuntime.init(app)

    fun onAppForegroundChanged(foreground: Boolean) = EasyTierRuntime.onAppForegroundChanged(foreground)

    fun onScreenPowerChanged(screenOn: Boolean) = EasyTierRuntime.onScreenPowerChanged(screenOn)

    fun createSocket(): Socket = EasyTierProxy.socket()

    fun proxyEndpointFor(address: InetAddress): InetSocketAddress? = EasyTierProxy.endpointFor(address)

    fun proxyHandshake(channel: AsynchronousSocketChannel, target: InetSocketAddress, timeoutMs: Long) = EasyTierProxy.handshake(channel, target, timeoutMs)

    @Composable
    fun SettingsEntry(navigator: DestinationsNavigator) {
        if (Settings.pluginsEnabled.collectAsState().value && Settings.enableEasyTier.collectAsState().value) {
            PreferenceHeader(
                icon = Icons.Default.Hub,
                title = R.string.settings_easytier,
                childRoute = EasyTierScreenDestination,
                navigator = navigator,
            )
        }
    }

    @Composable
    fun BrowseTopBarAction(navigate: (Direction) -> Unit) {
        val plugins by Settings.pluginsEnabled.collectAsState()
        if (!plugins) return
        var showEasyTierDialog by remember { mutableStateOf(false) }
        val easyTierState by EasyTierRuntime.state.collectAsState()
        val startProxy = pluginAction(PluginConsent.EasyTier, rememberEasyTierStartButtonAction())
        val configureProxy = pluginAction(PluginConsent.EasyTier) { showEasyTierDialog = true }
        val haptic = LocalHapticFeedback.current
        Box(
            modifier = Modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .combinedClickable(
                    onClick = startProxy,
                    onLongClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        configureProxy()
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Default.Hub,
                contentDescription = stringResource(R.string.settings_easytier),
                tint = if (easyTierState.connectingOrRunning) {
                    MaterialTheme.colorScheme.primary
                } else {
                    LocalContentColor.current
                },
            )
        }
        if (showEasyTierDialog) {
            EasyTierDialog(
                onDismiss = { showEasyTierDialog = false },
                onOpenFullSettings = {
                    showEasyTierDialog = false
                    navigate(EasyTierScreenDestination)
                },
            )
        }
    }

    @Composable
    fun ExplorerPanelAction(
        iconSize: Dp,
        navigator: DestinationsNavigator,
        onNavigated: () -> Unit,
    ) {
        val plugins by Settings.pluginsEnabled.collectAsState()
        if (!plugins) return
        var showEasyTierDialog by remember { mutableStateOf(false) }
        val easyTierState by EasyTierRuntime.state.collectAsState()
        val startProxy = pluginAction(PluginConsent.EasyTier, rememberEasyTierStartButtonAction())
        val configureProxy = pluginAction(PluginConsent.EasyTier) { showEasyTierDialog = true }
        val haptic = LocalHapticFeedback.current
        Icon(
            Icons.Default.Hub,
            contentDescription = stringResource(R.string.settings_easytier),
            modifier = Modifier
                .padding(8.dp)
                .size(iconSize)
                .combinedClickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = startProxy,
                    onLongClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        configureProxy()
                    },
                ),
            tint = if (easyTierState.connectingOrRunning) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
        if (showEasyTierDialog) {
            EasyTierDialog(
                onDismiss = { showEasyTierDialog = false },
                onOpenFullSettings = {
                    showEasyTierDialog = false
                    onNavigated()
                    navigator.navigate(EasyTierScreenDestination)
                },
            )
        }
    }
}
