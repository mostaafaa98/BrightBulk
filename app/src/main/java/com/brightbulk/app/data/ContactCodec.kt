package com.brightbulk.app.data

import com.brightbulk.app.domain.Contact
import com.brightbulk.app.domain.RecipientResult
import com.brightbulk.app.domain.RecipientState

/**
 * Tab-separated, escaped text encoding for persisting contacts and campaign
 * results in SharedPreferences without extra dependencies. Pure Kotlin so it
 * is unit-testable on the JVM.
 */
object ContactCodec {

    private fun esc(s: String): String =
        s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r")

    private fun unesc(s: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < s.length) {
            if (s[i] == '\\' && i + 1 < s.length) {
                when (s[i + 1]) {
                    't' -> out.append('\t')
                    'n' -> out.append('\n')
                    'r' -> out.append('\r')
                    '\\' -> out.append('\\')
                    else -> out.append(s[i + 1])
                }
                i += 2
            } else {
                out.append(s[i]); i++
            }
        }
        return out.toString()
    }

    fun encodeContacts(contacts: List<Contact>): String = contacts.joinToString("\n") { c ->
        listOf(c.name, c.phone, c.telegramChatId, if (c.optIn) "1" else "0", c.tags, c.source)
            .joinToString("\t") { esc(it) }
    }

    fun decodeContacts(raw: String): List<Contact> {
        if (raw.isBlank()) return emptyList()
        return raw.lines().filter { it.isNotBlank() }.mapNotNull { line ->
            val p = line.split("\t").map { unesc(it) }
            if (p.size < 2) return@mapNotNull null
            Contact(
                name = p.getOrElse(0) { "" },
                phone = p.getOrElse(1) { "" },
                telegramChatId = p.getOrElse(2) { "" },
                optIn = p.getOrElse(3) { "0" } == "1",
                tags = p.getOrElse(4) { "" },
                source = p.getOrElse(5) { "" }
            )
        }
    }

    fun encodeResults(results: List<RecipientResult>): String = results.joinToString("\n") { r ->
        listOf(
            r.contact.name, r.contact.phone, r.contact.telegramChatId,
            r.state.name, r.detail, r.attempts.toString(), r.timestampMs.toString()
        ).joinToString("\t") { esc(it) }
    }

    fun decodeResults(raw: String): List<RecipientResult> {
        if (raw.isBlank()) return emptyList()
        return raw.lines().filter { it.isNotBlank() }.mapNotNull { line ->
            val p = line.split("\t").map { unesc(it) }
            if (p.size < 4) return@mapNotNull null
            RecipientResult(
                contact = Contact(p[0], p[1], p[2], optIn = true),
                state = runCatching { RecipientState.valueOf(p[3]) }.getOrDefault(RecipientState.PENDING),
                detail = p.getOrElse(4) { "" },
                attempts = p.getOrElse(5) { "0" }.toIntOrNull() ?: 0,
                timestampMs = p.getOrElse(6) { "0" }.toLongOrNull() ?: 0L
            )
        }
    }

    /** CSV report the user can export/share after a campaign. */
    fun resultsToCsv(results: List<RecipientResult>): String {
        fun csv(s: String) = "\"" + s.replace("\"", "\"\"") + "\""
        val header = "name,phone,telegram_chat_id,status,detail,attempts,timestamp_ms"
        val lines = results.map { r ->
            listOf(
                csv(r.contact.name), csv(r.contact.phone), csv(r.contact.telegramChatId),
                r.state.name, csv(r.detail), r.attempts.toString(), r.timestampMs.toString()
            ).joinToString(",")
        }
        return (listOf(header) + lines).joinToString("\n")
    }
}
