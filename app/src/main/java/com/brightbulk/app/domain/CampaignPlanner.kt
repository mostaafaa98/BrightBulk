package com.brightbulk.app.domain

/**
 * Decides who may receive a campaign. Rules are intentionally strict:
 * only contacts with recorded opt-in consent, a reachable address for the
 * chosen channel, and no duplicates. Everyone else is reported as skipped
 * with a reason instead of being messaged.
 */
object CampaignPlanner {

    data class Plan(
        val eligible: List<Contact>,
        val skipped: List<Pair<Contact, String>>
    )

    fun plan(contacts: List<Contact>, channel: Channel): Plan {
        val eligible = mutableListOf<Contact>()
        val skipped = mutableListOf<Pair<Contact, String>>()
        val seen = mutableSetOf<String>()
        for (contact in contacts) {
            val reason = skipReason(contact, channel, seen)
            if (reason == null) {
                seen.add(contact.id)
                eligible.add(contact)
            } else {
                skipped.add(contact to reason)
            }
        }
        return Plan(eligible, skipped)
    }

    private fun skipReason(contact: Contact, channel: Channel, seen: Set<String>): String? = when {
        !contact.optIn -> "لا توجد موافقة (opt-in) مسجلة"
        contact.id in seen -> "مكرر"
        channel == Channel.TELEGRAM && contact.telegramChatId.isBlank() ->
            "لا يوجد Telegram Chat ID"
        channel != Channel.TELEGRAM && !PhoneNormalizer.isValid(contact.phone) ->
            "رقم هاتف غير صالح"
        else -> null
    }
}

/** Backoff schedule for transient failures and API rate limits (HTTP 429). */
object RateLimiter {

    /**
     * Delay before retry number [attempt] (1-based). Honors the server's
     * Retry-After hint when present, otherwise exponential backoff capped
     * at 5 minutes.
     */
    fun retryDelayMs(attempt: Int, retryAfterSeconds: Long? = null): Long {
        if (retryAfterSeconds != null && retryAfterSeconds > 0) {
            return (retryAfterSeconds * 1000).coerceAtMost(300_000)
        }
        val base = 2_000L shl (attempt - 1).coerceIn(0, 6)
        return base.coerceAtMost(300_000)
    }
}
