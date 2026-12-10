package com.example.data.local

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.recovoDataStore by preferencesDataStore(name = "recovo_prefs")

data class RecovoSettings(
    val carveEmbeddedStreams: Boolean = true,
    val autoRepairExtensions: Boolean = true,
    val flagDuplicates: Boolean = true,
    val shadowBinEnabled: Boolean = true,
    val darkThemeEnabled: Boolean = true
)

class RecovoPreferences(private val context: Context) {

    private object Keys {
        val CARVE_STREAMS = booleanPreferencesKey("carve_embedded_streams")
        val REPAIR_EXT = booleanPreferencesKey("auto_repair_extensions")
        val FLAG_DUPES = booleanPreferencesKey("flag_duplicates")
        val SHADOW_BIN = booleanPreferencesKey("shadow_bin_enabled")
        val DARK_THEME = booleanPreferencesKey("dark_theme_enabled")
    }

    val settingsFlow: Flow<RecovoSettings> = context.recovoDataStore.data.map { prefs ->
        RecovoSettings(
            carveEmbeddedStreams = prefs[Keys.CARVE_STREAMS] ?: true,
            autoRepairExtensions = prefs[Keys.REPAIR_EXT] ?: true,
            flagDuplicates = prefs[Keys.FLAG_DUPES] ?: true,
            shadowBinEnabled = prefs[Keys.SHADOW_BIN] ?: true,
            darkThemeEnabled = prefs[Keys.DARK_THEME] ?: true
        )
    }

    suspend fun setCarveEmbeddedStreams(enabled: Boolean) {
        context.recovoDataStore.edit { it[Keys.CARVE_STREAMS] = enabled }
    }

    suspend fun setAutoRepairExtensions(enabled: Boolean) {
        context.recovoDataStore.edit { it[Keys.REPAIR_EXT] = enabled }
    }

    suspend fun setFlagDuplicates(enabled: Boolean) {
        context.recovoDataStore.edit { it[Keys.FLAG_DUPES] = enabled }
    }

    suspend fun setShadowBinEnabled(enabled: Boolean) {
        context.recovoDataStore.edit { it[Keys.SHADOW_BIN] = enabled }
    }

    suspend fun setDarkThemeEnabled(enabled: Boolean) {
        context.recovoDataStore.edit { it[Keys.DARK_THEME] = enabled }
    }
}
