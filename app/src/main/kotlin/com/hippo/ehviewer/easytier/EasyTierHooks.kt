package com.hippo.ehviewer.easytier

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import com.ramcosta.composedestinations.spec.DestinationSpec
import com.ramcosta.composedestinations.spec.Direction
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.channels.AsynchronousSocketChannel

/**
 * Extension seam for the EasyTier feature branch.
 * On `main` every hook is a zero-cost no-op; the `easytier` branch replaces only this file
 * so shared app/UI/network files stay identical and conflict-free across merges.
 */
internal object EasyTierHooks {
    val settingsNestedDestinations: Set<DestinationSpec> = emptySet()

    val proxyActive: Boolean = false

    fun init(app: Application) = Unit

    fun onAppForegroundChanged(foreground: Boolean) = Unit

    fun onScreenPowerChanged(screenOn: Boolean) = Unit

    fun createSocket(): Socket = Socket()

    fun proxyEndpointFor(address: InetAddress): InetSocketAddress? = null

    fun proxyHandshake(channel: AsynchronousSocketChannel, target: InetSocketAddress, timeoutMs: Long) = Unit

    @Composable
    fun SettingsEntry(navigator: DestinationsNavigator) = Unit

    @Composable
    fun BrowseTopBarAction(navigate: (Direction) -> Unit) = Unit

    @Composable
    fun ExplorerPanelAction(
        iconSize: Dp,
        navigator: DestinationsNavigator,
        onNavigated: () -> Unit,
    ) = Unit
}
