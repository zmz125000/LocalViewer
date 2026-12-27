package com.hippo.ehviewer.library

import okio.Path
import okio.Path.Companion.toPath

/**
 * Synthetic path encoding for ZIP/CBZ members in local browse [BrowseEntry] rows.
 * Not a real filesystem path — open/extract must [parse] first.
 *
 * Format: `zipfile:{absoluteZipPath}!{memberRel}`
 */
object ZipPaths {
    const val SCHEME = "zipfile:"
    private const val SEP = '!'

    // Mark escaped paths explicitly so existing SAF percent escapes stay literal.
    internal fun memberKey(archive: String, member: String): String {
        if (SEP !in archive) return "$archive$SEP$member"
        val escaped = archive.replace("%", "%25").replace("!", "%21")
        return "!:$escaped$SEP$member"
    }

    private val legacyBoundary = Regex("""\.(zip|cbz)!""", RegexOption.IGNORE_CASE)

    fun encode(zipAbsolutePath: String, memberRel: String): String {
        val member = memberRel.replace('\\', '/').trimStart('/')
        return SCHEME + memberKey(zipAbsolutePath, member)
    }

    fun encodePath(zipAbsolutePath: String, memberRel: String): Path = encode(zipAbsolutePath, memberRel).toPath()

    fun parse(path: String): Pair<String, String>? {
        if (!path.startsWith(SCHEME)) return null
        return parseMemberKey(path.removePrefix(SCHEME))
    }

    internal fun parseMemberKey(rest: String): Pair<String, String>? {
        val escaped = rest.startsWith("!:")
        val start = if (escaped) 2 else 0
        val sep = if (escaped) rest.indexOf(SEP, start) else legacyBoundary.find(rest)?.range?.last ?: rest.indexOf(SEP)
        if (sep <= start) return null
        val archive = rest.substring(start, sep)
        val zip = if (escaped) archive.replace("%21", "!").replace("%25", "%") else archive
        val member = rest.substring(sep + 1).replace('\\', '/').trimStart('/')
        if (zip.isEmpty() || member.isEmpty()) return null
        return zip to member
    }

    fun parse(path: Path): Pair<String, String>? = parse(path.toString())

    fun isZipPath(path: String): Boolean = path.startsWith(SCHEME)

    /** Basename of the zip member, or null if [path] is not a [SCHEME] URI. */
    fun memberLeafName(path: String): String? {
        val member = parse(path)?.second ?: return null
        return member.substringAfterLast('/').substringAfterLast('\\').takeIf { it.isNotEmpty() }
    }

    /**
     * Library/history [LocalGalleryEntity.contentPath] for a zip-as-dir gallery.
     * Member `.` means images at the zip root.
     */
    fun parseGallery(contentPath: String): Pair<String, String>? {
        val (zip, member) = parse(contentPath) ?: return null
        val inner = if (member == "." || member.isEmpty()) "" else member
        return zip to inner
    }
}
