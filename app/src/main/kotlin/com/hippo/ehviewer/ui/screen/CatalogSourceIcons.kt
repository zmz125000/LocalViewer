package com.hippo.ehviewer.ui.screen

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp
import com.ehviewer.core.database.model.WebDavSourceEntity
import com.hippo.ehviewer.webdav.isOpds
import com.hippo.ehviewer.webdav.isPlex
import com.hippo.ehviewer.webdav.MediaServer
import com.hippo.ehviewer.webdav.mediaServer
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Movie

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
    baseUrl.mediaServer == MediaServer.Jellyfin -> Icons.Default.PlayCircle
    baseUrl.mediaServer == MediaServer.Emby -> Icons.Default.Movie
    isPlex -> PlexSourceIcon
    isOpds -> OpdsSourceIcon
    else -> Icons.Default.Cloud
}
