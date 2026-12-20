package com.brightbulk.app.network

import android.util.Log

/**
 * Telegram Bot API client (official API only).
 * The bot can only message users who started a chat with it or groups it
 * belongs to — that is Telegram's own consent model and is respected here.
 */
class TelegramApi(private val botToken: String) {

    fun testConnection(): ApiResult {
        if (botToken.isBlank()) return ApiResult.Failure("Bot Token غير موجود")
        return call("getMe", emptyMap()) { body ->
            val username = Json.stringField(body, "username")
            ApiResult.Success(if (username != null) "متصل بالبوت @$username" else "متصل")
        }
    }

    fun sendMessage(chatId: String, text: String): ApiResult {
        if (botToken.isBlank()) return ApiResult.Failure("Bot Token غير موجود")
        if (chatId.isBlank()) return ApiResult.Failure("Chat ID غير موجود")
        return call("sendMessage", mapOf("chat_id" to chatId, "text" to text)) { body ->
            ApiResult.Success("تم الإرسال", Json.longField(body, "message_id")?.toString() ?: "")
        }
    }

    private fun call(
        method: String,
        fields: Map<String, String>,
        onOk: (String) -> ApiResult
    ): ApiResult {
        return try {
            val response = Http.postForm("https://api.telegram.org/bot$botToken/$method", fields)
            val ok = response.body.contains("\"ok\":true")
            when {
                response.code in 200..299 && ok -> onOk(response.body)
                response.code == 429 -> ApiResult.Failure(
                    "تجاوز حد الإرسال في Telegram (429)",
                    httpCode = 429,
                    retryAfterSeconds = Json.longField(response.body, "retry_after")
                        ?: response.retryAfterSeconds,
                    transient = true
                )
                else -> ApiResult.Failure(
                    Json.stringField(response.body, "description")
                        ?: "Telegram HTTP ${response.code}",
                    httpCode = response.code,
                    transient = response.code >= 500
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Telegram call failed: ${e.javaClass.simpleName}")
            ApiResult.Failure("خطأ اتصال: ${e.message ?: "غير معروف"}", transient = true)
        }
    }

    private companion object { const val TAG = "TelegramApi" }
}
