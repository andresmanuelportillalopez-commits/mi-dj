package com.midj.app.ai

import android.content.Context
import com.midj.core.lyrics.CtcViterbiAligner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Consola de Logs Precisos de IA con telemetría profunda de redes neuronales (Pulsar v1.6.3):
 *  - Expone un `StateFlow<String>` actualizado en vivo mientras corren los motores ONNX.
 *  - Persiste automáticamente cada cambio en `cacheDir/last_ai_diagnostic.txt` (incluso ante
 *    excepciones o cancelaciones) para auditar rendimiento, tensores, balance RMS, salida cruda
 *    de la red CTC, transcripción greedy, métricas Viterbi DP y recorte de islas vocales.
 */
class AiDiagnosticsLogger(context: Context) {

    private val logFile = File(context.cacheDir, "last_ai_diagnostic.txt")
    private val lock = Any()
    private val builder = StringBuilder(6144)

    private val _report = MutableStateFlow(loadPersisted())
    val report: StateFlow<String> = _report

    private fun loadPersisted(): String = runCatching {
        if (logFile.isFile) logFile.readText(Charsets.UTF_8) else ""
    }.getOrDefault("")

    fun startRun(title: String, songId: Long, modeLabel: String) {
        synchronized(lock) {
            builder.setLength(0)
            appendRaw("══════════════════════════════════════════════")
            appendRaw("PULSAR v1.6.3 · DIAGNÓSTICO IA OFFLINE (ONNX)")
            appendRaw("Fecha: ${nowFull()}")
            appendRaw("Pista: $title (ID=$songId) · Modo: $modeLabel")
            appendRaw("RAM JVM inicio: ${heapSummary()}")
            appendRaw("══════════════════════════════════════════════")
            publishLocked()
        }
    }

    fun ensureHeader(title: String, songId: Long, modeLabel: String) {
        synchronized(lock) {
            if (builder.isEmpty()) {
                val persisted = _report.value
                if (persisted.isNotBlank()) {
                    builder.append(persisted)
                    if (!persisted.endsWith('\n')) builder.append('\n')
                    appendRaw("")
                    appendRaw("────────── Continuación ($modeLabel · ${nowClock()}) ──────────")
                    appendRaw("Pista: $title (ID=$songId) · RAM JVM: ${heapSummary()}")
                    publishLocked()
                } else {
                    startRun(title, songId, modeLabel)
                }
            } else {
                appendRaw("")
                appendRaw("────────── Etapa: $modeLabel (${nowClock()}) ──────────")
                appendRaw("RAM JVM: ${heapSummary()}")
                publishLocked()
            }
        }
    }

    fun logDecodeSummary(
        origSampleRate: Int,
        origChannels: Int,
        durationMs: Long,
        decodeMs: Long,
    ) {
        synchronized(lock) {
            appendLine("[1. CONTEXTO Y DECODIFICACIÓN]")
            appendRaw("  • Duración audio : ${formatDurationMs(durationMs)}")
            appendRaw("  • Formato origen : $origSampleRate Hz · ${origChannels}ch → PCM 44100 Hz 2ch (streaming disco)")
            appendRaw("  • Tiempo decode  : $decodeMs ms")
            appendRaw("  • RAM JVM post   : ${heapSummary()}")
            publishLocked()
        }
    }

    fun logVocalSeparationStart(
        modelFileName: String,
        provider: String,
        fallbackReason: String?,
        inputShape: String,
        outputShape: String,
        profileLabel: String,
        overlapLabel: String,
        stepLabel: String,
        segSamples: Int,
        totalBlocks: Int,
    ) {
        synchronized(lock) {
            appendLine("[2. INSPECCIÓN UVR-MDX-NET · SEPARACIÓN VOCAL]")
            appendRaw("  • Modelo ONNX    : $modelFileName")
            appendRaw("  • Provider activo: $provider")
            if (!fallbackReason.isNullOrBlank()) {
                appendRaw("  • Fallback NNAPI : $fallbackReason")
            }
            appendRaw("  • Tensores IO    : in=$inputShape → out=$outputShape")
            appendRaw("  • Perfil/Overlap : $profileLabel · overlap=$overlapLabel (paso $stepLabel) · seg=$segSamples muestras")
            appendRaw("  • Bloques totales: $totalBlocks")
            publishLocked()
        }
    }

    fun logVocalSeparationDone(
        blocksProcessed: Int,
        minBlockMs: Long,
        avgMsPerBlock: Double,
        maxBlockMs: Long,
        totalInferenceMs: Long,
        audioDurationMs: Long,
        vocalsRms: Float,
        instrumentalRms: Float,
        observedOutputShape: String? = null,
    ) {
        val totalSec = totalInferenceMs / 1000.0
        val xRt = if (totalInferenceMs > 0L) audioDurationMs.toDouble() / totalInferenceMs.toDouble() else 0.0
        val balanceHint = when {
            instrumentalRms < 0.005f && vocalsRms > 0.03f -> " ⚠ instrumental casi mudo (¿modelo invertido?)"
            vocalsRms < 0.003f && instrumentalRms > 0.03f -> " ⚠ voz casi nula (¿pista instrumental o modelo invertido?)"
            vocalsRms > instrumentalRms * 1.85f && instrumentalRms > 0.005f -> " ⚠ energía vocal muy alta vs. música"
            else -> " (equilibrio normal)"
        }
        val ratio = if (instrumentalRms > 1e-5f) vocalsRms / instrumentalRms else 0f
        synchronized(lock) {
            if (!observedOutputShape.isNullOrBlank()) {
                appendRaw("  • Salida real    : out=$observedOutputShape")
            }
            appendRaw(
                "  • Latencia bloque: min=${minBlockMs} ms / prom=${fmt1(avgMsPerBlock)} ms / max=${maxBlockMs} ms ($blocksProcessed bloques)"
            )
            appendRaw("  • Tiempo total   : ${fmt2(totalSec)} s · Velocidad real: ${fmt2(xRt)}xRT")
            appendRaw(
                "  • Balance energía: vocals.wav RMS=${fmt4(vocalsRms)} vs instrumental.wav RMS=${fmt4(instrumentalRms)} " +
                    "(ratio=${fmt2(ratio.toDouble())})$balanceHint"
            )
            appendRaw("  • RAM JVM post   : ${heapSummary()}")
            publishLocked()
        }
    }

    fun logCtcStart(
        modelFileName: String,
        provider: String,
        fallbackReason: String?,
        vocabSize: Int,
        blankId: Int,
        blankSymbol: String,
        totalChunks: Int,
        audioDurationMs: Long,
        totalLines: Int,
        totalWords: Int,
    ) {
        synchronized(lock) {
            appendLine("[3. INSPECCIÓN ALINEADOR CTC]")
            appendRaw("  • Modelo ONNX    : $modelFileName")
            appendRaw("  • Provider activo: $provider")
            if (!fallbackReason.isNullOrBlank()) {
                appendRaw("  • Fallback NNAPI : $fallbackReason")
            }
            appendRaw("  • Vocabulario    : vocab.json=$vocabSize tokens · blankId=$blankId (símbolo «$blankSymbol»)")
            appendRaw("  • Audio vocals   : ${formatDurationMs(audioDurationMs)} · $totalChunks fragmentos de 24 s (streaming)")
            appendRaw("  • Letra entrada  : $totalLines líneas · $totalWords palabras")
            publishLocked()
        }
    }

    fun logCtcDone(
        chunksProcessed: Int,
        inferenceMs: Long,
        viterbiMs: Long,
        totalFrames: Int,
        outputVocabV: Int,
        blankResolution: CtcViterbiAligner.BlankTokenResolution,
        rawMin: Float,
        rawMax: Float,
        rawMean: Float,
        rawIsLogSoftmax: Boolean,
        topTokens: List<CtcViterbiAligner.TokenShare>,
        greedyTranscript: String,
        viterbiMetrics: CtcViterbiAligner.ViterbiAlignmentMetrics,
        firstWordMs: Long?,
        lastWordMs: Long?,
        audioDurationMs: Long,
    ) {
        val infSec = inferenceMs / 1000.0
        val xRt = if (inferenceMs > 0L) audioDurationMs.toDouble() / inferenceMs.toDouble() else 0.0
        val rangeStr = if (firstWordMs != null && lastWordMs != null) {
            "${formatLrcMmSs(firstWordMs)} → ${formatLrcMmSs(lastWordMs)}"
        } else {
            "sin palabras"
        }
        val vocabCheck = if (blankResolution.vocabMatchesOutput) {
            "OK (V=$outputVocabV == vocab=${blankResolution.vocabSize})"
        } else {
            "⚠ DESAJUSTE (V=$outputVocabV != vocab=${blankResolution.vocabSize})"
        }
        val rawKind = if (rawIsLogSoftmax) "log_softmax (ya normalizado)" else "logits crudos (aplicado log_softmax)"
        val topTokensStr = if (topTokens.isEmpty()) {
            "sin datos"
        } else {
            topTokens.joinToString(", ") { t -> "${t.symbol}=${fmt1(t.percentage.toDouble())}%" }
        }
        val greedyDisplay = if (greedyTranscript.isBlank()) "(vacío / solo blanks)" else "\"$greedyTranscript\""

        synchronized(lock) {
            appendRaw("  • Tensor salida  : [1, $totalFrames, $outputVocabV] · Validación vocab: $vocabCheck")
            appendRaw("  • Token <blank>  : blankId=${blankResolution.blankId} («${blankResolution.symbol}»)")
            appendRaw(
                "  • Salida cruda   : min=${fmt3(rawMin)} / max=${fmt3(rawMax)} / media=${fmt3(rawMean)} · formato=$rawKind"
            )
            appendRaw("  • topTokens      : $topTokensStr")
            appendRaw("  • Greedy (~80c)  : $greedyDisplay")
            appendRaw("  • Inferencia ONNX: ${fmt2(infSec)} s ($chunksProcessed fragmentos · ${fmt2(xRt)}xRT)")
            appendRaw(
                "  • Viterbi DP     : $viterbiMs ms ($totalFrames frames) · " +
                    "argmax <blank>=${fmt1(viterbiMetrics.argmaxBlankPct.toDouble())}% vs " +
                    "Viterbi <blank>=${fmt1(viterbiMetrics.viterbiBlankPct.toDouble())}% · " +
                    "avgLogProb=${fmt3(viterbiMetrics.avgLogProb)}"
            )
            appendRaw("  • Rango cubierto : $rangeStr")
            appendRaw("  • RAM JVM post   : ${heapSummary()}")
            publishLocked()
        }
    }

    fun logCoherenceAndTrim(
        totalLines: Int,
        alignedLines: Int,
        totalWords: Int,
        alignedWords: Int,
        avgWordMs: Long,
        stats: CtcViterbiAligner.EnergyTrimStats,
        anomalousGaps: List<String>,
    ) {
        synchronized(lock) {
            appendLine("[4. AUDITORÍA DE COHERENCIA Y RECORTE VOCAL]")
            appendRaw("  • Cobertura      : $alignedLines/$totalLines líneas · $alignedWords/$totalWords palabras")
            appendRaw("  • Energía RMS    : noiseFloor=${fmt4(stats.noiseFloorRms)} · threshold=${fmt4(stats.thresholdRms)}")
            appendRaw(
                "  • Recorte vocal  : ${stats.trimmedWordsCount} palabras recortadas " +
                    "(${stats.totalMsTrimmed} ms limpiados · ${stats.islandSplitsCount} islas vocales aisladas)"
            )
            appendRaw("  • Promedio/pal.  : $avgWordMs ms")
            if (stats.longWordAlerts.isEmpty() && anomalousGaps.isEmpty()) {
                appendRaw("  • Alertas        : Ninguna (coherencia óptima)")
            } else {
                appendRaw("  • Alertas        : ${stats.longWordAlerts.size} palabras > 3.5 s · ${anomalousGaps.size} huecos anómalos")
                stats.longWordAlerts.take(5).forEach { alert ->
                    appendRaw("      ⚠ Palabra larga: $alert")
                }
                anomalousGaps.take(5).forEach { gap ->
                    appendRaw("      ⚠ Hueco anómalo: $gap")
                }
            }
            if (stats.firstSamples.isNotEmpty()) {
                appendRaw("  • Muestra (primeras ${stats.firstSamples.size} palabras):")
                for (s in stats.firstSamples) {
                    val b0 = formatLrcMmSs(s.beforeStartMs)
                    val b1 = formatLrcMmSs(s.beforeEndMs)
                    val a0 = formatLrcMmSs(s.afterStartMs)
                    val a1 = formatLrcMmSs(s.afterEndMs)
                    appendRaw("      \"${s.text}\": [antes: $b0→$b1] → [final: $a0→$a1] (${s.finalDurationMs} ms)")
                }
            }
            publishLocked()
        }
    }

    fun logError(phase: String, error: Throwable) {
        val summary = error.message?.replace('\n', ' ')?.trim()?.take(240).orEmpty()
        synchronized(lock) {
            appendLine("[ERROR · $phase]")
            appendRaw("  • Excepción: ${error.javaClass.simpleName}")
            if (summary.isNotEmpty()) {
                appendRaw("  • Detalle  : $summary")
            }
            appendRaw("  • RAM JVM  : ${heapSummary()}")
            publishLocked()
        }
    }

    fun logCancelled(phase: String) {
        synchronized(lock) {
            appendLine("[CANCELADO · $phase]")
            appendRaw("  • Operación cancelada por el usuario · RAM JVM: ${heapSummary()}")
            publishLocked()
        }
    }

    fun clear() {
        synchronized(lock) {
            builder.setLength(0)
            runCatching { logFile.delete() }
            _report.value = ""
        }
    }

    private fun appendLine(text: String) {
        builder.append('[').append(nowClock()).append("] ").append(text).append('\n')
    }

    private fun appendRaw(text: String) {
        builder.append(text).append('\n')
    }

    private fun publishLocked() {
        val text = builder.toString()
        _report.value = text
        runCatching {
            logFile.parentFile?.mkdirs()
            logFile.writeText(text, Charsets.UTF_8)
        }
    }

    companion object {
        private fun nowFull(): String =
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())

        private fun nowClock(): String =
            SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())

        fun heapSummary(): String {
            val rt = Runtime.getRuntime()
            val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024.0 * 1024.0)
            val maxMb = rt.maxMemory() / (1024.0 * 1024.0)
            return String.format(Locale.US, "%.1f MB / %.0f MB", usedMb, maxMb)
        }

        fun formatDurationMs(ms: Long): String {
            val clamped = ms.coerceAtLeast(0L)
            val mins = clamped / 60_000L
            val secs = (clamped % 60_000L) / 1000L
            val millis = clamped % 1000L
            return String.format(Locale.US, "%02d:%02d.%03d", mins, secs, millis)
        }

        fun formatLrcMmSs(ms: Long): String {
            val clamped = ms.coerceAtLeast(0L)
            val mins = clamped / 60_000L
            val secs = (clamped % 60_000L) / 1000L
            val cs = (clamped % 1000L) / 10L
            return String.format(Locale.US, "%02d:%02d.%02d", mins, secs, cs)
        }

        fun formatTensorShape(shape: LongArray?): String {
            if (shape == null || shape.isEmpty()) return "[]"
            return shape.joinToString(prefix = "[", postfix = "]", separator = ",")
        }

        private fun fmt1(v: Double): String = String.format(Locale.US, "%.1f", v)
        private fun fmt2(v: Double): String = String.format(Locale.US, "%.2f", v)
        private fun fmt3(v: Float): String = String.format(Locale.US, "%.3f", v)
        private fun fmt4(v: Float): String = String.format(Locale.US, "%.4f", v)
    }
}
