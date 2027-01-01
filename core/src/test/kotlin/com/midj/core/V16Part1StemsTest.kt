package com.midj.core

import com.midj.core.audio.MdxStftProcessor
import com.midj.core.audio.StemAudioMixer
import com.midj.core.audio.StemCacheEntry
import com.midj.core.audio.StemCacheLruPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Pruebas unitarias Pulsar v1.6 Parte 1:
 *  1. Política LRU de caché privada de stems (máximo 15 canciones, respeta canción protegida).
 *  2. Mezcla `instrumental + vocals * vocalGain` con protección anti-clipping en `[-1f, 1f]`.
 *  3. Reconstrucción STFT -> iSTFT de `MdxStftProcessor` (incluyendo tamaño compuesto `3 * 2^k` de UVR-MDX-NET).
 */
class V16Part1StemsTest {

    @Test fun politicaLruExpulsaMasAntiguasAlSuperar15YProtegeCancionActiva() {
        // 15 canciones exactas -> 0 expulsiones
        val exact15 = (1L..15L).map { id -> StemCacheEntry(songId = id, lastUsedMs = id * 1000L, sizeBytes = 40_000_000L) }
        assertTrue(StemCacheLruPolicy.selectEntriesToEvict(exact15).isEmpty())

        // 18 canciones -> expulsa las 3 más antiguas (1, 2, 3)
        val eighteen = (1L..18L).map { id -> StemCacheEntry(songId = id, lastUsedMs = id * 1000L, sizeBytes = 40_000_000L) }
        val evicted = StemCacheLruPolicy.selectEntriesToEvict(eighteen, maxEntries = 15)
        assertEquals(listOf(1L, 2L, 3L), evicted.map { it.songId })

        // Si la canción 1 está sonando ahora (protegida), expulsa (2, 3, 4) y jamás toca la 1
        val evictedProtected = StemCacheLruPolicy.selectEntriesToEvict(
            entries = eighteen,
            maxEntries = 15,
            protectedSongIds = setOf(1L),
        )
        assertEquals(listOf(2L, 3L, 4L), evictedProtected.map { it.songId })
        assertFalse(evictedProtected.any { it.songId == 1L })
    }

    @Test fun mezclaInstrumentalMasVocalGainApagaCantanteEnCeroYProtegeContraClipping() {
        // 1. vocalGain = 0% apaga completamente al cantante (solo instrumental limpio)
        assertEquals(0.42f, StemAudioMixer.mixSample(instrumental = 0.42f, vocals = 0.85f, vocalGain = 0f), 0.0001f)
        assertEquals(-0.35f, StemAudioMixer.mixSample(instrumental = -0.35f, vocals = -0.90f, vocalGain = 0f), 0.0001f)

        // 2. vocalGain = 30% sirve de guía suave exacta dentro del rango lineal
        val guide = StemAudioMixer.mixSample(instrumental = 0.40f, vocals = 0.50f, vocalGain = 0.30f)
        assertEquals(0.55f, guide, 0.0001f)

        // 3. Mezcla en bloque con picos extremos (+1.8 y -1.8) queda estrictamente dentro de [-1f, 1f] sin NaN ni wrap-around
        val inst = floatArrayOf(0.95f, -0.95f, 0.90f, 0.0f)
        val voc = floatArrayOf(0.90f, -0.90f, 0.85f, 0.50f)
        val mixed = StemAudioMixer.mixBuffers(inst, voc, vocalGain = 1.0f)
        for (v in mixed) {
            assertTrue("Muestra fuera de rango o NaN: $v", v.isFinite() && v in -1.0f..1.0f)
        }
        assertTrue("Pico positivo debe conservar signo positivo cerca del techo", mixed[0] > 0.92f && mixed[0] <= 1.0f)
        assertTrue("Pico negativo debe conservar signo negativo cerca del piso", mixed[1] < -0.92f && mixed[1] >= -1.0f)
        assertEquals(0.50f, mixed[3], 0.0001f)
    }

    @Test fun mdxStftIstftReconstruyeSenoideEstereoEnTamanoCompuesto() {
        // nFft = 384 = 3 * 128 (misma estructura 3 * 2^k que 6144 = 3 * 2048 en UVR-MDX-NET-Inst_HQ_3)
        val proc = MdxStftProcessor(nFft = 384, hopSize = 96, dimF = 192, dimT = 16)
        val n = proc.segmentSamples
        val left = FloatArray(n) { i -> (0.5 * sin(2.0 * PI * 440.0 * i / 44_100.0)).toFloat() }
        val right = FloatArray(n) { i -> (0.4 * sin(2.0 * PI * 660.0 * i / 44_100.0)).toFloat() }

        val tensor = proc.stftToMdxTensor(left, right)
        assertEquals(4 * 192 * 16, tensor.size)

        val (recL, recR) = proc.mdxTensorToStereo(tensor)
        assertEquals(n, recL.size)
        assertEquals(n, recR.size)

        // Comprobar baja distorsión en la zona interior (lejos de bordes de padding)
        var maxErrL = 0f
        var maxErrR = 0f
        for (i in 256 until n - 256) {
            maxErrL = maxOf(maxErrL, abs(left[i] - recL[i]))
            maxErrR = maxOf(maxErrR, abs(right[i] - recR[i]))
        }
        assertTrue("Error reconstrucción L demasiado alto: $maxErrL", maxErrL < 0.02f)
        assertTrue("Error reconstrucción R demasiado alto: $maxErrR", maxErrR < 0.02f)
    }

    @Test fun mdxStftReutilizacionDeBuferesProduceResultadoIdenticoEnMultiplesSegmentos() {
        val proc = MdxStftProcessor(nFft = 384, hopSize = 96, dimF = 192, dimT = 16)
        val n = proc.segmentSamples
        val work = proc.createWorkBuffers()
        val tensorBuf = FloatArray(proc.tensorElementCount)
        val outL = FloatArray(n)
        val outR = FloatArray(n)

        for (seg in 0 until 3) {
            val freqL = 330.0 + seg * 110.0
            val freqR = 520.0 + seg * 90.0
            val left = FloatArray(n) { i -> (0.45 * sin(2.0 * PI * freqL * i / 44_100.0)).toFloat() }
            val right = FloatArray(n) { i -> (0.35 * sin(2.0 * PI * freqR * i / 44_100.0)).toFloat() }

            val refTensor = proc.stftToMdxTensor(left, right)
            proc.stftToMdxTensorInto(left, right, tensorBuf, work)
            for (i in refTensor.indices) {
                assertEquals(refTensor[i], tensorBuf[i], 0f)
            }

            val (refL, refR) = proc.mdxTensorToStereo(refTensor)
            proc.mdxTensorToStereoInto(tensorBuf, outL, outR, work)
            for (i in 0 until n) {
                assertEquals(refL[i], outL[i], 0f)
                assertEquals(refR[i], outR[i], 0f)
            }
        }
    }
}
