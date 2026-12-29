package com.midj.core.audio

import kotlin.random.Random

/**
 * Generador puro de órdenes aleatorios completos para ExoPlayer `DefaultShuffleOrder` (v1.1):
 *  - Al iniciar o activar Shuffle, coloca la canción actual en el índice 0 del orden barajado
 *    para recorrer el 100 % de las canciones sin truncarse tras 2–3 pistas.
 *  - Al regenerar un nuevo ciclo aleatorio al terminar el anterior, evita repetir inmediatamente
 *    la última canción reproducida.
 */
object ShufflePlan {

    /**
     * Construye una permutación completa de `0 until size` donde `result[0] == startIndex`.
     */
    fun buildStartingWith(
        size: Int,
        startIndex: Int,
        random: Random = Random.Default,
    ): IntArray {
        if (size <= 0) return IntArray(0)
        if (size == 1) return intArrayOf(0)
        val clampedStart = startIndex.coerceIn(0, size - 1)
        val rest = IntArray(size - 1)
        var k = 0
        for (i in 0 until size) {
            if (i != clampedStart) rest[k++] = i
        }
        fisherYates(rest, random)
        val out = IntArray(size)
        out[0] = clampedStart
        rest.copyInto(out, destinationOffset = 1)
        return out
    }

    /**
     * Construye un nuevo ciclo aleatorio completo evitando que `result[0] == avoidFirst` cuando `size > 1`.
     */
    fun buildNextCycle(
        size: Int,
        avoidFirst: Int,
        random: Random = Random.Default,
    ): IntArray {
        if (size <= 0) return IntArray(0)
        if (size == 1) return intArrayOf(0)
        val out = IntArray(size) { it }
        fisherYates(out, random)
        if (avoidFirst in 0 until size && out[0] == avoidFirst) {
            val swapWith = 1 + random.nextInt(size - 1)
            val tmp = out[0]
            out[0] = out[swapWith]
            out[swapWith] = tmp
        }
        return out
    }

    private fun fisherYates(arr: IntArray, random: Random) {
        for (i in arr.size - 1 downTo 1) {
            val j = random.nextInt(i + 1)
            val tmp = arr[i]
            arr[i] = arr[j]
            arr[j] = tmp
        }
    }
}
