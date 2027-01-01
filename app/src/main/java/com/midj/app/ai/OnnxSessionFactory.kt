package com.midj.app.ai

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File

/**
 * Sesión ONNX Runtime administrada con información exacta del Execution Provider activo
 * y del motivo de fallback (si NNAPI no soportó algún operador del modelo).
 */
class ManagedOnnxSession(
    val session: OrtSession,
    private val options: OrtSession.SessionOptions,
    val activeProvider: String,
    val fallbackReason: String? = null,
) : AutoCloseable {
    override fun close() {
        runCatching { session.close() }
        runCatching { options.close() }
    }
}

/**
 * Fábrica unificada de sesiones ONNX Runtime Android (Pulsar v1.6.2):
 *  - Carga el modelo SIEMPRE por ruta de archivo (`modelFile.absolutePath`, memoria nativa C++,
 *    0 MB en heap JVM).
 *  - Fija `OptLevel.ALL_OPT` y `4` hilos (`intraOpNumThreads = 4`) para maximizar rendimiento en
 *    núcleos grandes (ARM64) sin frenarse en núcleos de eficiencia.
 *  - Intenta habilitar aceleración `NNAPI` + `XNNPACK (4h)`. Si `createSession` falla con NNAPI
 *    en un modelo específico, hace fallback automático y silencioso a `XNNPACK + CPU (4h)`
 *    registrando el motivo exacto del fallback.
 */
object OnnxSessionFactory {

    const val DEFAULT_INTRA_OP_THREADS = 4

    fun create(
        env: OrtEnvironment,
        modelFile: File,
        threads: Int = DEFAULT_INTRA_OP_THREADS,
    ): ManagedOnnxSession {
        val safeThreads = threads.coerceIn(1, 4)
        var nnapiFallbackReason: String? = null

        // Intento 1: NNAPI + XNNPACK (4 hilos)
        val hwOpts = OrtSession.SessionOptions()
        try {
            configureBase(hwOpts, safeThreads)
            var nnapiAdded = false
            var xnnpackAdded = false

            runCatching {
                hwOpts.addNnapi()
                nnapiAdded = true
            }.onFailure { err ->
                nnapiFallbackReason = summarizeError("addNnapi", err)
            }

            runCatching {
                hwOpts.addXnnpack(mapOf("intra_op_num_threads" to safeThreads.toString()))
                xnnpackAdded = true
            }

            val session = env.createSession(modelFile.absolutePath, hwOpts)
            val provider = when {
                nnapiAdded && xnnpackAdded -> "NNAPI + XNNPACK (${safeThreads}h)"
                nnapiAdded -> "NNAPI + CPU (${safeThreads}h)"
                xnnpackAdded -> "XNNPACK + CPU (${safeThreads}h)"
                else -> "CPU (${safeThreads}h)"
            }
            return ManagedOnnxSession(
                session = session,
                options = hwOpts,
                activeProvider = provider,
                fallbackReason = nnapiFallbackReason,
            )
        } catch (err: Throwable) {
            runCatching { hwOpts.close() }
            nnapiFallbackReason = summarizeError("NNAPI createSession", err)
        }

        // Intento 2 (Fallback automático): XNNPACK + CPU (4 hilos) sin NNAPI
        val xnnOpts = OrtSession.SessionOptions()
        try {
            configureBase(xnnOpts, safeThreads)
            var xnnpackAdded = false
            runCatching {
                xnnOpts.addXnnpack(mapOf("intra_op_num_threads" to safeThreads.toString()))
                xnnpackAdded = true
            }
            val session = env.createSession(modelFile.absolutePath, xnnOpts)
            val provider = if (xnnpackAdded) "XNNPACK + CPU (${safeThreads}h)" else "CPU (${safeThreads}h)"
            return ManagedOnnxSession(
                session = session,
                options = xnnOpts,
                activeProvider = provider,
                fallbackReason = nnapiFallbackReason,
            )
        } catch (xnnErr: Throwable) {
            runCatching { xnnOpts.close() }
            val combinedFallback = listOfNotNull(
                nnapiFallbackReason,
                summarizeError("XNNPACK createSession", xnnErr),
            ).joinToString(" | ")

            // Intento 3 (Respaldo final seguro): CPU puro (4 hilos)
            val cpuOpts = OrtSession.SessionOptions()
            try {
                configureBase(cpuOpts, safeThreads)
                val session = env.createSession(modelFile.absolutePath, cpuOpts)
                return ManagedOnnxSession(
                    session = session,
                    options = cpuOpts,
                    activeProvider = "CPU (${safeThreads}h)",
                    fallbackReason = combinedFallback,
                )
            } catch (cpuErr: Throwable) {
                runCatching { cpuOpts.close() }
                throw cpuErr
            }
        }
    }

    private fun configureBase(opts: OrtSession.SessionOptions, threads: Int) {
        opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        opts.setIntraOpNumThreads(threads)
        opts.setInterOpNumThreads(1)
        opts.setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
    }

    private fun summarizeError(stage: String, err: Throwable): String {
        val msg = err.message?.replace('\n', ' ')?.trim()?.take(180).orEmpty()
        return if (msg.isNotEmpty()) "$stage → ${err.javaClass.simpleName}: $msg"
        else "$stage → ${err.javaClass.simpleName}"
    }
}
