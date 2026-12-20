package com.brightbulk.app.domain

/** Channels supported by Bright Bulk. All automated sending uses official APIs only. */
enum class Channel(val labelAr: String) {
    TELEGRAM("Telegram Bot API (رسمي)"),
    WHATSAPP_CLOUD("WhatsApp Business Cloud API (رسمي)"),
    WHATSAPP_MANUAL("WhatsApp يدوي — فتح المحادثة وتأكيد يدوي")
}

/**
 * A campaign contact. [optIn] must be true before the contact is eligible for
 * any campaign; contacts without recorded consent are never messaged.
 */
data class Contact(
    val name: String,
    /** Normalized international phone digits, e.g. 201012345678. May be blank for Telegram-only contacts. */
    val phone: String,
    val telegramChatId: String = "",
    val optIn: Boolean = false,
    val tags: String = "",
    val source: String = ""
) {
    /** Stable identity used for de-duplication and status tracking. */
    val id: String get() = phone.ifBlank { "tg:$telegramChatId" }
    val displayName: String get() = name.ifBlank { "عميل" }
}

enum class RecipientState { PENDING, SENDING, SENT, FAILED, SKIPPED }

data class RecipientResult(
    val contact: Contact,
    val state: RecipientState,
    val detail: String = "",
    val attempts: Int = 0,
    val timestampMs: Long = System.currentTimeMillis()
)

data class CampaignConfig(
    val channel: Channel,
    val messageTemplate: String,
    /** Minimum pause between two sends (rate limiting). */
    val delayMs: Long = 5_000,
    val maxRetries: Int = 2,
    /** WhatsApp template name; required for first contact outside the 24h window. */
    val whatsAppTemplateName: String = "",
    val whatsAppTemplateLanguage: String = "ar"
)

data class ImportReport(
    val contacts: List<Contact>,
    val totalRows: Int,
    val invalidRows: Int,
    val duplicateRows: Int
) {
    val imported: Int get() = contacts.size
    val optedIn: Int get() = contacts.count { it.optIn }
}
