package com.hippo.ehviewer.library

// One segment per folder, with a human-readable hint for offline UI and the original
// extension for MIME detection. Only the service, item ID and part identify a file.
internal data class ServerLocation(
    val service: String,
    val id: String,
    val part: Int = 0,
    val album: String = "",
    val partId: Long? = null,
) {
    val partToken get() = partId?.let { "id$it" } ?: part.toString()
    val identity get() = "$service:$id:$partToken"
    fun segment(label: String) = "~lv1~$service~$id~$partToken~$album~$label"

    companion object {
        private val services = setOf("p", "pl", "j", "e", "n", "nl")
        private val valid = Regex("[A-Za-z0-9_-]{1,128}")

        fun create(service: String, id: String?, part: Int = 0, album: String? = null, partId: Long? = null): ServerLocation? {
            if (service !in services || id == null || !valid.matches(id) || part < 0) return null
            if (service.startsWith("p") && id.toLongOrNull()?.takeIf { it > 0 } == null) return null
            if (partId != null && (service != "p" || partId <= 0)) return null
            return ServerLocation(service, id, if (partId == null) part else 0, album?.takeIf(valid::matches).orEmpty(), partId)
        }

        fun parse(path: String): ServerLocation? {
            val leaf = path.substringAfterLast('/')
            if (!leaf.startsWith("~lv1~")) return null
            val parts = leaf.split('~', limit = 7)
            if (parts.size != 7) return null
            val part = parts[4]
            return if (part.startsWith("id")) {
                create(parts[2], parts[3], album = parts[5], partId = part.removePrefix("id").toLongOrNull() ?: return null)
            } else {
                create(parts[2], parts[3], part.toIntOrNull() ?: return null, parts[5])
            }
        }
    }
}

private val serverLocationPrefixRegex =
    Regex("""~lv1~(?:pl?|j|e|nl?)~[A-Za-z0-9_-]{1,128}~(?:id)?\d+~[A-Za-z0-9_-]{0,128}~""")

internal fun String.serverLabel(): String = when {
    startsWith("~lv1~") && ServerLocation.parse(this) != null -> split('~', limit = 7).last()
    startsWith("@genre-") || startsWith("@playlist-") -> substringAfter('~', this)
    "~lv1~" in this -> replace(serverLocationPrefixRegex, "")
    else -> this
}

internal fun String.serverDisplayPath(): String = if ("~lv1~" in this) split('/').joinToString("/") { it.serverLabel() } else this

internal fun serverHistoryKey(path: String): String = ServerLocation.parse(path)?.let { "server:${it.identity}" } ?: path

internal fun serverLibraryViewParent(path: String): String? {
    if (path.substringAfter('/', "") !in setOf("@albums", "@tracks", "@genres", "@playlists")) return null
    return path.substringBefore('/').takeIf { ServerLocation.parse(it)?.service in setOf("pl", "j", "e", "nl") }
}

internal fun serverLibraryIdentity(path: String): String? = ServerLocation.parse(path.substringBefore('/'))?.takeIf { it.service in setOf("pl", "j", "e", "nl") }?.identity

internal fun serverLibraryIndexPath(path: String): String {
    val identity = serverLibraryIdentity(path) ?: return path
    val view = path.substringAfter('/', "")
    return if (view.isEmpty()) "@server-library/$identity" else "@server-library/$identity/$view"
}

internal fun serverFolderKey(path: String): String {
    val view = path.substringAfterLast('/')
    return if (view in setOf("@albums", "@tracks", "@genres", "@playlists", "@latest") && '/' in path) {
        "${serverHistoryKey(path.substringBeforeLast('/'))}/$view"
    } else {
        serverHistoryKey(path)
    }
}
