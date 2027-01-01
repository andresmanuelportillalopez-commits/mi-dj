package com.midj.app.ui.theme

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Extrae el color vibrante dominante de la carátula actual mediante muestreo ligero de Bitmap
 * en `Dispatchers.IO` (sin dependencias pesadas). El resultado se pasa a `AccentColorMath.ensureAmoledContrast`.
 */
object ArtworkAccentExtractor {

    suspend fun extractVibrantArgb(context: Context, uri: Uri): Int? = withContext(Dispatchers.IO) {
        runCatching {
            val opts = BitmapFactory.Options().apply { inSampleSize = 8 }
            val bmp = context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, opts)
            } ?: return@runCatching null

            try {
                val w = bmp.width.coerceAtLeast(1)
                val h = bmp.height.coerceAtLeast(1)
                val stepX = (w / 16).coerceAtLeast(1)
                val stepY = (h / 16).coerceAtLeast(1)

                // Agrupa muestras por cubeta de matiz (18 cubetas de 20°) ponderadas por saturación
                // para evitar que un fondo negro/blanco apague el color vibrante real de la portada.
                val bucketWeight = LongArray(18)
                val bucketR = LongArray(18)
                val bucketG = LongArray(18)
                val bucketB = LongArray(18)

                var totalR = 0L
                var totalG = 0L
                var totalB = 0L
                var totalW = 0L

                var y = 0
                while (y < h) {
                    var x = 0
                    while (x < w) {
                        val px = bmp.getPixel(x, y)
                        val r = (px shr 16) and 0xFF
                        val g = (px shr 8) and 0xFF
                        val b = px and 0xFF
                        val maxC = maxOf(r, g, b)
                        val minC = minOf(r, g, b)
                        val sat = maxC - minC

                        totalR += r
                        totalG += g
                        totalB += b
                        totalW += 1

                        if (sat >= 24 && maxC >= 32) {
                            val hsl = com.midj.core.theme.AccentColorMath.rgbToHsl(px)
                            val bucket = ((hsl[0] / 20f).toInt()).coerceIn(0, 17)
                            val wgt = (1L + (sat * sat) / 64L)
                            bucketWeight[bucket] += wgt
                            bucketR[bucket] += r * wgt
                            bucketG[bucket] += g * wgt
                            bucketB[bucket] += b * wgt
                        }
                        x += stepX
                    }
                    y += stepY
                }

                var bestBucket = -1
                var bestW = 0L
                for (i in 0 until 18) {
                    if (bucketWeight[i] > bestW) {
                        bestW = bucketWeight[i]
                        bestBucket = i
                    }
                }

                if (bestBucket >= 0 && bestW > 0L) {
                    val r = (bucketR[bestBucket] / bestW).toInt().coerceIn(0, 255)
                    val g = (bucketG[bestBucket] / bestW).toInt().coerceIn(0, 255)
                    val b = (bucketB[bestBucket] / bestW).toInt().coerceIn(0, 255)
                    (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                } else if (totalW > 0L) {
                    val r = (totalR / totalW).toInt().coerceIn(0, 255)
                    val g = (totalG / totalW).toInt().coerceIn(0, 255)
                    val b = (totalB / totalW).toInt().coerceIn(0, 255)
                    (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                } else {
                    null
                }
            } finally {
                bmp.recycle()
            }
        }.getOrNull()
    }
}
