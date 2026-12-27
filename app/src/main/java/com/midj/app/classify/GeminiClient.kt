package com.midj.app.classify

import com.midj.core.classify.AiBatchResult
import com.midj.core.classify.AiClassifierClient
import com.midj.core.classify.AiTrackPrompt
import com.midj.core.classify.GeminiJsonCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * Cliente REST de Gemini (sin SDK externo ni Firebase).
 * Envía la clave únicamente en la cabecera `x-goog-api-key` y nunca la escribe en registros.
 * Maneja HTTP 429 extrayendo `Retry-After` / `RetryInfo`.
 */
class GeminiClient(
    private val apiKey: String,
    private val model: String,
) : AiClassifierClient {

    private val client = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val jsonType = "application/json; charset=utf-8".toMediaType()

    override suspend fun classifyBatch(batch: List<AiTrackPrompt>): AiBatchResult = withContext(Dispatchers.IO) {
        if (batch.isEmpty()) return@withContext AiBatchResult.Success(emptyList())
        val safeModel = model.trim().removePrefix("models/")
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$safeModel:generateContent"
        val payload = GeminiJsonCodec.buildRequestBody(batch)

        repeat(2) { attempt ->
            val req = Request.Builder()
                .url(url)
                .header("x-goog-api-key", apiKey)
                .header("Content-Type", "application/json")
                .post(payload.toRequestBody(jsonType))
                .build()

            val outcome = runCatching {
                client.newCall(req).execute().use { resp ->
                    val body = resp.body?.string()
                    when (resp.code) {
                        in 200..299 -> {
                            if (body.isNullOrBlank()) AiBatchResult.Error("Respuesta vacía de Gemini")
                            else runCatching {
                                AiBatchResult.Success(GeminiJsonCodec.parseGenerateContentResponse(body))
                            }.getOrElse {
                                AiBatchResult.Error("JSON de Gemini no válido: ${it.message ?: "error de formato"}")
                            }
                        }
                        429 -> {
                            val retry = GeminiJsonCodec.parseRetryAfterSeconds(resp.header("Retry-After"), body)
                            AiBatchResult.RateLimited(
                                retryAfterSeconds = retry,
                                message = "Límite de Gemini (429). Reintento en ${retry ?: 30} s.",
                            )
                        }
                        400 -> AiBatchResult.Error("Petición rechazada por Gemini (400). Revisa el nombre del modelo «$safeModel».")
                        401, 403 -> AiBatchResult.Error("Clave API de Gemini rechazada (${resp.code}). Revísala en Ajustes.")
                        404 -> AiBatchResult.Error("Modelo «$safeModel» no encontrado (404). Revísalo en Ajustes.")
                        500, 502, 503, 504 -> null // reintentar una vez
                        else -> AiBatchResult.Error("Error HTTP ${resp.code} de Gemini.")
                    }
                }
            }.getOrElse { e ->
                AiBatchResult.Error("Error de red con Gemini: ${e.message ?: e.javaClass.simpleName}")
            }

            if (outcome != null) return@withContext outcome
            if (attempt == 0) delay(3000L)
        }
        AiBatchResult.Error("Gemini no disponible temporalmente (5xx).")
    }
}
