package com.ehviewer.core.preferences

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.byteArrayPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

internal expect fun getDateStore(name: String?): DataStore<Preferences>

abstract class DataStorePreferences(protected val dataStore: DataStore<Preferences>) {
    constructor(name: String?) : this(getDateStore(name))

    private val cacheScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    private var cachedSnapshot: Snapshot? = null

    @Volatile
    private var observing = false

    val data: Flow<Snapshot>
        get() = dataStore.data.map { Snapshot(it) }

    fun currentSnapshot(): Snapshot {
        if (!observing) {
            observing = true
            cacheScope.launch {
                dataStore.data.collect { cachedSnapshot = Snapshot(it) }
            }
        }
        return cachedSnapshot ?: runBlocking { snapshot() }.also { cachedSnapshot = it }
    }

    suspend fun snapshot(): Snapshot = data.first().also { cachedSnapshot = it }

    /** Remove saved overrides atomically so every preference uses its declared default. */
    suspend fun resetToDefaults() {
        cachedSnapshot = Snapshot(dataStore.edit { it.clear() })
    }

    suspend fun withMutableSnapshot(block: (MutableSnapshot) -> Unit) {
        val updated = dataStore.edit {
            block(MutableSnapshot(it))
        }
        cachedSnapshot = Snapshot(updated)
    }

    private val validators = mutableMapOf<String, (Any) -> Boolean>()

    private inline fun <reified T : Any> registerPref(key: Preferences.Key<T>, defaultValue: T): PrefDelegate<T> = PrefDelegate(this, key, defaultValue).also { validators[key.name] = { it is T } }

    private inline fun <reified T : Any> registerPref(key: Preferences.Key<T>, defaultValue: Nothing?): PrefDelegate<T?> = PrefDelegate(this, key, defaultValue).also { validators[key.name] = { it is T } }

    protected fun validateImportedPreferences(values: Preferences) {
        values.asMap().forEach { (key, value) ->
            require(validators[key.name]?.invoke(value) != false) { "Invalid type for preference ${key.name}" }
        }
    }

    protected fun boolPref(
        key: String,
        defaultValue: Boolean,
    ) = registerPref(booleanPreferencesKey(name = key), defaultValue)

    protected fun intPref(
        key: String,
        defaultValue: Int,
    ) = registerPref(intPreferencesKey(name = key), defaultValue)

    protected fun floatPref(
        key: String,
        defaultValue: Float,
    ) = registerPref(floatPreferencesKey(name = key), defaultValue)

    protected fun doublePref(
        key: String,
        defaultValue: Double,
    ) = registerPref(doublePreferencesKey(name = key), defaultValue)

    protected fun longPref(
        key: String,
        defaultValue: Long,
    ) = registerPref(longPreferencesKey(name = key), defaultValue)

    protected fun stringPref(
        key: String,
        defaultValue: String,
    ) = registerPref(stringPreferencesKey(name = key), defaultValue)

    protected fun stringOrNullPref(
        key: String,
    ) = registerPref(stringPreferencesKey(name = key), null)

    protected fun stringSetPref(
        key: String,
        defaultValue: Set<String> = emptySet(),
    ) = registerPref(stringSetPreferencesKey(name = key), defaultValue)

    protected fun stringSetOrNullPref(
        key: String,
    ) = registerPref(stringSetPreferencesKey(name = key), null)

    protected fun byteArrayPref(
        key: String,
        defaultValue: ByteArray,
    ) = registerPref(byteArrayPreferencesKey(name = key), defaultValue)
}
