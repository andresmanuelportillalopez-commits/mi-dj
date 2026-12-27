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

data class AiSettings(
    val enabled: Boolean = false,
    val hasApiKey: Boolean = false,
    val model: String = SettingsRepository.DEFAULT_GEMINI_MODEL,
    val mbContact: String = SettingsRepository.DEFAULT_MB_CONTACT,
)

class SettingsRepository(private val context: Context) {
    private val kFolder = stringPreferencesKey("folder_uri")
    private val kEqEnabled = booleanPreferencesKey("eq_enabled")
    private val kEqPreset = intPreferencesKey("eq_preset")
    private val kEqBands = stringPreferencesKey("eq_bands")

    // Fase 2: clasificación, MusicBrainz y Gemini (IA opcional, clave cifrada con Keystore)
    private val kAiEnabled = booleanPreferencesKey("ai_enabled")
    private val kAiKeyEnc = stringPreferencesKey("ai_key_enc")
    private val kAiModel = stringPreferencesKey("ai_model")
    private val kMbContact = stringPreferencesKey("mb_contact")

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

    val ai: Flow<AiSettings> = context.dataStore.data.map { p ->
        AiSettings(
            enabled = p[kAiEnabled] ?: false,
            hasApiKey = !p[kAiKeyEnc].isNullOrBlank(),
            model = p[kAiModel]?.takeIf { it.isNotBlank() } ?: DEFAULT_GEMINI_MODEL,
            mbContact = p[kMbContact]?.takeIf { it.isNotBlank() } ?: DEFAULT_MB_CONTACT,
        )
    }

    suspend fun aiNow(): AiSettings = ai.first()

    suspend fun setAiEnabled(enabled: Boolean) {
        context.dataStore.edit { it[kAiEnabled] = enabled }
    }

    suspend fun setGeminiModel(model: String) {
        val clean = model.trim().ifEmpty { DEFAULT_GEMINI_MODEL }
        context.dataStore.edit { it[kAiModel] = clean }
    }

    suspend fun setMbContact(contact: String) {
        val clean = contact.trim().ifEmpty { DEFAULT_MB_CONTACT }
        context.dataStore.edit { it[kMbContact] = clean }
    }

    /** Guarda la clave cifrada con Android Keystore; si está vacía, la borra. */
    suspend fun setGeminiApiKey(plainKey: String?) {
        val clean = plainKey?.trim()
        context.dataStore.edit { prefs ->
            if (clean.isNullOrEmpty()) prefs.remove(kAiKeyEnc)
            else prefs[kAiKeyEnc] = KeystoreCrypto.encrypt(clean)
        }
    }

    suspend fun getGeminiApiKey(): String? {
        val enc = context.dataStore.data.first()[kAiKeyEnc] ?: return null
        return KeystoreCrypto.decrypt(enc)?.takeIf { it.isNotBlank() }
    }

    companion object {
        const val DEFAULT_GEMINI_MODEL = "gemini-3.5-flash-lite"
        const val DEFAULT_MB_CONTACT = "https://github.com/andresmanuelportillalopez-commits/mi-dj"
    }
}
