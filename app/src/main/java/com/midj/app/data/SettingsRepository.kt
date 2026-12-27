package com.midj.app.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "ajustes")

data class EqSettings(val enabled: Boolean, val preset: Int, val bandLevels: List<Int>)

class SettingsRepository(private val context: Context) {
    private val kFolder = stringPreferencesKey("folder_uri")
    private val kEqEnabled = booleanPreferencesKey("eq_enabled")
    private val kEqPreset = intPreferencesKey("eq_preset")
    private val kEqBands = stringPreferencesKey("eq_bands")

    val folderUri: Flow<String?> = context.dataStore.data.map { it[kFolder] }

    suspend fun folderUriNow(): String? = folderUri.first()

    suspend fun setFolderUri(uri: String) {
        context.dataStore.edit { it[kFolder] = uri }
    }

    val eq: Flow<EqSettings> = context.dataStore.data.map { p ->
        EqSettings(
            enabled = p[kEqEnabled] ?: false,
            preset = p[kEqPreset] ?: -1,
            bandLevels = p[kEqBands]?.split(',')?.mapNotNull { it.toIntOrNull() } ?: emptyList(),
        )
    }

    suspend fun eqNow(): EqSettings = eq.first()

    suspend fun saveEq(s: EqSettings) {
        context.dataStore.edit {
            it[kEqEnabled] = s.enabled
            it[kEqPreset] = s.preset
            it[kEqBands] = s.bandLevels.joinToString(",")
        }
    }
}
