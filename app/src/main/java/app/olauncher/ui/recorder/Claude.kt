package app.olauncher.ui.recorder

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Anthropic's Claude API (https://console.anthropic.com), for "Claude" in the menu of a selected
 * text. Plain HTTP like [Gemini] and [Groq]. Everything here does network I/O.
 */
object Claude {

    private const val URL_MESSAGES = "https://api.anthropic.com/v1/messages"
    const val MODEL = "claude-opus-5-5"

    /** The answer as text, or a [Groq.GroqException] with Anthropic's own message. */
    private fun read(conn: HttpURLConnection): String {
        try {
            val code = conn.responseCode
            if (code in 200..299) return conn.inputStream.bufferedReader().use { it.readText() }
            val body = try {
                conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
            } catch (e: Exception) {
                ""
            }
            val message = try {
                JSONObject(body).getJSONObject("error").getString("message")
            } catch (e: Exception) {
                body.take(300).ifBlank { "HTTP $code" }
            }
            // 429: limit reached; 529: overloaded. Both pass after a short wait.
            val wait = conn.getHeaderField("retry-after")?.toDoubleOrNull()?.let { Math.ceil(it).toLong() }
                ?: if (code == 429 || code == 529) 5 else 0
            throw Groq.GroqException(message, if (code == 529) 429 else code, wait)
        } finally {
            conn.disconnect()
        }
    }

    private fun send(key: String, body: JSONObject, beta: String?): String {
        val bytes = body.toString().toByteArray()
        val conn = (URL(URL_MESSAGES).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 30_000
            readTimeout = 300_000
            doOutput = true
            setRequestProperty("x-api-key", key)
            setRequestProperty("anthropic-version", "2023-06-01")
            if (beta != null) setRequestProperty("anthropic-beta", beta)
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json")
            setFixedLengthStreamingMode(bytes.size)
        }
        conn.outputStream.use { it.write(bytes) }
        return read(conn)
    }

    /** One answer: [system] says what to do, [user] is the text to work on. */
    fun ask(
        key: String, system: String, user: String,
        onWait: (Long) -> Unit = {}, cancelled: () -> Boolean = { false },
    ): String = Groq.retrying(onWait, cancelled) {
        val body = JSONObject()
            .put("model", MODEL)
            .put("max_tokens", 16000)
            .put("system", system)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", user)))
            // A short rewrite: little thinking, a quick answer
            .put("output_config", JSONObject().put("effort", "low"))
        // When the model declines, another one answers instead of nothing
        val withFallback = JSONObject(body.toString()).put("fallbacks", "default")
        val raw = try {
            send(key, withFallback, "server-side-fallback-2026-07-01")
        } catch (e: Groq.GroqException) {
            // The fallback isn't accepted for this key: the plain request
            if (e.code != 400 || e.message?.contains("fallback", ignoreCase = true) != true) throw e
            send(key, body, null)
        }
        val json = JSONObject(raw)
        if (json.optString("stop_reason") == "refusal") {
            val why = json.optJSONObject("stop_details")?.optString("explanation").orEmpty()
            throw Groq.GroqException(why.ifEmpty { "Claude declined to answer" })
        }
        val content = json.optJSONArray("content") ?: JSONArray()
        (0 until content.length()).map { content.getJSONObject(it) }
            .filter { it.optString("type") == "text" }
            .joinToString("") { it.optString("text") }
            .trim()
            .ifEmpty { throw Groq.GroqException("no answer") }
    }
}
