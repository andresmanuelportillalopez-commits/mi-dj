package com.midj.core.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Procesador STFT / iSTFT puro en Kotlin para modelos `UVR-MDX-NET` ONNX:
 *  - Soporta tamaños `nFft` estándar de MDX-NET (`4096 = 2^12`, `6144 = 3 * 2^11`, `7680 = 15 * 2^9`,
 *    `8192 = 2^13`) mediante FFT Cooley-Tukey factorizada (factores 2, 3 y 5) sin librerías nativas.
 *  - Convierte un segmento estéreo `(left, right)` al tensor 4D `[1, 4, dimF, dimT]` que espera
 *    `UVR-MDX-NET` (`[L_re, L_im, R_re, R_im]`), y reconstruye el segmento estéreo vía iSTFT con
 *    ventana Hann y normalización COLA (*Constant Overlap-Add*).
 */
class MdxStftProcessor(
    val nFft: Int,
    val hopSize: Int,
    val dimF: Int,
    val dimT: Int,
) {
    private val window = FloatArray(nFft) { i ->
        // Ventana Hann periódica estándar (igual a torch.hann_window(n_fft, periodic=True))
        (0.5 - 0.5 * cos(2.0 * PI * i / nFft)).toFloat()
    }

    /** Longitud exacta en muestras de un segmento MDX-NET de [dimT] frames. */
    val segmentSamples: Int = (dimT - 1) * hopSize

    /** Tamaño total del tensor NCHW `[1, 4, dimF, dimT]` aplanado. */
    val tensorElementCount: Int = 4 * dimF * dimT

    /** Búferes temporales reutilizables por segmento para evitar asignaciones repetidas en el heap JVM. */
    class StftWorkBuffers(nFft: Int, segmentSamples: Int) {
        internal val re = FloatArray(nFft)
        internal val im = FloatArray(nFft)
        internal val acc = FloatArray(segmentSamples + nFft)
        internal val norm = FloatArray(segmentSamples + nFft)
    }

    fun createWorkBuffers(): StftWorkBuffers = StftWorkBuffers(nFft = nFft, segmentSamples = segmentSamples)

    /**
     * Calcula el tensor de entrada `[1, 4, dimF, dimT]` aplanado en orden NCHW (`FloatArray`)
     * a partir de un segmento estéreo `(left, right)` de longitud [segmentSamples].
     */
    fun stftToMdxTensor(left: FloatArray, right: FloatArray): FloatArray {
        val out = FloatArray(tensorElementCount)
        stftToMdxTensorInto(left, right, out, createWorkBuffers())
        return out
    }

    /** Variante sin asignaciones de [stftToMdxTensor] que escribe directamente en [outTensor]. */
    fun stftToMdxTensorInto(
        left: FloatArray,
        right: FloatArray,
        outTensor: FloatArray,
        work: StftWorkBuffers = createWorkBuffers(),
    ) {
        val planeSize = dimF * dimT
        require(outTensor.size >= 4 * planeSize) { "outTensor demasiado pequeño (${outTensor.size} < ${4 * planeSize})" }
        val pad = nFft / 2
        val re = work.re
        val im = work.im

        for (ch in 0 until 2) {
            val src = if (ch == 0) left else right
            val rePlaneOffset = (ch * 2) * planeSize
            val imPlaneOffset = (ch * 2 + 1) * planeSize

            for (t in 0 until dimT) {
                val center = t * hopSize
                for (k in 0 until nFft) {
                    val idx = center - pad + k
                    val sample = reflectSample(src, idx)
                    re[k] = sample * window[k]
                    im[k] = 0f
                }
                fft(re, im, inverse = false)
                for (f in 0 until dimF) {
                    val off = f * dimT + t
                    outTensor[rePlaneOffset + off] = re[f]
                    outTensor[imPlaneOffset + off] = im[f]
                }
            }
        }
    }

    /**
     * Reconstruye un par estéreo `(left, right)` de longitud [segmentSamples] desde el tensor
     * de salida MDX-NET `[1, 4, dimF, dimT]` mediante iSTFT + ventana Hann + normalización COLA.
     */
    fun mdxTensorToStereo(tensor4d: FloatArray): Pair<FloatArray, FloatArray> {
        val outL = FloatArray(segmentSamples)
        val outR = FloatArray(segmentSamples)
        mdxTensorToStereoInto(tensor4d, outL, outR, createWorkBuffers())
        return outL to outR
    }

    /** Variante sin asignaciones de [mdxTensorToStereo] que escribe directamente en [outL] y [outR]. */
    fun mdxTensorToStereoInto(
        tensor4d: FloatArray,
        outL: FloatArray,
        outR: FloatArray,
        work: StftWorkBuffers = createWorkBuffers(),
    ) {
        val planeSize = dimF * dimT
        val pad = nFft / 2
        val totalPadded = segmentSamples + 2 * pad
        val re = work.re
        val im = work.im
        val acc = work.acc
        val norm = work.norm
        val nyquistBin = nFft / 2

        for (ch in 0 until 2) {
            acc.fill(0f, 0, totalPadded)
            norm.fill(0f, 0, totalPadded)
            val rePlaneOffset = (ch * 2) * planeSize
            val imPlaneOffset = (ch * 2 + 1) * planeSize

            for (t in 0 until dimT) {
                re.fill(0f)
                im.fill(0f)
                val maxBin = minOf(dimF, nyquistBin + 1)
                for (f in 0 until maxBin) {
                    val off = f * dimT + t
                    val rVal = tensor4d[rePlaneOffset + off]
                    val iVal = tensor4d[imPlaneOffset + off]
                    re[f] = rVal
                    im[f] = iVal
                    if (f > 0 && f < nyquistBin) {
                        re[nFft - f] = rVal
                        im[nFft - f] = -iVal
                    }
                }
                fft(re, im, inverse = true)
                val base = t * hopSize
                for (k in 0 until nFft) {
                    val w = window[k]
                    val pos = base + k
                    if (pos in 0 until totalPadded) {
                        acc[pos] += re[k] * w
                        norm[pos] += w * w
                    }
                }
            }

            val dst = if (ch == 0) outL else outR
            for (i in 0 until segmentSamples) {
                val p = i + pad
                val d = norm[p]
                dst[i] = if (d > 1e-6f) (acc[p] / d).coerceIn(-1.5f, 1.5f) else 0f
            }
        }
    }

    private fun reflectSample(src: FloatArray, idx: Int): Float {
        if (src.isEmpty()) return 0f
        if (idx in src.indices) return src[idx]
        if (src.size == 1) return src[0]
        var i = idx
        val max = src.size - 1
        while (i < 0 || i > max) {
            i = if (i < 0) -i else 2 * max - i
        }
        return src[i]
    }

    companion object {
        /**
         * FFT/iFFT Cooley-Tukey de propósito general para tamaños compuestos de factores 2, 3 y 5
         * (cubre `4096`, `6144`, `7680`, `8192` usados por todos los modelos UVR-MDX-NET).
         */
        fun fft(re: FloatArray, im: FloatArray, inverse: Boolean) {
            val n = re.size
            if (n <= 1) return
            if (n and (n - 1) == 0) {
                fftRadix2(re, im, inverse)
                return
            }
            // Descomponer factores impares pequeños (3 o 5) hasta llegar a potencia de 2
            val factor = when {
                n % 3 == 0 -> 3
                n % 5 == 0 -> 5
                else -> {
                    dftFallback(re, im, inverse)
                    return
                }
            }
            val subN = n / factor
            val subRe = Array(factor) { FloatArray(subN) }
            val subIm = Array(factor) { FloatArray(subN) }
            for (r in 0 until factor) {
                for (k in 0 until subN) {
                    val idx = k * factor + r
                    subRe[r][k] = re[idx]
                    subIm[r][k] = im[idx]
                }
                fft(subRe[r], subIm[r], inverse)
            }
            val sign = if (inverse) 2.0 * PI else -2.0 * PI
            for (k in 0 until subN) {
                for (m in 0 until factor) {
                    val outIdx = k + m * subN
                    var sumRe = 0.0
                    var sumIm = 0.0
                    for (r in 0 until factor) {
                        val angle = sign * r * outIdx / n
                        val wr = cos(angle)
                        val wi = sin(angle)
                        val xr = subRe[r][k].toDouble()
                        val xi = subIm[r][k].toDouble()
                        sumRe += xr * wr - xi * wi
                        sumIm += xr * wi + xi * wr
                    }
                    if (inverse) {
                        re[outIdx] = (sumRe / factor).toFloat()
                        im[outIdx] = (sumIm / factor).toFloat()
                    } else {
                        re[outIdx] = sumRe.toFloat()
                        im[outIdx] = sumIm.toFloat()
                    }
                }
            }
        }

        private fun fftRadix2(re: FloatArray, im: FloatArray, inverse: Boolean) {
            val n = re.size
            var j = 0
            for (i in 1 until n) {
                var bit = n shr 1
                while (j and bit != 0) {
                    j = j xor bit
                    bit = bit shr 1
                }
                j = j xor bit
                if (i < j) {
                    val tr = re[i]; re[i] = re[j]; re[j] = tr
                    val ti = im[i]; im[i] = im[j]; im[j] = ti
                }
            }
            val dir = if (inverse) 2.0 * PI else -2.0 * PI
            var len = 2
            while (len <= n) {
                val half = len shr 1
                val ang = dir / len
                val wLenRe = cos(ang)
                val wLenIm = sin(ang)
                var i = 0
                while (i < n) {
                    var wRe = 1.0
                    var wIm = 0.0
                    for (k in 0 until half) {
                        val uRe = re[i + k].toDouble()
                        val uIm = im[i + k].toDouble()
                        val vRe = re[i + k + half] * wRe - im[i + k + half] * wIm
                        val vIm = re[i + k + half] * wIm + im[i + k + half] * wRe
                        re[i + k] = (uRe + vRe).toFloat()
                        im[i + k] = (uIm + vIm).toFloat()
                        re[i + k + half] = (uRe - vRe).toFloat()
                        im[i + k + half] = (uIm - vIm).toFloat()
                        val nextWRe = wRe * wLenRe - wIm * wLenIm
                        wIm = wRe * wLenIm + wIm * wLenRe
                        wRe = nextWRe
                    }
                    i += len
                }
                len = len shl 1
            }
            if (inverse) {
                val invN = 1f / n
                for (i in 0 until n) {
                    re[i] *= invN
                    im[i] *= invN
                }
            }
        }

        private fun dftFallback(re: FloatArray, im: FloatArray, inverse: Boolean) {
            val n = re.size
            val outRe = FloatArray(n)
            val outIm = FloatArray(n)
            val sign = if (inverse) 2.0 * PI else -2.0 * PI
            for (k in 0 until n) {
                var sRe = 0.0
                var sIm = 0.0
                for (t in 0 until n) {
                    val ang = sign * k * t / n
                    val c = cos(ang)
                    val s = sin(ang)
                    sRe += re[t] * c - im[t] * s
                    sIm += re[t] * s + im[t] * c
                }
                val scale = if (inverse) 1.0 / n else 1.0
                outRe[k] = (sRe * scale).toFloat()
                outIm[k] = (sIm * scale).toFloat()
            }
            System.arraycopy(outRe, 0, re, 0, n)
            System.arraycopy(outIm, 0, im, 0, n)
        }
    }
}
