package com.hippo.ehviewer.ui

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import com.ehviewer.core.files.toOkioPath
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.library.isVideoFileName
import com.hippo.ehviewer.ui.music.isMusic
import com.hippo.ehviewer.util.displayName

private fun Context.externalOpenTargets() = listOf(
    ComponentName(this, OpenMediaActivity::class.java),
    ComponentName(this, OpenVideoActivity::class.java),
    ComponentName(this, "com.hippo.ehviewer.ui.OpenArchiveTarget"),
)

internal var Context.externalOpen: Boolean
    get() = externalOpenTargets().all {
        packageManager.getComponentEnabledSetting(it) != PackageManager.COMPONENT_ENABLED_STATE_DISABLED
    }
    set(enabled) {
        val state = if (enabled) PackageManager.COMPONENT_ENABLED_STATE_DEFAULT else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        val targets = externalOpenTargets()
        if (Build.VERSION.SDK_INT >= 33) {
            packageManager.setComponentEnabledSettings(
                targets.map { PackageManager.ComponentEnabledSetting(it, state, PackageManager.DONT_KILL_APP) },
            )
        } else {
            targets.forEach { packageManager.setComponentEnabledSetting(it, state, PackageManager.DONT_KILL_APP) }
        }
    }

internal enum class ExternalKind(val mime: String) {
    Audio("audio/*"),
    Video("video/*"),
    Image("image/*"),
    Document("application/octet-stream"),
}

internal fun externalKind(name: String, segment: String?, mime: String?): ExternalKind {
    val type = mime?.lowercase()
    if (type?.startsWith("audio/") == true || type == "application/x-flac") return ExternalKind.Audio
    if (type?.startsWith("video/") == true) return ExternalKind.Video
    for (file in listOfNotNull(name, segment?.substringAfterLast('/'))) {
        if (isMusic(file)) return ExternalKind.Audio
        if (isVideoFileName(file)) return ExternalKind.Video
        if (isExternalImageIntent(file, null, null)) return ExternalKind.Image
    }
    if (type == "application/ogg") return ExternalKind.Audio
    return if (isExternalImageIntent(name, segment, type)) ExternalKind.Image else ExternalKind.Document
}

internal suspend fun Context.resolveExternalMedia(uri: Uri, mime: String?) = withIOContext {
    val name = runCatching { uri.toOkioPath().displayName }.getOrNull() ?: uri.lastPathSegment.orEmpty()
    val type = when (mime) {
        null, "*/*", "application/octet-stream" -> runCatching { contentResolver.getType(uri) }.getOrNull()
        else -> mime
    }
    name to externalKind(name, uri.lastPathSegment, type)
}
