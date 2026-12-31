package com.midj.app.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.midj.core.audio.DspConfig
import com.midj.core.audio.DspMath
import com.midj.core.audio.DspPreset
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

enum class CoverStyle(val id: String) {
    AMOLED_PURE("amoled"),
    AMBIENT_GLOW("ambient"),
    VINYL_FRAME("vinyl");

    companion object {
        fun fromId(raw: String?): CoverStyle = entries.firstOrNull { it.id == raw } ?: AMOLED_PURE
    }
}

enum class AppFontScale(val id: String, val multiplier: Float) {
    COMPACT("compact", 0.80f),
    NORMAL("normal", 1.00f),
    LARGE("large", 1.15f);

    companion object {
        fun fromId(raw: String?): AppFontScale = entries.firstOrNull { it.id == raw } ?: NORMAL
    }
}

enum class AppLanguage(val code: String) {
    ES("es"),
    EN("en");

    companion object {
        fun fromCode(raw: String?): AppLanguage = entries.firstOrNull { it.code == raw } ?: ES
    }
}

data class AppearanceSettings(
    val coverStyle: CoverStyle = CoverStyle.AMOLED_PURE,
    val fontScale: AppFontScale = AppFontScale.NORMAL,
    val language: AppLanguage = AppLanguage.ES,
    val visualizerEnabled: Boolean = true,
    val advancedFiltersDefault: Boolean = false,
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

    // v1.1: Motor DSP 15 bandas + Apariencia + Modo avanzado
    private val kDspEnabled = booleanPreferencesKey("dsp_enabled")
    private val kDspPreset = stringPreferencesKey("dsp_preset")
    private val kDspPreamp = floatPreferencesKey("dsp_preamp")
    private val kDspBass = floatPreferencesKey("dsp_bass")
    private val kDspTreble = floatPreferencesKey("dsp_treble")
    private val kDspLimiter = booleanPreferencesKey("dsp_limiter")
    private val kDspBands = stringPreferencesKey("dsp_bands")

    private val kCoverStyle = stringPreferencesKey("cover_style")
    private val kFontScale = stringPreferencesKey("font_scale")
    private val kLanguage = stringPreferencesKey("app_language")
    private val kVisualizerEnabled = booleanPreferencesKey("visualizer_enabled")
    private val kAdvancedFilters = booleanPreferencesKey("advanced_filters_default")
    private val kSortField = stringPreferencesKey("sort_field")
    private val kSortDirection = stringPreferencesKey("sort_direction")
    private val kSortArtistHeaders = booleanPreferencesKey("sort_artist_headers")
    private val kLibSortField = stringPreferencesKey("lib_sort_field")
    private val kLibSortDirection = stringPreferencesKey("lib_sort_direction")
    private val kLibSortArtistHeaders = booleanPreferencesKey("lib_sort_artist_headers")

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

    // ---------- v1.1: DSP 15 bandas ----------
    val dsp: Flow<DspConfig> = context.dataStore.data.map { p ->
        val preset = DspPreset.fromId(p[kDspPreset])
        val parsedBands = p[kDspBands]?.split(',')?.mapNotNull { it.toFloatOrNull() }
        val bands = if (parsedBands != null && parsedBands.size == DspMath.BAND_COUNT) parsedBands else preset.bandGainsDb
        DspMath.sanitize(
            DspConfig(
                enabled = p[kDspEnabled] ?: false,
                preset = preset,
                preampDb = p[kDspPreamp] ?: preset.preampDb,
                bassDb = p[kDspBass] ?: preset.bassDb,
                trebleDb = p[kDspTreble] ?: preset.trebleDb,
                limiterEnabled = p[kDspLimiter] ?: true,
                bandGainsDb = bands,
            )
        )
    }

    suspend fun dspNow(): DspConfig = dsp.first()

    suspend fun saveDsp(config: DspConfig) {
        val clean = DspMath.sanitize(config)
        context.dataStore.edit {
            it[kDspEnabled] = clean.enabled
            it[kDspPreset] = clean.preset.id
            it[kDspPreamp] = clean.preampDb
            it[kDspBass] = clean.bassDb
            it[kDspTreble] = clean.trebleDb
            it[kDspLimiter] = clean.limiterEnabled
            it[kDspBands] = clean.bandGainsDb.joinToString(",") { g -> "%.2f".format(java.util.Locale.US, g) }
        }
    }

    // ---------- v1.1: Apariencia, Idioma y Ordenamiento ----------
    val appearance: Flow<AppearanceSettings> = context.dataStore.data.map { p ->
        AppearanceSettings(
            coverStyle = CoverStyle.fromId(p[kCoverStyle]),
            fontScale = AppFontScale.fromId(p[kFontScale]),
            language = AppLanguage.fromCode(p[kLanguage]),
            visualizerEnabled = p[kVisualizerEnabled] ?: true,
            advancedFiltersDefault = p[kAdvancedFilters] ?: false,
        )
    }

    val sortConfig: Flow<com.midj.core.filter.TrackSortConfig> = context.dataStore.data.map { p ->
        com.midj.core.filter.TrackSortConfig(
            field = com.midj.core.filter.TrackSortField.fromId(p[kSortField]),
            direction = com.midj.core.filter.SortDirection.fromId(p[kSortDirection]),
            showArtistHeaders = p[kSortArtistHeaders] ?: true,
        )
    }

    suspend fun saveSortConfig(
        field: com.midj.core.filter.TrackSortField,
        direction: com.midj.core.filter.SortDirection,
        showArtistHeaders: Boolean,
    ) {
        context.dataStore.edit {
            it[kSortField] = field.id
            it[kSortDirection] = direction.id
            it[kSortArtistHeaders] = showArtistHeaders
        }
    }

    val librarySortConfig: Flow<com.midj.core.filter.TrackSortConfig> = context.dataStore.data.map { p ->
        com.midj.core.filter.TrackSortConfig(
            field = com.midj.core.filter.TrackSortField.fromId(p[kLibSortField]),
            direction = com.midj.core.filter.SortDirection.fromId(p[kLibSortDirection]),
            showArtistHeaders = p[kLibSortArtistHeaders] ?: false,
        )
    }

    suspend fun saveLibrarySortConfig(
        field: com.midj.core.filter.TrackSortField,
        direction: com.midj.core.filter.SortDirection,
        showArtistHeaders: Boolean,
    ) {
        context.dataStore.edit {
            it[kLibSortField] = field.id
            it[kLibSortDirection] = direction.id
            it[kLibSortArtistHeaders] = showArtistHeaders
        }
    }

    suspend fun setCoverStyle(style: CoverStyle) {
        context.dataStore.edit { it[kCoverStyle] = style.id }
    }

    suspend fun setFontScale(scale: AppFontScale) {
        context.dataStore.edit { it[kFontScale] = scale.id }
    }

    suspend fun setLanguage(lang: AppLanguage) {
        context.dataStore.edit { it[kLanguage] = lang.code }
    }

    suspend fun setVisualizerEnabled(enabled: Boolean) {
        context.dataStore.edit { it[kVisualizerEnabled] = enabled }
    }

    suspend fun setAdvancedFiltersDefault(enabled: Boolean) {
        context.dataStore.edit { it[kAdvancedFilters] = enabled }
    }

    // ---------- IA y MusicBrainz ----------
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
