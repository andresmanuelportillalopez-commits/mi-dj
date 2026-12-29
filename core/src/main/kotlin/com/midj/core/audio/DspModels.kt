package com.midj.core.audio

/**
 * Modelo puro de DSP de 15 bandas + controles rápidos de tono (Graves/Agudos), Preamp y Limitador.
 * Independiente de Android para ser probado directamente en `:core:test`.
 */
enum class DspPreset(
    val id: String,
    val labelEs: String,
    val labelEn: String,
    val preampDb: Float,
    val bassDb: Float,
    val trebleDb: Float,
    /** Ganancias base en dB para las 15 bandas (25 Hz .. 16 kHz). */
    val bandGainsDb: List<Float>,
) {
    FLAT(
        id = "flat",
        labelEs = "Plano",
        labelEn = "Flat",
        preampDb = 0f,
        bassDb = 0f,
        trebleDb = 0f,
        bandGainsDb = listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
    ),
    ROCK_METAL(
        id = "rock_metal",
        labelEs = "Rock / Metal",
        labelEn = "Rock / Metal",
        preampDb = -1.5f,
        bassDb = 2.0f,
        trebleDb = 2.5f,
        bandGainsDb = listOf(2.5f, 3.5f, 3.0f, 1.5f, 0f, -1.5f, -2.0f, -1.0f, 0.5f, 2.0f, 3.0f, 3.5f, 3.0f, 2.5f, 2.0f),
    ),
    CUMBIA_FIESTA(
        id = "cumbia_fiesta",
        labelEs = "Cumbia / Fiesta",
        labelEn = "Cumbia / Party",
        preampDb = -1.5f,
        bassDb = 3.0f,
        trebleDb = 2.0f,
        bandGainsDb = listOf(2.0f, 3.5f, 4.0f, 2.5f, 1.0f, 0f, -0.5f, 0.5f, 1.5f, 2.0f, 2.5f, 2.5f, 2.0f, 1.5f, 1.0f),
    ),
    FOLCLORE_ACUSTICO(
        id = "folclore_acustico",
        labelEs = "Folclore / Acústico",
        labelEn = "Folk / Acoustic",
        preampDb = -1.0f,
        bassDb = 1.0f,
        trebleDb = 1.5f,
        bandGainsDb = listOf(0.5f, 1.0f, 1.5f, 1.5f, 1.0f, 0.5f, 1.0f, 1.5f, 2.0f, 2.5f, 2.5f, 2.0f, 1.5f, 1.0f, 0.5f),
    ),
    BASS_BOOST(
        id = "bass_boost",
        labelEs = "Bajos potentes",
        labelEn = "Bass Boost",
        preampDb = -3.0f,
        bassDb = 5.0f,
        trebleDb = 0.5f,
        bandGainsDb = listOf(4.5f, 5.5f, 5.0f, 3.5f, 2.0f, 0.5f, 0f, 0f, 0f, 0.5f, 1.0f, 1.0f, 0.5f, 0.5f, 0f),
    ),
    HEADPHONES_NIGHT(
        id = "headphones_night",
        labelEs = "Audífonos / Nocturno",
        labelEn = "Headphones / Night",
        preampDb = -1.0f,
        bassDb = 2.0f,
        trebleDb = -0.5f,
        bandGainsDb = listOf(1.5f, 2.5f, 2.0f, 1.0f, 0.5f, 0f, 0.5f, 1.0f, 1.0f, 0.5f, 0f, -0.5f, -1.0f, -1.0f, -1.5f),
    ),
    CUSTOM(
        id = "custom",
        labelEs = "Personalizado",
        labelEn = "Custom",
        preampDb = 0f,
        bassDb = 0f,
        trebleDb = 0f,
        bandGainsDb = listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
    );

    companion object {
        private val byId = entries.associateBy { it.id }
        fun fromId(id: String?): DspPreset = byId[id?.trim()?.lowercase()] ?: FLAT
    }
}

data class DspConfig(
    val enabled: Boolean = false,
    val preset: DspPreset = DspPreset.FLAT,
    val preampDb: Float = 0f,
    val bassDb: Float = 0f,
    val trebleDb: Float = 0f,
    val limiterEnabled: Boolean = true,
    val bandGainsDb: List<Float> = DspPreset.FLAT.bandGainsDb,
)

object DspMath {
    /** 15 frecuencias gráficas exactas de 25 Hz a 16 kHz (estilo Poweramp). */
    val BAND_FREQUENCIES_HZ: List<Int> = listOf(
        25, 40, 63, 100, 160, 250, 400, 630, 1000, 1600, 2500, 4000, 6300, 10000, 16000,
    )

    const val BAND_COUNT = 15
    const val MIN_BAND_DB = -12f
    const val MAX_BAND_DB = 12f
    const val MIN_TONE_DB = -10f
    const val MAX_TONE_DB = 10f
    const val MIN_PREAMP_DB = -12f
    const val MAX_PREAMP_DB = 12f
    const val MIN_EFFECTIVE_DB = -15f
    const val MAX_EFFECTIVE_DB = 15f

    /** Curva suave de shelf para Graves (25–250 Hz). */
    private val bassWeights = floatArrayOf(
        1.0f, 0.95f, 0.85f, 0.65f, 0.35f, 0.15f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f,
    )

    /** Curva suave de shelf para Agudos (2.5 kHz–16 kHz). */
    private val trebleWeights = floatArrayOf(
        0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0.15f, 0.35f, 0.65f, 0.85f, 0.95f, 1.0f,
    )

    fun clampBand(db: Float): Float = safe(db).coerceIn(MIN_BAND_DB, MAX_BAND_DB)
    fun clampTone(db: Float): Float = safe(db).coerceIn(MIN_TONE_DB, MAX_TONE_DB)
    fun clampPreamp(db: Float): Float = safe(db).coerceIn(MIN_PREAMP_DB, MAX_PREAMP_DB)

    fun fromPreset(preset: DspPreset, enabled: Boolean, limiterEnabled: Boolean = true): DspConfig =
        sanitize(
            DspConfig(
                enabled = enabled,
                preset = preset,
                preampDb = preset.preampDb,
                bassDb = preset.bassDb,
                trebleDb = preset.trebleDb,
                limiterEnabled = limiterEnabled,
                bandGainsDb = preset.bandGainsDb,
            )
        )

    fun sanitize(config: DspConfig): DspConfig {
        val bands = List(BAND_COUNT) { idx ->
            clampBand(config.bandGainsDb.getOrElse(idx) { 0f })
        }
        return config.copy(
            preampDb = clampPreamp(config.preampDb),
            bassDb = clampTone(config.bassDb),
            trebleDb = clampTone(config.trebleDb),
            bandGainsDb = bands,
        )
    }

    /**
     * Calcula las ganancias finales en dB de cada una de las 15 bandas combinando
     * EQ gráfico + Graves (Bass) + Agudos (Treble), limitadas a [-15 dB, +15 dB].
     */
    fun effectiveBandGains(config: DspConfig): List<Float> {
        val clean = sanitize(config)
        return List(BAND_COUNT) { i ->
            val combined = clean.bandGainsDb[i] +
                clean.bassDb * bassWeights[i] +
                clean.trebleDb * trebleWeights[i]
            combined.coerceIn(MIN_EFFECTIVE_DB, MAX_EFFECTIVE_DB)
        }
    }

    fun formatFreq(hz: Int): String = when {
        hz < 1000 -> "$hz"
        hz % 1000 == 0 -> "${hz / 1000}k"
        else -> "%.1fk".format(hz / 1000f)
    }

    private fun safe(v: Float): Float = if (v.isNaN() || v.isInfinite()) 0f else v
}
