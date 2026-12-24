package py.german.rokid.phone

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URL
import java.net.URI
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.net.ssl.HttpsURLConnection

class GatewayClient(private val endpoint: String, private val token: String) {
    class GatewayError(val code: String) : Exception(code)
    data class Answer(val question: String, val answer: String)

    init {
        val u = URI(endpoint)
        require(u.scheme == "https" && u.host == "rokid.canfix.com.py" &&
            u.rawUserInfo == null && u.rawQuery == null && u.rawFragment == null &&
            (u.rawPath.isNullOrEmpty() || u.rawPath == "/") && (u.port == -1 || u.port == 443))
        require(token.length in 32..128 && token.all { it.isLetterOrDigit() || it == '-' || it == '_' })
    }

    private fun request(path: String, data: JSONObject? = null): JSONObject {
        val connection = URL(endpoint.trimEnd('/') + path).openConnection() as HttpsURLConnection
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 12_000
        connection.readTimeout = 135_000
        connection.setRequestProperty("Authorization", "Bearer " + token)
        connection.setRequestProperty("Accept", "application/json")
        try {
            if (data != null) {
                val bytes = data.toString().toByteArray(Charsets.UTF_8)
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val output = ByteArrayOutputStream()
            stream?.use {
                val buffer = ByteArray(4096)
                while (true) {
                    val n = it.read(buffer)
                    if (n < 0) break
                    if (output.size() + n > 100_000) throw GatewayError("invalid_response")
                    output.write(buffer, 0, n)
                }
            }
            val result = try { JSONObject(output.toString("UTF-8")) } catch (_: Exception) { throw GatewayError("http_" + status) }
            if (status !in 200..299) throw GatewayError(result.optString("error", "http_" + status))
            return result
        } finally {
            connection.disconnect()
        }
    }

    fun ready() = request("/v1/status").optBoolean("ready", false)
    fun ask(history: JSONArray, text: String?, pcm: ByteArray?): Answer {
        val payload = JSONObject().put("history", history)
        if (text != null) payload.put("text", text)
        else if (pcm != null) payload.put("audio", Base64.encodeToString(wav(pcm), Base64.NO_WRAP))
        else throw GatewayError("invalid_request")
        val result = request("/v1/ask", payload)
        val question = result.optString("question")
        val answer = result.optString("answer")
        if (question.isBlank() || answer.isBlank()) throw GatewayError("invalid_response")
        return Answer(question, answer)
    }

    companion object {
        const val MAX_PCM = 640_000
        fun wav(samples: ByteArray): ByteArray {
            val n = samples.size - samples.size % 2
            require(n in 3200..MAX_PCM)
            val buffer = ByteBuffer.allocate(44 + n).order(ByteOrder.LITTLE_ENDIAN)
            fun string(s: String) { buffer.put(s.toByteArray(Charsets.US_ASCII)) }
            string("RIFF"); buffer.putInt(36 + n); string("WAVE")
            string("fmt "); buffer.putInt(16); buffer.putShort(1); buffer.putShort(1)
            buffer.putInt(16000); buffer.putInt(32000); buffer.putShort(2); buffer.putShort(16)
            string("data"); buffer.putInt(n); buffer.put(samples, 0, n)
            return buffer.array()
        }
    }
}
