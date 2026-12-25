package com.hippo.ehviewer.library

// One segment per folder, with a human-readable hint for offline UI and the original
// extension for MIME detection. Only the service, item ID and part identify a file.
internal data class ServerLocation(val service: String, val id: String, val part: Int = 0, val album: String = "") {
    val identity get() = "$service:$id:$part"
    fun segment(label: String) = "~lv1~$service~$id~$part~$album~$label"

    companion object {
        private val services = setOf("p", "pl", "j", "e")
        private val valid = Regex("[A-Za-z0-9_-]{1,128}")

        fun create(service: String, id: String?, part: Int = 0, album: String? = null): ServerLocation? {
            if (service !in services || id == null || !valid.matches(id) || part < 0) return null
            if (service.startsWith("p") && id.toLongOrNull()?.takeIf { it > 0 } == null) return null
            return ServerLocation(service, id, part, album?.takeIf(valid::matches).orEmpty())
        }

        fun parse(path: String): ServerLocation? {
            if ("~lv1~" !in path) return null
            val leaf = path.substringAfterLast('/')
            if (!leaf.startsWith("~lv1~")) return null
            val parts = leaf.split('~', limit = 7)
            if (parts.size != 7) return null
            return create(parts[2], parts[3], parts[4].toIntOrNull() ?: return null, parts[5])
        }
    }
}

internal fun String.serverLabel(): String = if (startsWith("~lv1~") && ServerLocation.parse(this) != null) split('~', limit = 7).last() else this

internal fun String.serverDisplayPath(): String = if ("~lv1~" in this) split('/').joinToString("/") { it.serverLabel() } else this

internal fun serverHistoryKey(path: String): String = ServerLocation.parse(path)?.let { "server:${it.identity}" } ?: path
