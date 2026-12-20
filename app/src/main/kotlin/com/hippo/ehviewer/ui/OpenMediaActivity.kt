package com.hippo.ehviewer.ui

import android.content.Intent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import androidx.navigation.compose.rememberNavController
import com.ehviewer.core.files.toOkioPath
import com.hippo.ehviewer.ui.main.BrowseCover
import com.hippo.ehviewer.ui.music.LocalMusicPlayer
import com.hippo.ehviewer.ui.music.MiniPlayer
import com.hippo.ehviewer.ui.music.MusicPlayer
import com.hippo.ehviewer.ui.music.MusicTrack
import com.hippo.ehviewer.ui.music.UsbHostWarning
import com.hippo.ehviewer.ui.reader.ReaderScreen
import com.hippo.ehviewer.ui.reader.ReaderScreenArgs
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import com.ramcosta.composedestinations.utils.rememberDestinationsNavigator
import kotlinx.coroutines.launch

/** Standalone reader or mini player, with no library destination underneath. */
class OpenMediaActivity : MainActivity() {
    private var audio: MusicPlayer? = null

    internal fun openExternalMedia() {
        val uri = intent.data
        val mime = intent.type
        if (intent.action != Intent.ACTION_VIEW || uri == null || !isExternalMediaUri(uri, allowNetwork = mime?.startsWith("audio/", ignoreCase = true) == true)) {
            finish()
            return
        }
        enableEdgeToEdge()
        lifecycleScope.launch {
            val path = uri.toOkioPath()
            val stream = uri.takeIf { it.scheme == "http" || it.scheme == "https" }?.toString()
            val (name, kind) = if (stream != null) {
                (uri.lastPathSegment ?: uri.host.orEmpty()) to ExternalKind.Audio
            } else {
                resolveExternalMedia(uri, mime)
            }
            if (kind == ExternalKind.Video || kind == ExternalKind.Document) {
                val target = if (kind == ExternalKind.Video) VideoPlayerActivity::class.java else MainActivity::class.java
                startActivity(
                    Intent(this@OpenMediaActivity, target)
                        .setAction(Intent.ACTION_VIEW)
                        .setDataAndType(uri, kind.mime)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        .putExtra(VideoPlayerActivity.EXTRA_TITLE, name),
                )
                finish()
                return@launch
            }
            val player = MusicPlayer(application, externalOpen = true)
            if (kind == ExternalKind.Audio) {
                audio = player
                player.play(listOf(MusicTrack(name, BrowseCover.Local(path), -1L, 0L, streamUrl = stream)), 0)
                player.expanded = true
            }
            setMD3Content {
                val snack = remember { SnackbarHostState() }
                CompositionLocalProvider(LocalSnackBarHostState provides snack, LocalMusicPlayer provides player) {
                    if (audio != null) {
                        Surface(Modifier.fillMaxSize()) {
                            Box(Modifier.safeDrawingPadding(), contentAlignment = Alignment.Center) {
                                MiniPlayer(player, Modifier)
                                UsbHostWarning(player)
                            }
                        }
                        LaunchedEffect(player.visible) { if (!player.visible) finish() }
                    } else {
                        val base = rememberNavController().rememberDestinationsNavigator()
                        val exit = remember(base) {
                            object : DestinationsNavigator by base {
                                override fun popBackStack(): Boolean {
                                    finish()
                                    return true
                                }
                            }
                        }
                        val args = remember { ReaderScreenArgs.LocalImageList(title = name, paths = listOf(path.toString())) }
                        SharedTransitionLayout {
                            CompositionLocalProvider(LocalSharedTransitionScope provides this) {
                                AnimatedVisibility(true) { ReaderScreen(args, exit) }
                            }
                        }
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) { SnackbarHost(snack) }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        recreate()
    }

    override fun onStop() {
        audio?.pause()
        super.onStop()
    }

    override fun onDestroy() {
        audio?.close(dismiss = false)
        super.onDestroy()
    }
}
