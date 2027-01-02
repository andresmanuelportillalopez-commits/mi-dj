package com.midj.app.ai

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.providers.NNAPIFlags
import com.midj.app.data.OnnxAcceleratorMode
import java.io.File
import java.util.EnumSet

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
 * Fábrica unificada de sesiones ONNX Runtime Android (Pulsar v1.6.3):
 *  - Carga el modelo SIEMPRE por ruta de archivo (`modelFile.absolutePath`, memoria nativa C++,
 *    0 MB en heap JVM).
 *  - Fija `OptLevel.ALL_OPT`, `ExecutionMode.SEQUENTIAL`, `interOpNumThreads = 1` y
 *    `intraOpNumThreads = 4` para maximizar rendimiento en núcleos ARM64 grandes.
 *  - Respeta la preferencia del usuario:
 *      • [OnnxAcceleratorMode.XNNPACK_PURE] (por defecto, recomendado Android 15+): XNNPACK puro (4h)
 *        sin invocar NNAPI (obsoleta desde Android 15).
 *      • [OnnxAcceleratorMode.NNAPI_FP16_EXPERIMENTAL]: intenta `NNAPIFlags.USE_FP16` + XNNPACK (4h)
 *        con respaldo silencioso automático a `XNNPACK puro (4h)` y luego `CPU (4h)`.
 */
object OnnxSessionFactory {

    const val DEFAULT_INTRA_OP_THREADS = 4

    fun create(
        env: OrtEnvironment,
        modelFile: File,
        accelerator: OnnxAcceleratorMode = OnnxAcceleratorMode.XNNPACK_PURE,
        threads: Int = DEFAULT_INTRA_OP_THREADS,
    ): ManagedOnnxSession {
        val safeThreads = threads.coerceIn(1, 4)
        var nnapiFallbackReason: String? = null

        // Solo intentar NNAPI FP16 si el usuario eligió explícitamente el modo experimental
        if (accelerator == OnnxAcceleratorMode.NNAPI_FP16_EXPERIMENTAL) {
            val hwOpts = OrtSession.SessionOptions()
            try {
                configureBase(hwOpts, safeThreads)
                var nnapiAdded = false
                var xnnpackAdded = false

                runCatching {
                    hwOpts.addNnapi(EnumSet.of(NNAPIFlags.USE_FP16))
                    nnapiAdded = true
                }.onFailure { err ->
                    nnapiFallbackReason = summarizeError("addNnapi(USE_FP16)", err)
                }

                runCatching {
                    hwOpts.addXnnpack(mapOf("intra_op_num_threads" to safeThreads.toString()))
                    xnnpackAdded = true
                }

                val session = env.createSession(modelFile.absolutePath, hwOpts)
                val provider = when {
                    nnapiAdded && xnnpackAdded -> "NNAPI FP16 + XNNPACK (${safeThreads}h)"
                    nnapiAdded -> "NNAPI FP16 + CPU (${safeThreads}h)"
                    xnnpackAdded -> "XNNPACK puro (${safeThreads}h)"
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
                nnapiFallbackReason = summarizeError("NNAPI FP16 createSession", err)
            }
        }

        // Modo recomendado Android 15+ (y respaldo automático si falla NNAPI): XNNPACK puro (4 hilos)
        val xnnOpts = OrtSession.SessionOptions()
        try {
            configureBase(xnnOpts, safeThreads)
            var xnnpackAdded = false
            runCatching {
                xnnOpts.addXnnpack(mapOf("intra_op_num_threads" to safeThreads.toString()))
                xnnpackAdded = true
            }
            val session = env.createSession(modelFile.absolutePath, xnnOpts)
            val provider = if (xnnpackAdded) "XNNPACK puro (${safeThreads}h)" else "CPU (${safeThreads}h)"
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

            // Respaldo final seguro: CPU puro (4 hilos)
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
        opts.setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
        opts.setInterOpNumThreads(1)
        opts.setIntraOpNumThreads(threads)
    }

    private fun summarizeError(stage: String, err: Throwable): String {
        val msg = err.message?.replace('\n', ' ')?.trim()?.take(180).orEmpty()
        return if (msg.isNotEmpty()) "$stage → ${err.javaClass.simpleName}: $msg"
        else "$stage → ${err.javaClass.simpleName}"
    }
}
