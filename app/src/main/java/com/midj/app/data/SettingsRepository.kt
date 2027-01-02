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

enum class KaraokeDefaultMode(val id: String, val labelEs: String, val labelEn: String) {
    READ("read", "Lectura", "Reading"),
    STUDIO("studio", "Estudio", "Studio");

    companion object {
        fun fromId(raw: String?): KaraokeDefaultMode =
            entries.firstOrNull { it.id == raw } ?: READ
    }
}

enum class SeparationProfile(
    val id: String,
    val labelEs: String,
    val overlapRatio: Float,
    val overlapLabel: String,
    val stepLabel: String,
) {
    ULTRA_FAST("ultra_fast", "Ultra rápido", 0.125f, "12.5%", "87.5%"),
    BALANCED("balanced", "Equilibrado", 0.25f, "25%", "75%"),
    HIGH_PRECISION("high_precision", "Alta precisión", 0.50f, "50%", "50%");

    companion object {
        fun fromId(raw: String?): SeparationProfile =
            entries.firstOrNull { it.id == raw } ?: BALANCED
    }
}

enum class OnnxAcceleratorMode(
    val id: String,
    val labelEs: String,
    val descriptionEs: String,
) {
    XNNPACK_PURE(
        id = "xnnpack_pure",
        labelEs = "XNNPACK puro (4h)",
        descriptionEs = "Recomendado Android 15+ · CPU ARM64 estable sin APIs obsoletas",
    ),
    NNAPI_FP16_EXPERIMENTAL(
        id = "nnapi_fp16",
        labelEs = "NNAPI + XNNPACK (4h)",
        descriptionEs = "Experimental · Intenta NNAPI FP16 con respaldo silencioso a XNNPACK",
    );

    companion object {
        fun fromId(raw: String?): OnnxAcceleratorMode =
            entries.firstOrNull { it.id == raw } ?: XNNPACK_PURE
    }
}

data class OfflineAiSettings(
    val separationProfile: SeparationProfile = SeparationProfile.BALANCED,
    val onnxAccelerator: OnnxAcceleratorMode = OnnxAcceleratorMode.XNNPACK_PURE,
    val autoSyncLyricsOnPrepare: Boolean = true,
)

data class AppearanceSettings(
    val coverStyle: CoverStyle = CoverStyle.AMOLED_PURE,
    val fontScale: AppFontScale = AppFontScale.NORMAL,
    val language: AppLanguage = AppLanguage.ES,
    val visualizerEnabled: Boolean = true,
    val advancedFiltersDefault: Boolean = false,
    // v1.3: Motor unificado de acento, AMOLED puro, notificación Media3 y preferencias Karaoke
    val accentMode: com.midj.core.theme.AccentMode = com.midj.core.theme.AccentMode.DYNAMIC,
    val amoledPureBlack: Boolean = true,
    val notificationExtraControls: Boolean = true,
    val karaokeDefaultMode: KaraokeDefaultMode = KaraokeDefaultMode.READ,
    val karaokeKeepScreenOn: Boolean = true,
    val karaokeMicSensitivity: Int = 65,
    // v1.4: Motor DSP unificado (barrido guiado por voz y compensación Bluetooth)
    val karaokeElasticSweep: Boolean = true,
    val karaokeBluetoothLatencyMs: Int = 160,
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

    // v1.3: Pulsar AccentTheme, AMOLED puro, notificación Media3 y Karaoke
    private val kAccentMode = stringPreferencesKey("accent_mode")
    private val kAmoledPureBlack = booleanPreferencesKey("amoled_pure_black")
    private val kNotifExtraControls = booleanPreferencesKey("notif_extra_controls")
    private val kKaraokeMode = stringPreferencesKey("karaoke_default_mode")
    private val kKaraokeKeepScreenOn = booleanPreferencesKey("karaoke_keep_screen_on")
    private val kKaraokeMicSens = intPreferencesKey("karaoke_mic_sensitivity")
    // v1.4: Motor DSP unificado Karaoke
    private val kKaraokeElasticSweep = booleanPreferencesKey("karaoke_elastic_sweep")
    private val kKaraokeBtLatencyMs = intPreferencesKey("karaoke_bt_latency_ms")
    // v1.6.3: Motores IA Offline (ONNX)
    private val kAiSeparationProfile = stringPreferencesKey("ai_separation_profile")
    private val kAiOnnxAccelerator = stringPreferencesKey("ai_onnx_accelerator")
    private val kAiAutoSyncOnPrepare = booleanPreferencesKey("ai_auto_sync_on_prepare")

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

    // ---------- v1.1–v1.4: Apariencia, Acento, Notificación Media3 y Karaoke DSP ----------
    val appearance: Flow<AppearanceSettings> = context.dataStore.data.map { p ->
        AppearanceSettings(
            coverStyle = CoverStyle.fromId(p[kCoverStyle]),
            fontScale = AppFontScale.fromId(p[kFontScale]),
            language = AppLanguage.fromCode(p[kLanguage]),
            visualizerEnabled = p[kVisualizerEnabled] ?: true,
            advancedFiltersDefault = p[kAdvancedFilters] ?: false,
            accentMode = com.midj.core.theme.AccentMode.fromId(p[kAccentMode]),
            amoledPureBlack = p[kAmoledPureBlack] ?: true,
            notificationExtraControls = p[kNotifExtraControls] ?: true,
            karaokeDefaultMode = KaraokeDefaultMode.fromId(p[kKaraokeMode]),
            karaokeKeepScreenOn = p[kKaraokeKeepScreenOn] ?: true,
            karaokeMicSensitivity = (p[kKaraokeMicSens] ?: 65).coerceIn(0, 100),
            karaokeElasticSweep = p[kKaraokeElasticSweep] ?: true,
            karaokeBluetoothLatencyMs = (p[kKaraokeBtLatencyMs] ?: 160).coerceIn(0, 350),
        )
    }

    val notificationExtraControls: Flow<Boolean> = context.dataStore.data.map { p ->
        p[kNotifExtraControls] ?: true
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

    suspend fun setAccentMode(mode: com.midj.core.theme.AccentMode) {
        context.dataStore.edit { it[kAccentMode] = mode.id }
    }

    suspend fun setAmoledPureBlack(enabled: Boolean) {
        context.dataStore.edit { it[kAmoledPureBlack] = enabled }
    }

    suspend fun setNotificationExtraControls(enabled: Boolean) {
        context.dataStore.edit { it[kNotifExtraControls] = enabled }
    }

    suspend fun setKaraokeDefaultMode(mode: KaraokeDefaultMode) {
        context.dataStore.edit { it[kKaraokeMode] = mode.id }
    }

    suspend fun setKaraokeKeepScreenOn(enabled: Boolean) {
        context.dataStore.edit { it[kKaraokeKeepScreenOn] = enabled }
    }

    suspend fun setKaraokeMicSensitivity(percent: Int) {
        context.dataStore.edit { it[kKaraokeMicSens] = percent.coerceIn(0, 100) }
    }

    suspend fun setKaraokeElasticSweep(enabled: Boolean) {
        context.dataStore.edit { it[kKaraokeElasticSweep] = enabled }
    }

    suspend fun setKaraokeBluetoothLatencyMs(ms: Int) {
        context.dataStore.edit { it[kKaraokeBtLatencyMs] = ms.coerceIn(0, 350) }
    }

    // ---------- v1.6.3: Motores IA Offline (ONNX) ----------
    val offlineAi: Flow<OfflineAiSettings> = context.dataStore.data.map { p ->
        OfflineAiSettings(
            separationProfile = SeparationProfile.fromId(p[kAiSeparationProfile]),
            onnxAccelerator = OnnxAcceleratorMode.fromId(p[kAiOnnxAccelerator]),
            autoSyncLyricsOnPrepare = p[kAiAutoSyncOnPrepare] ?: true,
        )
    }

    suspend fun offlineAiNow(): OfflineAiSettings = offlineAi.first()

    suspend fun setSeparationProfile(profile: SeparationProfile) {
        context.dataStore.edit { it[kAiSeparationProfile] = profile.id }
    }

    suspend fun setOnnxAccelerator(mode: OnnxAcceleratorMode) {
        context.dataStore.edit { it[kAiOnnxAccelerator] = mode.id }
    }

    suspend fun setAutoSyncLyricsOnPrepare(enabled: Boolean) {
        context.dataStore.edit { it[kAiAutoSyncOnPrepare] = enabled }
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
