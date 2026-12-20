package com.hippo.ehviewer.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesFileSerializer
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.ehviewer.core.preferences.DataStorePreferences
import com.hippo.ehviewer.library.BrowseFolderId
import com.hippo.ehviewer.library.FolderModePersist
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsResetTest {
    private class MemoryStore : DataStore<Preferences> {
        override val data = MutableStateFlow(emptyPreferences())

        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences = transform(data.value).also { data.value = it }
    }

    private class TestSettings(store: DataStore<Preferences>) : DataStorePreferences(store) {
        val enabled = boolPref("enabled", true)
        val seconds = intPref("seconds", 5)
        val location = stringOrNullPref("location")
        val browseLayouts = stringSetPref("browse_layouts")
        val useMedia3Player = boolPref("use_media3_player_v2", true)

        fun validateImport(values: Preferences) = validateImportedPreferences(values)
    }

    @Test
    fun newerPreferenceKeySurvivesSerializationAndLeavesCurrentDefaultUsable() = runBlocking {
        val newerKey = booleanPreferencesKey("use_media3_player_v3")
        val output = ByteArrayOutputStream()
        PreferencesFileSerializer.writeTo(preferencesOf(newerKey to false), output)
        val store = MemoryStore()
        store.updateData { PreferencesFileSerializer.readFrom(output.toByteArray().inputStream()) }
        val settings = TestSettings(store)

        settings.validateImport(store.data.value)
        assertTrue(settings.useMedia3Player.valueFlow().first())
        settings.withMutableSnapshot { it[settings.useMedia3Player] = false }
        assertFalse(settings.useMedia3Player.valueFlow().first())
        assertEquals(false, store.data.value[newerKey])
    }

    @Test
    fun rejectsWrongTypesForKnownSettings() {
        val settings = TestSettings(MemoryStore())
        assertThrows(IllegalArgumentException::class.java) {
            settings.validateImport(preferencesOf(stringPreferencesKey("use_media3_player_v2") to "false"))
        }
    }

    @Test
    fun folderLayoutLockSurvivesReopeningAndCanBeOverriddenOrRemoved() = runBlocking {
        val settings = TestSettings(MemoryStore())
        var defaultLayout = 1
        fun layoutStore() = FolderModePersist(settings.browseLayouts, { it }, { it }, { defaultLayout = it })
        val parent = BrowseFolderId.webDav(1, "parent")
        val child = BrowseFolderId.webDav(1, "parent/child")
        val layouts = layoutStore()

        assertTrue(layouts.longPress(parent, 0))
        withTimeout(5_000) { settings.browseLayouts.valueFlow().first { it.isNotEmpty() } }
        assertTrue(layouts.resolve(parent)?.showLock == true)
        assertEquals(0, layouts.effective(child))
        layouts.tap(child, 1)
        assertEquals(1, layouts.effective(child))
        assertEquals(0, layoutStore().effective(child))
        assertEquals(1, defaultLayout)

        val reopened = layoutStore()
        assertFalse(reopened.longPress(parent, 0))
        withTimeout(5_000) { settings.browseLayouts.valueFlow().first { it.isEmpty() } }
        assertEquals(null, reopened.effective(child))
        reopened.tap(parent, 0)
        assertEquals(0, defaultLayout)
    }

    @Test
    fun clearingLayoutsRemovesSavedLocksAndInheritedOverrides() = runBlocking {
        val settings = TestSettings(MemoryStore())
        val layouts = FolderModePersist(settings.browseLayouts, { it }, { it }, { error("Unexpected default change") })
        val parent = BrowseFolderId.smb(1, "share")
        val child = BrowseFolderId.smb(1, "share/child")
        layouts.longPress(parent, 0)
        val saved = withTimeout(5_000) { settings.browseLayouts.valueFlow().first { it.isNotEmpty() } }
        layouts.tap(child, 1)
        assertEquals(1, layouts.effective(child))

        layouts.clear()
        withTimeout(5_000) { settings.browseLayouts.valueFlow().first { it.isEmpty() } }
        assertEquals(null, layouts.resolve(parent))
        assertEquals(null, layouts.resolve(child))

        settings.browseLayouts.value = saved
        withTimeout(5_000) { settings.browseLayouts.valueFlow().first { it == saved } }
        assertEquals(0, layouts.effective(child))
    }

    @Test
    fun resetRestoresDeclaredDefaultsAndRemovesObsoleteKeys() = runBlocking {
        val store = MemoryStore()
        val settings = TestSettings(store)
        settings.withMutableSnapshot {
            it[settings.enabled] = false
            it[settings.seconds] = 200
            it[settings.location] = "/custom/folder"
        }
        store.updateData {
            it.toMutablePreferences().apply { this[stringPreferencesKey("obsolete_setting")] = "old value" }
        }
        assertEquals(false, settings.enabled.valueFlow().first())
        assertEquals(200, settings.seconds.valueFlow().first())

        settings.resetToDefaults()

        assertTrue(store.data.value.asMap().isEmpty())
        assertEquals(true, settings.enabled.valueFlow().first())
        assertEquals(5, settings.seconds.valueFlow().first())
        assertEquals(null, settings.snapshot()[settings.location])

        // Reset leaves the store usable for subsequent preference edits.
        settings.withMutableSnapshot { it[settings.seconds] = 10 }
        assertEquals(10, settings.seconds.valueFlow().first())
    }
}
