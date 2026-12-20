package com.brightbulk.app.domain

/** Ways Bright Bulk can reach a customer. */
enum class Channel(val labelAr: String) {
    /** Opens the WhatsApp chat with the message ready; the user taps send. */
    WHATSAPP_MANUAL("واتساب يدوي — المحادثة تُفتح والرسالة جاهزة"),
    /** Telegram Bot API, only for people who messaged the bot first. */
    TELEGRAM("Telegram Bot API — للموافقين اللي كلّموا البوت")
}

/**
 * A campaign contact. [optIn] must be true before the contact can be messaged;
 * contacts without recorded consent are never sent to.
 */
data class Contact(
    val name: String,
    /** Normalized international phone digits, e.g. 201012345678. */
    val phone: String,
    val telegramChatId: String = "",
    val optIn: Boolean = false,
    val tags: String = "",
    val source: String = "",
    /** When a message was last confirmed sent to this contact, 0 if never. */
    val lastSentAt: Long = 0L
) {
    /** Stable identity used for de-duplication and status tracking. */
    val id: String get() = phone.ifBlank { "tg:$telegramChatId" }
    val displayName: String get() = name.ifBlank { "عميل" }
    val hasPhone: Boolean get() = PhoneNormalizer.isValid(phone)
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
    /** Minimum pause between two automated sends. */
    val delayMs: Long = 5_000,
    val maxRetries: Int = 2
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
