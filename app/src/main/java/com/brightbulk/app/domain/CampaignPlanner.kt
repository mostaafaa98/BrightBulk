package com.brightbulk.app.domain

/**
 * Decides who may receive a campaign. Rules are strict on purpose: recorded
 * opt-in, a usable address for the chosen channel, no duplicates, and nobody
 * who was already messaged in this run.
 */
object CampaignPlanner {

    data class Plan(
        val eligible: List<Contact>,
        val skipped: List<Pair<Contact, String>>
    )

    fun plan(
        contacts: List<Contact>,
        channel: Channel,
        excludeIds: Set<String> = emptySet()
    ): Plan {
        val eligible = mutableListOf<Contact>()
        val skipped = mutableListOf<Pair<Contact, String>>()
        val seen = mutableSetOf<String>()
        for (contact in contacts) {
            val reason = skipReason(contact, channel, seen, excludeIds)
            if (reason == null) {
                seen.add(contact.id)
                eligible.add(contact)
            } else {
                skipped.add(contact to reason)
            }
        }
        return Plan(eligible, skipped)
    }

    private fun skipReason(
        contact: Contact,
        channel: Channel,
        seen: Set<String>,
        excludeIds: Set<String>
    ): String? = when {
        !contact.optIn -> "بدون موافقة (opt-in)"
        contact.id in seen -> "مكرر"
        contact.id in excludeIds -> "اتبعتله رسالة قبل كده"
        channel == Channel.TELEGRAM && contact.telegramChatId.isBlank() ->
            "لا يوجد Telegram Chat ID"
        channel != Channel.TELEGRAM && !PhoneNormalizer.isValid(contact.phone) ->
            "رقم هاتف غير صالح"
        else -> null
    }
}

/** Backoff for transient API failures and HTTP 429 on the Telegram path. */
object RateLimiter {

    fun retryDelayMs(attempt: Int, retryAfterSeconds: Long? = null): Long {
        if (retryAfterSeconds != null && retryAfterSeconds > 0) {
            return (retryAfterSeconds * 1000).coerceAtMost(300_000)
        }
        val base = 2_000L shl (attempt - 1).coerceIn(0, 6)
        return base.coerceAtMost(300_000)
    }
}
