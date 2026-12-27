package com.midj.core

import java.text.Normalizer

/** Normalización de texto para comparar nombres y etiquetas (sin acentos, minúsculas, espacios simples). */
object TextNorm {
    private val marks = "\\p{InCombiningDiacriticalMarks}+".toRegex()
    private val spaces = "\\s+".toRegex()

    fun normalize(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD)
            .replace(marks, "")
            .lowercase()
            .replace(spaces, " ")
            .trim()
}
