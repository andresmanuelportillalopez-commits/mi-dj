package com.midj.app.classify

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Registro de diagnóstico en archivo plano (sin inflar la base de datos SQLite).
 * Guarda los últimos 800 eventos de la última corrida (encabezado, etapas, consultas HTTP y resumen).
 */
class AnalysisRunLog(context: Context) {

    private val file = File(context.filesDir, "last_classify_log.txt")
    private val lock = Any()
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    private val _lines = MutableStateFlow(loadInitial())
    val lines: StateFlow<List<String>> = _lines

    private fun loadInitial(): List<String> = runCatching {
        if (file.exists()) file.readLines(Charsets.UTF_8).takeLast(MAX_LINES) else emptyList()
    }.getOrDefault(emptyList())

    fun startNewRun(header: String) = synchronized(lock) {
        val stamp = timeFmt.format(Date())
        val initial = listOf("[$stamp] === $header ===")
        _lines.value = initial
        persist(initial)
    }

    fun append(event: String) = synchronized(lock) {
        val stamp = timeFmt.format(Date())
        val next = (_lines.value + "[$stamp] $event").takeLast(MAX_LINES)
        _lines.value = next
        persist(next)
    }

    fun appendRaw(line: String) = synchronized(lock) {
        val next = (_lines.value + line).takeLast(MAX_LINES)
        _lines.value = next
        persist(next)
    }

    fun clear() = synchronized(lock) {
        _lines.value = emptyList()
        runCatching { if (file.exists()) file.delete() }
    }

    fun fullText(): String = _lines.value.joinToString("\n")

    private fun persist(items: List<String>) {
        runCatching { file.writeText(items.joinToString("\n"), Charsets.UTF_8) }
    }

    companion object {
        private const val MAX_LINES = 800
    }
}
