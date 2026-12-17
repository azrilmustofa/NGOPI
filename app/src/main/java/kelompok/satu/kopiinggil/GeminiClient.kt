package kelompok.satu.kopiinggil

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.net.HttpURLConnection
import java.net.URL

// Klien LLM Gemini (Google AI) lewat REST API generateContent. Dijalankan di Dispatchers.IO.
object GeminiClient {
    data class Turn(val fromUser: Boolean, val text: String)

    class GeminiException(message: String, val code: Int = 0) : Exception(message) {
        // Server sibuk / kuota per menit: layak dicoba ulang.
        val retryable: Boolean get() = code == 503 || code == 429 || code == 500
    }

    val isConfigured: Boolean get() = BuildConfig.GEMINI_API_KEY.isNotBlank()

    // Model cadangan bila model utama sedang sibuk (HTTP 503/429) atau tidak tersedia (404).
    private const val FALLBACK_MODEL = "gemini-flash-lite-latest"

    suspend fun chat(systemPrompt: String, history: List<Turn>): String {
        val models = listOf(BuildConfig.GEMINI_MODEL, FALLBACK_MODEL).distinct()
        var lastError: Exception? = null
        for (model in models) {
            for (attempt in 0 until 2) {
                try {
                    return request(model, systemPrompt, history)
                } catch (e: GeminiException) {
                    lastError = e
                    if (!e.retryable) break // mis. 404 model tidak tersedia: langsung coba model cadangan
                    delay(1500L * (attempt + 1))
                }
            }
        }
        throw lastError ?: GeminiException("Gemini gagal")
    }

    private suspend fun request(model: String, systemPrompt: String, history: List<Turn>): String = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonObject("system_instruction") {
                putJsonArray("parts") { addJsonObject { put("text", systemPrompt) } }
            }
            putJsonArray("contents") {
                history.forEach { turn ->
                    addJsonObject {
                        put("role", if (turn.fromUser) "user" else "model")
                        putJsonArray("parts") { addJsonObject { put("text", turn.text) } }
                    }
                }
            }
            putJsonObject("generationConfig") {
                put("temperature", 0.7)
            }
        }.toString()

        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 10_000
            readTimeout = 60_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("x-goog-api-key", BuildConfig.GEMINI_API_KEY)
        }
        try {
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw GeminiException("Gemini $model HTTP $code: ${text.take(300)}", code)
            parseReply(text)
        } finally {
            conn.disconnect()
        }
    }

    internal fun parseReply(json: String): String {
        val root = Json.parseToJsonElement(json).jsonObject
        val parts = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
            ?.get("content")?.jsonObject?.get("parts")?.jsonArray.orEmpty()
        val reply = parts.mapNotNull { part ->
            val obj = part.jsonObject
            // Bagian "thought" (proses berpikir model) tidak ditampilkan.
            if (obj["thought"]?.jsonPrimitive?.contentOrNull == "true") null
            else obj["text"]?.jsonPrimitive?.contentOrNull
        }.joinToString("").trim()
        if (reply.isEmpty()) throw GeminiException("Gemini tidak memberi jawaban: ${json.take(300)}")
        return cleanMarkdown(reply)
    }

    // Jawaban ditampilkan di TextView biasa: rapikan format Markdown sederhana.
    internal fun cleanMarkdown(text: String): String = text
        .replace("**", "")
        .replace(Regex("(?m)^\\s*[*-]\\s+"), "• ")
        .replace(Regex("(?m)^#+\\s*"), "")
        .replace(Regex("(?<![*\\w])[*_](\\S[^*_\\n]*?)[*_](?![*\\w])"), "$1") // *miring* / _miring_
        .trim()
}
