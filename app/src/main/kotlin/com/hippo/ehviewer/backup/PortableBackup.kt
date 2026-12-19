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
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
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
        if ("history" in selected) EhDB.exportDB(File(dir, "history").toOkioPath())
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
        db.webDavSourceDao().list().filter { (it.alistStorageId != null) == cloud }.forEach {
            rows.put(JSONArray(listOf(it.id, it.displayName, it.baseUrl, it.easytierHost, it.pathPrefix, it.username, it.addedAt, it.alistStorageId ?: 0L, it.alistDisabled, if (cloud) "" else WebDavPasswordStore.get(it.id))))
        }
        return rows
    }

    private fun JSONArray.rows() = List(length()) { getJSONArray(it) }

    data class ImportResult(val roots: List<LibraryRootEntity>, val failures: Map<String, Exception>, val succeeded: Int)

    suspend fun restore(uri: Uri, key: String, choose: suspend (Set<String>) -> Set<String>): ImportResult? = staged { dir ->
        requireNotNull(appCtx.contentResolver.openInputStream(uri)).use { BackupArchive.read(dir, it, key) }
        val parts = importParts(dir)
        val selected = withContext(Dispatchers.Main) { choose(parts) }
        if (selected.isEmpty()) return@staged null
        require(parts.containsAll(selected))
        var roots = emptyList<LibraryRootEntity>()
        val failures = restoreSelected(selected) { name ->
            val file = File(dir, name)
            when (name) {
                "sources" -> roots = restoreSources(JSONObject(file.readText()))
                "history" -> EhDB.importDB(file.toOkioPath())
                "settings" -> Settings.restorePreferences(file.inputStream().use { PreferencesFileSerializer.readFrom(it) })
                "easytier" -> check(proxy.edit().putString(TOML, file.readText()).commit())
                "openlist", "alist" -> restoreCloud(dir, file)
            }
        }
        ImportResult(roots, failures, selected.size - failures.size)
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

    private suspend fun restoreCloud(dir: File, cloud: File) {
        if (cloudPart() != null) throw ExistingCloudDatabase()
        if (cloud.name == "openlist" && BuildConfig.RELEASE_CHANNEL == "alist") throw UnsupportedCloudDatabase()
        val secret = File(dir, "cloudKey").readText()
        require(java.util.Base64.getDecoder().decode(secret).size == 32)
        val target = cloudDb(cloud.name)
        target.parentFile?.mkdirs()
        check(!target.exists())
        val rows = File(dir, "cloudSources").takeIf { it.isFile }?.let { JSONArray(it.readText()).rows() }.orEmpty()
        restoreSources(null, rows) {
            cloudSecrets.restoreKey(2L, secret)
            check(cloud.renameTo(target))
        }
    }

    private suspend fun restoreSources(data: JSONObject?, cloudRows: List<JSONArray> = emptyList(), finish: () -> Unit = {}): List<LibraryRootEntity> {
        val roots = data?.getJSONArray("roots")?.rows().orEmpty().map {
            LibraryRootEntity(it.getLong(0), it.getString(1), it.getString(2), it.getLong(3), it.getInt(4), it.getInt(5))
        }
        val smb = data?.getJSONArray("smb")?.rows().orEmpty().map {
            SmbSourceEntity(it.getLong(0), it.getString(1), it.getString(2), it.getInt(3), it.getString(4), it.getString(5), it.getString(6), it.getString(7), it.getString(8), it.getLong(9)) to it.getString(10)
        }
        val dav = (data?.getJSONArray("dav")?.rows().orEmpty() + cloudRows).map {
            WebDavSourceEntity(it.getLong(0), it.getString(1), it.getString(2), it.getString(3), it.getString(4), it.getString(5), it.getLong(6), alistStorageId = it.getLong(7).takeIf { id -> id != 0L }, alistDisabled = it.getBoolean(8)) to it.getString(9)
        }
        // IDs link history, favorites and sources. Never attach an existing ID to a different host.
        db.useWriterConnection { connection ->
            connection.immediateTransaction {
                roots.forEach {
                    val existing = db.libraryRootDao().load(it.id)
                    if (existing != null && existing.treeUri != it.treeUri) throw SourceConflict()
                    if (existing == null) db.libraryRootDao().insert(it) else db.libraryRootDao().update(it)
                }
                smb.forEach { (item, _) ->
                    val existing = db.smbSourceDao().load(item.id)
                    if (existing != null && (existing.host != item.host || existing.port != item.port || existing.share != item.share || existing.username != item.username)) throw SourceConflict()
                    if (existing == null) db.smbSourceDao().insert(item) else db.smbSourceDao().update(item)
                }
                dav.forEach { (item, _) ->
                    val existing = db.webDavSourceDao().load(item.id)
                    if (existing != null && (existing.baseUrl != item.baseUrl || existing.username != item.username || existing.alistStorageId != item.alistStorageId)) throw SourceConflict()
                    if (existing == null) db.webDavSourceDao().insert(item) else db.webDavSourceDao().update(item)
                }
                finish()
            }
        }
        smb.forEach { (item, password) -> SmbPasswordStore.set(item.id, password) }
        dav.forEach { (item, password) -> if (item.alistStorageId == null) WebDavPasswordStore.set(item.id, password) }
        return roots
    }

    class UnsupportedCloudDatabase : Exception()
    class ExistingCloudDatabase : Exception()
    class SourceConflict : Exception()
}
