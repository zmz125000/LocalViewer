package com.hippo.ehviewer.backup

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.datastore.preferences.core.PreferencesFileSerializer
import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import com.ehviewer.core.database.model.LibraryRootEntity
import com.ehviewer.core.database.model.SmbSourceEntity
import com.ehviewer.core.database.model.WebDavSourceEntity
import com.hippo.ehviewer.BuildConfig
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.library.localLibraryDb
import com.hippo.ehviewer.smb.SmbPasswordStore
import com.hippo.ehviewer.util.KeystoreSecretStore
import com.hippo.ehviewer.webdav.WebDavPasswordStore
import com.hippo.ehviewer.webdav.isCatalog
import com.hippo.ehviewer.webdav.validatedSourceUrl
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.Path.Companion.toOkioPath
import org.json.JSONArray
import org.json.JSONObject
import splitties.init.appCtx

internal object PortableBackup {
    private val lock = Mutex()
    private val db get() = localLibraryDb
    private fun cloudDb(name: String) = File(appCtx.filesDir, "$name/data.db")

    // Keep AList snapshots in their original directory for OpenList's first-run migration.
    private fun cloudPart(): String? {
        val order = if (BuildConfig.RELEASE_CHANNEL == "alist") listOf("alist", "openlist") else listOf("openlist", "alist")
        return order.firstOrNull { cloudDb(it).isFile }
    }

    private val cloudSecrets by lazy { KeystoreSecretStore("alist_secrets_ks", "localviewer_alist_aes") }
    private val proxy get() = appCtx.getSharedPreferences("easytier_preferences", Context.MODE_PRIVATE)
    private const val TOML = "toml_config_string"

    fun available() = buildSet {
        add("history")
        add("sources")
        add("settings")
        if (proxy.contains(TOML)) add("easytier")
        cloudPart()?.let { add(it) }
    }

    private suspend fun <T> staged(block: suspend (File) -> T) = withContext(Dispatchers.IO) {
        lock.withLock {
            val dir = File(appCtx.noBackupFilesDir, "portable-backup")
            dir.deleteRecursively()
            check(dir.mkdir())
            try {
                block(dir)
            } finally {
                dir.deleteRecursively()
            }
        }
    }

    suspend fun export(uri: Uri, selected: Set<String>) = staged { dir ->
        require(selected.isNotEmpty() && available().containsAll(selected))
        if ("history" in selected) {
            try {
                EhDB.exportDB(File(dir, "history").toOkioPath())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw HistoryExportFailed(e)
            }
        }
        if ("settings" in selected) File(dir, "settings").outputStream().use { Settings.exportPreferences(it) }
        if ("sources" in selected) File(dir, "sources").writeText(sourceData().toString())
        if ("easytier" in selected) File(dir, "easytier").writeText(requireNotNull(proxy.getString(TOML, null)))
        selected.firstOrNull { it == "openlist" || it == "alist" }?.let { name ->
            val key = cloudSecrets.get(2L)
            require(key.isNotEmpty())
            File(dir, "cloudKey").writeText(key)
            File(dir, "cloudSources").writeText(davData(true).toString())
            // The embedded server can retain a WAL even after its HTTP listener stops.
            SQLiteDatabase.openDatabase(cloudDb(name).path, null, SQLiteDatabase.OPEN_READWRITE).use {
                it.execSQL("VACUUM INTO ?", arrayOf(File(dir, name).path))
            }
        }
        requireNotNull(appCtx.contentResolver.openOutputStream(uri, "wt")).use { BackupArchive.write(dir, it) }
    }

    private suspend fun sourceData(): JSONObject {
        val roots = JSONArray()
        db.libraryRootDao().list().forEach {
            roots.put(JSONArray(listOf(it.id, it.treeUri, it.displayName, it.addedAt, it.role, it.accessMode)))
        }
        val smb = JSONArray()
        db.smbSourceDao().list().forEach {
            smb.put(JSONArray(listOf(it.id, it.displayName, it.host, it.port, it.easytierHost, it.share, it.pathPrefix, it.username, it.domain, it.addedAt, SmbPasswordStore.get(it.id))))
        }
        return JSONObject().put("roots", roots).put("smb", smb).put("dav", davData(false))
    }

    private suspend fun davData(cloud: Boolean): JSONArray {
        val rows = JSONArray()
        val dao = db.webDavSourceDao()
        val sources = if (cloud) dao.listCloudSources() else dao.list().filter { it.alistStorageId == null }
        sources.forEach {
            rows.put(JSONArray(listOf(it.id, it.displayName, it.baseUrl, it.easytierHost, it.pathPrefix, it.username, it.addedAt, it.alistStorageId ?: 0L, it.alistDisabled, if (cloud) "" else WebDavPasswordStore.getForBackup(it.id), it.alternateServerUrl, it.mediaServerId)))
        }
        return rows
    }

    private fun JSONArray.rows() = List(length()) { getJSONArray(it) }

    data class ImportResult(
        val roots: List<LibraryRootEntity>,
        val failures: Map<String, Exception>,
        val succeeded: Int,
        val skippedHistory: Int,
    )

    suspend fun restore(uri: Uri, key: String, choose: suspend (Set<String>) -> Set<String>): ImportResult? = staged { dir ->
        requireNotNull(appCtx.contentResolver.openInputStream(uri)).use { BackupArchive.read(dir, it, key) }
        val parts = importParts(dir)
        val selected = withContext(Dispatchers.Main) { choose(parts) }
        if (selected.isEmpty()) return@staged null
        require(parts.containsAll(selected))
        var sources = RestoredSources()
        var cloud = RestoredSources()
        var skippedHistory = 0
        val order = listOf("sources", "openlist", "alist", "history", "settings", "easytier")
        val failures = restoreSelected(order.filter { it in selected }.toSet()) { name ->
            val file = File(dir, name)
            val overlapping = sources.dav.keys intersect cloud.dav.keys
            val sourceMap = HistorySourceMap(sources.local, sources.smb, (sources.dav + cloud.dav) - overlapping)
            when (name) {
                "sources" -> sources = withContext(NonCancellable) { restoreSources(JSONObject(file.readText())) }
                "history" -> skippedHistory = EhDB.importDB(file.toOkioPath(), sourceMap::remap)
                "settings" -> {
                    val preferences = file.inputStream().use { PreferencesFileSerializer.readFrom(it) }
                    Settings.restorePreferences(sourceMap.remapSettings(preferences))
                }
                "easytier" -> check(proxy.edit().putString(TOML, file.readText()).commit())
                "openlist", "alist" -> cloud = restoreCloud(dir, file)
            }
        }
        ImportResult(sources.roots, failures, selected.size - failures.size, skippedHistory)
    }

    internal fun importParts(dir: File) = listOf("history", "sources", "settings", "easytier", "openlist", "alist")
        .filterTo(linkedSetOf()) { File(dir, it).isFile }
        .also { require(it.isNotEmpty() && !("openlist" in it && "alist" in it)) }

    internal suspend fun restoreSelected(selected: Set<String>, restore: suspend (String) -> Unit): Map<String, Exception> {
        val failures = mutableMapOf<String, Exception>()
        for (name in selected) {
            try {
                restore(name)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failures[name] = e
            }
        }
        return failures
    }

    private suspend fun restoreCloud(dir: File, cloud: File): RestoredSources {
        if (cloudPart() != null) throw ExistingCloudDatabase()
        if (cloud.name == "openlist" && BuildConfig.RELEASE_CHANNEL == "alist") throw UnsupportedCloudDatabase()
        val secret = File(dir, "cloudKey").readText()
        require(java.util.Base64.getDecoder().decode(secret).size == 32)
        SQLiteDatabase.openDatabase(cloud.path, null, SQLiteDatabase.OPEN_READONLY).use { database ->
            database.rawQuery("PRAGMA quick_check", null).use { check(it.moveToFirst() && it.getString(0) == "ok" && !it.moveToNext()) }
            database.rawQuery("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name LIKE '%storages'", null).use {
                check(it.moveToFirst())
            }
        }
        val target = cloudDb(cloud.name)
        target.parentFile?.mkdirs()
        check(!target.exists())
        val rows = File(dir, "cloudSources").takeIf { it.isFile }?.let { JSONArray(it.readText()).rows() }.orEmpty()
        return withContext(NonCancellable) {
            var restorePreviousKey: (() -> Unit)? = null
            var installed = false
            try {
                restoreSources(null, rows) {
                    check(!target.exists())
                    restorePreviousKey = cloudSecrets.restoreKey(2L, secret)
                    check(cloud.renameTo(target))
                    installed = true
                }
            } catch (error: Exception) {
                if (installed) runCatching { check(target.delete()) }.onFailure(error::addSuppressed)
                runCatching { restorePreviousKey?.invoke() }.onFailure(error::addSuppressed)
                throw error
            }
        }
    }

    private data class RestoredSources(
        val roots: List<LibraryRootEntity> = emptyList(),
        val local: Map<Long, Long> = emptyMap(),
        val smb: Map<Long, Long> = emptyMap(),
        val dav: Map<Long, Long> = emptyMap(),
    )

    private suspend fun restoreSources(
        data: JSONObject?,
        cloudRows: List<JSONArray> = emptyList(),
        finish: () -> Unit = {},
    ): RestoredSources {
        val roots = data?.getJSONArray("roots")?.rows().orEmpty().map {
            LibraryRootEntity(it.getLong(0), it.getString(1), it.getString(2), it.getLong(3), it.getInt(4), it.getInt(5))
        }
        val smb = data?.getJSONArray("smb")?.rows().orEmpty().map {
            SmbSourceEntity(it.getLong(0), it.getString(1), it.getString(2), it.getInt(3), it.getString(4), it.getString(5), it.getString(6), it.getString(7), it.getString(8), it.getLong(9)) to it.getString(10)
        }
        // Older cloud builds could also include managed mounts in the regular sources part.
        val regularRows = data?.getJSONArray("dav")?.rows().orEmpty().filter { it.getLong(7) == 0L }
        val dav = (regularRows + cloudRows).map {
            WebDavSourceEntity(it.getLong(0), it.getString(1), it.getString(2), it.getString(3), it.getString(4), it.getString(5), it.getLong(6), alistStorageId = it.getLong(7).takeIf { id -> id != 0L }, alistDisabled = it.getBoolean(8), alternateServerUrl = it.optString(10), mediaServerId = it.optString(11)) to it.getString(9)
        }
        require(roots.map { it.id }.toSet().size == roots.size)
        require(smb.map { it.first.id }.toSet().size == smb.size)
        require(dav.map { it.first.id }.toSet().size == dav.size)
        val storageIds = dav.mapNotNull { it.first.alistStorageId }
        require(storageIds.distinct().size == storageIds.size)
        require(dav.all { (row, _) -> (row.alistStorageId != null) == (data == null) })
        val restoredRoots = mutableListOf<LibraryRootEntity>()
        val localIds = mutableMapOf<Long, Long>()
        val smbIds = mutableMapOf<Long, Long>()
        val davIds = mutableMapOf<Long, Long>()
        val undoDavCredentials = mutableListOf<() -> Unit>()
        try {
            db.useWriterConnection { connection ->
                connection.immediateTransaction<Unit> {
                    if (data == null && db.webDavSourceDao().listCloudSources().isNotEmpty()) throw SourceConflict()
                    roots.forEach { root ->
                        val restored = db.libraryRootDao().loadByTreeUri(root.treeUri)
                            ?: root.copy(id = db.libraryRootDao().insert(root.copy(id = 0)))
                        restoredRoots.add(restored)
                        localIds[root.id] = restored.id
                    }
                    smb.forEach { (item, password) ->
                        val id = db.smbSourceDao().insert(item.copy(id = 0))
                        smbIds[item.id] = id
                        SmbPasswordStore.set(id, password)
                    }
                    val davDao = db.webDavSourceDao()
                    val existingCatalogs = if (dav.any { (item, _) -> item.isCatalog }) {
                        davDao.list().filter { it.alistStorageId == null && it.isCatalog }.groupBy { it.catalogBinding() }
                    } else {
                        emptyMap()
                    }
                    dav.forEach { (item, password) ->
                        if (item.isCatalog) validatedSourceUrl(item.baseUrl)
                        val existing = existingCatalogs[item.catalogBinding()]?.firstOrNull {
                            it.easytierHost == item.easytierHost && it.alternateServerUrl == item.alternateServerUrl && it.mediaServerId == item.mediaServerId &&
                                runCatching { WebDavPasswordStore.getForBackup(it.id) }.getOrNull() == password
                        }
                        val id = existing?.id ?: davDao.insert(item.copy(id = 0)).also {
                            if (item.alistStorageId == null) undoDavCredentials.add(WebDavPasswordStore.restore(it, password))
                        }
                        davIds[item.id] = id
                    }
                    finish()
                }
            }
        } catch (error: Exception) {
            smbIds.values.forEach { id -> runCatching { SmbPasswordStore.remove(id) }.onFailure(error::addSuppressed) }
            undoDavCredentials.asReversed().forEach { undo -> runCatching(undo).onFailure(error::addSuppressed) }
            throw error
        }
        return RestoredSources(restoredRoots.distinctBy { it.id }, localIds, smbIds, davIds)
    }

    private fun WebDavSourceEntity.catalogBinding() = Triple(baseUrl, pathPrefix, username)

    class HistoryExportFailed(cause: Exception) : Exception(cause)
    class UnsupportedCloudDatabase : Exception()
    class ExistingCloudDatabase : Exception()
    class SourceConflict : Exception()
}
