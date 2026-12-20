package com.brightbulk.app.network

import android.util.Log
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/** Result of one official-API call. [transient] failures may be retried. */
sealed class ApiResult {
    data class Success(val detail: String = "", val messageId: String = "") : ApiResult()
    data class Failure(
        val message: String,
        val httpCode: Int = -1,
        val retryAfterSeconds: Long? = null,
        val transient: Boolean = false
    ) : ApiResult()
}

/** Minimal JSON string escaping/building (no extra dependencies). */
object Json {
    fun esc(s: String): String = buildString {
        for (ch in s) when (ch) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (ch < ' ') append("\\u%04x".format(ch.code)) else append(ch)
        }
    }

    fun str(s: String): String = "\"${esc(s)}\""

    /** Extracts a simple string field from a JSON object; null if absent. */
    fun stringField(json: String, field: String): String? =
        Regex(""""${Regex.escape(field)}"\s*:\s*"((?:[^"\\]|\\.)*)"""")
            .find(json)?.groupValues?.get(1)
            ?.replace("\\\"", "\"")?.replace("\\/", "/")?.replace("\\\\", "\\")

    fun longField(json: String, field: String): Long? =
        Regex(""""${Regex.escape(field)}"\s*:\s*(-?\d+)""")
            .find(json)?.groupValues?.get(1)?.toLongOrNull()
}

/** Small HTTPS client. Cleartext is disabled app-wide; tokens are never logged. */
object Http {
    private const val TAG = "BrightBulkHttp"
    private const val TIMEOUT_MS = 20_000

    data class Response(val code: Int, val body: String, val retryAfterSeconds: Long?)

    fun get(url: String, headers: Map<String, String> = emptyMap()): Response =
        request("GET", url, null, null, headers)

    fun postJson(url: String, json: String, headers: Map<String, String> = emptyMap()): Response =
        request("POST", url, json, "application/json; charset=UTF-8", headers)

    fun postForm(url: String, fields: Map<String, String>): Response {
        val body = fields.entries.joinToString("&") { (k, v) ->
            URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(v, "UTF-8")
        }
        return request("POST", url, body, "application/x-www-form-urlencoded; charset=UTF-8", emptyMap())
    }

    private fun request(
        method: String, url: String, body: String?,
        contentType: String?, headers: Map<String, String>
    ): Response {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                if (contentType != null) setRequestProperty("Content-Type", contentType)
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
                if (body != null) {
                    doOutput = true
                    outputStream.use { it.write(body.toByteArray(StandardCharsets.UTF_8)) }
                }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.let { BufferedReader(InputStreamReader(it, StandardCharsets.UTF_8)).readText() } ?: ""
            val retryAfter = conn.getHeaderField("Retry-After")?.toLongOrNull()
            Log.d(TAG, "$method ${URL(url).host} -> HTTP $code")
            return Response(code, text, retryAfter)
        } finally {
            conn?.disconnect()
        }
    }
}
