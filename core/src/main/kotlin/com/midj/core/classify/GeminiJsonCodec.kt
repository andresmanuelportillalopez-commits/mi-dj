package com.midj.core.classify

import com.midj.core.Taxonomy
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.math.ceil

@Serializable
data class AiTrackPrompt(
    val trackId: Long,
    val title: String,
    val artist: String,
    val album: String? = null,
    val year: Int? = null,
    val tagGenres: List<String> = emptyList(),
    val candidateGenres: List<String> = emptyList(),
    val confirmedGenres: List<String> = emptyList(),
    val confirmedCountry: String? = null,
    val missingGenre: Boolean,
    val missingCountry: Boolean,
)

@Serializable
data class AiTrackPrediction(
    val trackId: Long,
    val genres: List<String> = emptyList(),
    val subgenres: List<String> = emptyList(),
    val country: String? = null,
    val language: String? = null,
    val confidence: Float = 0f,
)

@Serializable
private data class AiResponseEnvelope(val items: List<AiTrackPrediction> = emptyList())

sealed class AiBatchResult {
    data class Success(val predictions: List<AiTrackPrediction>) : AiBatchResult()
    data class RateLimited(val retryAfterSeconds: Long?, val message: String) : AiBatchResult()
    data class Error(val message: String) : AiBatchResult()
}

interface AiClassifierClient {
    suspend fun classifyBatch(batch: List<AiTrackPrompt>): AiBatchResult
}

/**
 * Construcción del cuerpo JSON para Gemini REST (`generateContent` con `responseSchema`)
 * y parseo de respuestas y errores 429 (`Retry-After` / `RetryInfo`).
 */
object GeminiJsonCodec {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }

    private val taxonomySummary: String by lazy {
        Taxonomy.genres.joinToString("\n") { g ->
            val subs = if (g.subgenres.isEmpty()) "" else " -> subgéneros: " + g.subgenres.joinToString(", ") { it.id }
            "- ${g.id} (${g.name})$subs"
        }
    }

    fun buildRequestBody(batch: List<AiTrackPrompt>): String {
        val itemsJson = json.encodeToString(batch)
        val instruction = """
            Clasifica canciones difíciles para un reproductor musical exacto.
            REGLAS ESTRICTAS:
            1. Usa SOLO identificadores de género y subgénero de esta taxonomía cerrada:
            $taxonomySummary
            2. Género y subgénero son POR CANCIÓN (no pongas todos los géneros del artista; si una canción es fusión real, pon los géneros de ESA canción).
            3. País (código ISO-2 en mayúsculas, ej. PE, CO, MX, PR, US) corresponde al artista principal.
            4. Idioma: código corto (es, en, pt, fr, it, qu, ko, ja, de, instrumental).
            5. Si NO estás seguro de un campo, devuélvelo vacío o null y baja confidence (< 0.7). NUNCA inventes.
            6. Responde SOLO JSON con la forma {"items":[...]}.
        """.trimIndent()

        val schema = buildJsonObject {
            put("type", "OBJECT")
            put("properties", buildJsonObject {
                put("items", buildJsonObject {
                    put("type", "ARRAY")
                    put("items", buildJsonObject {
                        put("type", "OBJECT")
                        put("properties", buildJsonObject {
                            put("trackId", buildJsonObject { put("type", "INTEGER") })
                            put("genres", buildJsonObject {
                                put("type", "ARRAY")
                                put("items", buildJsonObject { put("type", "STRING") })
                            })
                            put("subgenres", buildJsonObject {
                                put("type", "ARRAY")
                                put("items", buildJsonObject { put("type", "STRING") })
                            })
                            put("country", buildJsonObject { put("type", "STRING"); put("nullable", true) })
                            put("language", buildJsonObject { put("type", "STRING"); put("nullable", true) })
                            put("confidence", buildJsonObject { put("type", "NUMBER") })
                        })
                        put("required", JsonArray(listOf("trackId", "genres", "subgenres", "confidence").map { JsonPrimitive(it) }))
                    })
                })
            })
            put("required", JsonArray(listOf(JsonPrimitive("items"))))
        }

        val root = buildJsonObject {
            put("systemInstruction", buildJsonObject {
                put("parts", buildJsonArray { add(buildJsonObject { put("text", instruction) }) })
            })
            put("contents", buildJsonArray {
                add(buildJsonObject {
                    put("role", "user")
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("text", "Canciones a clasificar:\n$itemsJson") })
                    })
                })
            })
            put("generationConfig", buildJsonObject {
                put("temperature", 0.1)
                put("responseMimeType", "application/json")
                put("responseSchema", schema)
            })
        }
        return root.toString()
    }

    /** Extrae las predicciones del JSON completo que devuelve Gemini REST. */
    fun parseGenerateContentResponse(rawBody: String): List<AiTrackPrediction> {
        val root = json.parseToJsonElement(rawBody).jsonObject
        val text = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
            ?.get("content")?.jsonObject
            ?.get("parts")?.jsonArray?.firstOrNull()?.jsonObject
            ?.get("text")?.jsonPrimitive?.content
            ?: throw IllegalArgumentException("Respuesta de Gemini sin texto")
        val cleaned = text.trim()
            .removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        return json.decodeFromString<AiResponseEnvelope>(cleaned).items
    }

    /**
     * Extrae los segundos de espera desde la cabecera HTTP `Retry-After` o desde el cuerpo JSON
     * de error de Google (`details[].retryDelay`, p. ej. "37s" o "12.4s").
     */
    fun parseRetryAfterSeconds(retryAfterHeader: String?, errorBody: String?): Long? {
        retryAfterHeader?.trim()?.toLongOrNull()?.let { if (it > 0) return it }
        if (errorBody.isNullOrBlank()) return null
        return runCatching {
            val root = json.parseToJsonElement(errorBody).jsonObject
            val details = root["error"]?.jsonObject?.get("details")?.jsonArray ?: return null
            for (d in details) {
                val obj = d as? JsonObject ?: continue
                val delay = obj["retryDelay"]?.jsonPrimitive?.content ?: continue
                val secs = delay.removeSuffix("s").toDoubleOrNull()
                if (secs != null && secs > 0) return ceil(secs).toLong()
            }
            null
        }.getOrNull()
    }
}
