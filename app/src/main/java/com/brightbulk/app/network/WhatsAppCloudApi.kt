package com.brightbulk.app.network

import android.util.Log

/**
 * WhatsApp Business Platform (Cloud API) client — the official Meta API.
 *
 * Messaging rules enforced by Meta and reflected in the UI:
 *  - Marketing/first-contact messages must use a pre-approved template.
 *  - Free-form text is only allowed inside the 24-hour customer-service
 *    window after the customer messages the business.
 *  - Recipients must have opted in; quality rating and tier limits apply.
 */
class WhatsAppCloudApi(
    private val phoneNumberId: String,
    private val accessToken: String,
    private val graphVersion: String = "v21.0"
) {
    private val base = "https://graph.facebook.com/$graphVersion"
    private val authHeaders get() = mapOf("Authorization" to "Bearer $accessToken")

    fun testConnection(): ApiResult {
        configError()?.let { return it }
        return try {
            val response = Http.get(
                "$base/$phoneNumberId?fields=id,display_phone_number,verified_name",
                authHeaders
            )
            if (response.code in 200..299) {
                val number = Json.stringField(response.body, "display_phone_number")
                val name = Json.stringField(response.body, "verified_name")
                ApiResult.Success(
                    listOfNotNull(name, number).joinToString(" • ").ifBlank { "متصل بـ Meta" }
                )
            } else {
                failure(response)
            }
        } catch (e: Exception) {
            networkFailure(e)
        }
    }

    /** Free-form text; only valid inside the 24h customer-service window. */
    fun sendText(toPhone: String, text: String): ApiResult {
        configError()?.let { return it }
        val json = """{"messaging_product":"whatsapp","recipient_type":"individual","to":${Json.str(toPhone)},"type":"text","text":{"preview_url":false,"body":${Json.str(text)}}}"""
        return send(json)
    }

    /**
     * Approved template message. [bodyParams] fill {{1}}, {{2}}, ... in the
     * template body (e.g. the customer name).
     */
    fun sendTemplate(
        toPhone: String,
        templateName: String,
        languageCode: String,
        bodyParams: List<String>
    ): ApiResult {
        configError()?.let { return it }
        if (templateName.isBlank()) return ApiResult.Failure("اسم قالب WhatsApp غير موجود")
        val params = bodyParams.joinToString(",") {
            """{"type":"text","text":${Json.str(it)}}"""
        }
        val components = if (bodyParams.isEmpty()) "" else
            ""","components":[{"type":"body","parameters":[$params]}]"""
        val json = """{"messaging_product":"whatsapp","recipient_type":"individual","to":${Json.str(toPhone)},"type":"template","template":{"name":${Json.str(templateName)},"language":{"code":${Json.str(languageCode)}}$components}}"""
        return send(json)
    }

    private fun send(json: String): ApiResult = try {
        val response = Http.postJson("$base/$phoneNumberId/messages", json, authHeaders)
        if (response.code in 200..299) {
            ApiResult.Success("تم الإرسال", Json.stringField(response.body, "id") ?: "")
        } else {
            failure(response)
        }
    } catch (e: Exception) {
        networkFailure(e)
    }

    private fun failure(response: Http.Response): ApiResult {
        val message = Json.stringField(response.body, "message")
            ?: "Meta HTTP ${response.code}"
        val code = Json.longField(response.body, "code")
        return ApiResult.Failure(
            message = if (code != null) "$message (code $code)" else message,
            httpCode = response.code,
            retryAfterSeconds = response.retryAfterSeconds,
            // 429 / 5xx and Meta throttling codes are worth retrying later.
            transient = response.code == 429 || response.code >= 500 ||
                code in setOf(130429L, 131056L, 80007L)
        )
    }

    private fun networkFailure(e: Exception): ApiResult {
        Log.w(TAG, "WhatsApp call failed: ${e.javaClass.simpleName}")
        return ApiResult.Failure("خطأ اتصال: ${e.message ?: "غير معروف"}", transient = true)
    }

    private fun configError(): ApiResult.Failure? = when {
        phoneNumberId.isBlank() -> ApiResult.Failure("Phone Number ID غير موجود")
        accessToken.isBlank() -> ApiResult.Failure("Access Token غير موجود")
        else -> null
    }

    private companion object { const val TAG = "WhatsAppCloudApi" }
}
