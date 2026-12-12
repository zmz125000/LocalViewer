package com.hippo.ehviewer.webdav

import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

internal fun webDavUploadPath(relative: String): String {
    val parent = relative.substringBeforeLast('/', "")
    val extension = relative.substringAfterLast('/').substringAfterLast('.', "")
        .takeIf { it.length in 1..16 && it.all(Char::isLetterOrDigit) }
    val name = ".upload-${UUID.randomUUID()}" + if (extension == null) "" else ".$extension"
    return if (parent.isEmpty()) name else "$parent/$name"
}

/** An interrupted PUT can leave a locked file, or commit it after an early DELETE/404. */
internal suspend fun cleanupWebDavUpload(
    putCompleted: Boolean,
    delete: suspend () -> Int,
    pause: suspend (Long) -> Unit = { delay(it) },
    onFailure: (Throwable) -> Unit = {},
): Boolean {
    var removed = false
    for (waitMs in listOf(0L, 250L, 500L, 1000L, 2000L, 4000L, 8000L)) {
        if (waitMs > 0) pause(waitMs)
        removed = try {
            val status = delete()
            if (status == 401 || status == 403 || status == 405 || status == 501) {
                onFailure(IOException("WebDAV cleanup DELETE: $status"))
                return false
            }
            (status == 200 || status == 204 || status == 404 || status == 410).also { success ->
                if (!success) onFailure(IOException("WebDAV cleanup DELETE: $status"))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            onFailure(e)
            false
        }
        if (removed && putCompleted) return true
        // Without a successful PUT response, a 404/204 is provisional: the server
        // may still be writing or renaming its own upload staging file.
    }
    return removed
}
