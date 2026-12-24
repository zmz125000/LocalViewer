package com.hippo.ehviewer.ui.screen

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp
import com.ehviewer.core.database.model.WebDavSourceEntity
import com.hippo.ehviewer.webdav.MediaServer
import com.hippo.ehviewer.webdav.isOpds
import com.hippo.ehviewer.webdav.isPlex
import com.hippo.ehviewer.webdav.mediaServer

internal val NavidromeSourceIcon: ImageVector by lazy {
    ImageVector.Builder("Navidrome", 24.dp, 24.dp, 24f, 24f).apply {
        path(stroke = SolidColor(Color.Black), strokeLineWidth = 2.5f, strokeLineCap = StrokeCap.Round) {
            listOf(3f, 7f, 4f, 9f, 3f).forEachIndexed { index, height ->
                moveTo(4f + index * 4f, 12f - height)
                lineTo(4f + index * 4f, 12f + height)
            }
        }
    }.build()
}

internal val PlexSourceIcon: ImageVector by lazy {
    ImageVector.Builder("Plex", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = SolidColor(Color.Black)) {
            moveTo(6.5f, 3f)
            lineTo(11.75f, 3f)
            lineTo(17.5f, 12f)
            lineTo(11.75f, 21f)
            lineTo(6.5f, 21f)
            lineTo(12.25f, 12f)
            close()
        }
    }.build()
}

internal val EmbySourceIcon: ImageVector by lazy {
    ImageVector.Builder("Emby", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = SolidColor(Color.Black), pathFillType = PathFillType.EvenOdd) {
            moveTo(12f, 1f)
            lineTo(23f, 12f)
            lineTo(12f, 23f)
            lineTo(1f, 12f)
            close()
            moveTo(9.5f, 7.8f)
            lineTo(16.7f, 12f)
            lineTo(9.5f, 16.2f)
            close()
        }
    }.build()
}

internal val JellyfinSourceIcon: ImageVector by lazy {
    ImageVector.Builder("Jellyfin", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = SolidColor(Color.Black), pathFillType = PathFillType.EvenOdd) {
            moveTo(12f, 1.5f)
            curveTo(14.7f, 1.5f, 23f, 16.1f, 23f, 19.1f)
            curveTo(23f, 22.7f, 1f, 22.7f, 1f, 19.1f)
            curveTo(1f, 16.1f, 9.3f, 1.5f, 12f, 1.5f)
            close()
            moveTo(12f, 5f)
            curveTo(13.4f, 5f, 19.9f, 16.4f, 19.9f, 18f)
            curveTo(19.9f, 19.8f, 4.1f, 19.8f, 4.1f, 18f)
            curveTo(4.1f, 16.4f, 10.6f, 5f, 12f, 5f)
            close()
            moveTo(12f, 10f)
            curveTo(13f, 10f, 15.6f, 15f, 15.6f, 15.7f)
            curveTo(15.6f, 16.7f, 8.4f, 16.7f, 8.4f, 15.7f)
            curveTo(8.4f, 15f, 11f, 10f, 12f, 10f)
            close()
        }
    }.build()
}

internal val OpdsSourceIcon: ImageVector by lazy {
    ImageVector.Builder("OPDS", 24.dp, 24.dp, 24f, 24f).apply {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.8f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(12f, 6f)
            quadTo(8f, 3f, 3f, 5f)
            lineTo(3f, 18f)
            quadTo(8f, 16f, 12f, 19f)
            quadTo(16f, 16f, 21f, 18f)
            lineTo(21f, 5f)
            quadTo(16f, 3f, 12f, 6f)
            close()
            moveTo(12f, 6f)
            lineTo(12f, 19f)
        }
    }.build()
}

internal fun WebDavSourceEntity.sourceIcon(): ImageVector = when {
    baseUrl.mediaServer == MediaServer.Jellyfin -> JellyfinSourceIcon
    baseUrl.mediaServer == MediaServer.Navidrome -> NavidromeSourceIcon
    baseUrl.mediaServer == MediaServer.Emby -> EmbySourceIcon
    isPlex -> PlexSourceIcon
    isOpds -> OpdsSourceIcon
    else -> Icons.Default.Cloud
}
