package com.hippo.ehviewer.library

import com.ehviewer.core.database.model.LibraryRootEntity
import com.ehviewer.core.database.model.SmbSourceEntity
import com.ehviewer.core.database.model.WebDavSourceEntity
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.webdav.PLEX_CONTINUE_WATCHING

/**
 * Saved explorer paths pinned as tabs on the Library screen or its Music screen.
 *
 * Uses the same key encoding as [SavedExplorerPaths]: `local:{id}:{rel}`,
 * `smb:{id}:{rel}`, `webdav:{id}:{rel}`, stored one key per line in insertion order.
 */
object LibraryPinnedTabs {
    private const val REC_SEP = "\n"

    fun parseKeys(raw: String): List<String> = raw
        .split(REC_SEP)
        .map { it.trim() }
        .filter { it.isNotEmpty() }

    fun isMusicFolderMode(kind: ExplorerWindows.Kind, sourceId: Long, relativePath: String): Boolean {
        val folder = when (kind) {
            ExplorerWindows.Kind.Local -> BrowseFolderId.local(sourceId, relativePath)
            ExplorerWindows.Kind.Smb -> BrowseFolderId.smb(sourceId, relativePath)
            ExplorerWindows.Kind.WebDav -> BrowseFolderId.webDav(sourceId, relativePath)
        }
        return BrowseModePersist.effective(folder) == BrowseContentMode.Music
    }

    fun keys(music: Boolean): List<String> = parseKeys(pref(music).value)

    fun contains(key: String, music: Boolean, stored: Collection<String> = keys(music)): Boolean {
        val target = identity(key)
        return stored.any { identity(it) == target }
    }

    /**
     * Toggles [key] in the Library or Music pinned tabs.
     * When adding, enables [Settings.musicTabs] (for [music]) or [Settings.libraryTabs].
     * Returns `true` if added, `false` if removed.
     */
    fun toggle(key: String, music: Boolean): Boolean {
        val pref = pref(music)
        val current = parseKeys(pref.value)
        val target = identity(key)
        val exists = current.any { identity(it) == target }
        if (exists) {
            pref.value = current.filterNot { identity(it) == target }.joinToString(REC_SEP)
            return false
        }
        pref.value = (current + key).distinctBy(::identity).joinToString(REC_SEP)
        if (music) {
            Settings.musicTabs.value = true
        } else {
            Settings.libraryTabs.value = true
        }
        return true
    }

    fun remove(key: String, music: Boolean): Boolean {
        val pref = pref(music)
        val current = parseKeys(pref.value)
        val target = identity(key)
        val next = current.filterNot { identity(it) == target }
        if (next.size == current.size) return false
        pref.value = next.joinToString(REC_SEP)
        return true
    }

    fun resolve(
        raw: String,
        roots: List<LibraryRootEntity>,
        smb: List<SmbSourceEntity>,
        webDav: List<WebDavSourceEntity>,
    ): List<SavedExplorerPaths.Resolved> {
        val rootById = roots.associateBy { it.id }
        val smbById = smb.associateBy { it.id }
        val webById = webDav.associateBy { it.id }
        return parseKeys(raw).distinctBy(::identity).mapNotNull { key ->
            val parsed = SavedExplorerPaths.parse(key) ?: return@mapNotNull null
            val sourceName = when (parsed.kind) {
                ExplorerWindows.Kind.Local ->
                    rootById[parsed.sourceId]?.displayName?.safFolderLabel()
                ExplorerWindows.Kind.Smb -> smbById[parsed.sourceId]?.displayName
                ExplorerWindows.Kind.WebDav -> webById[parsed.sourceId]?.displayName
            } ?: return@mapNotNull null
            val title = if (parsed.kind == ExplorerWindows.Kind.WebDav && parsed.relativePath == PLEX_CONTINUE_WATCHING) {
                sourceName
            } else {
                leafTitle(parsed.relativePath, sourceName)
            }
            SavedExplorerPaths.Resolved(
                key = key,
                kind = parsed.kind,
                sourceId = parsed.sourceId,
                relativePath = parsed.relativePath,
                sourceName = sourceName,
                title = title,
            )
        }
    }

    private fun pref(music: Boolean) = if (music) Settings.musicPinnedTabs else Settings.libraryPinnedTabs

    internal fun identity(key: String): String {
        if (!key.startsWith("webdav:")) return key
        val parsed = SavedExplorerPaths.parse(key) ?: return key
        return SavedExplorerPaths.encode(parsed.kind, parsed.sourceId, serverFolderKey(parsed.relativePath))
    }
}
