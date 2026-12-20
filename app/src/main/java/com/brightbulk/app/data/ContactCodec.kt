package com.brightbulk.app.data

import com.brightbulk.app.domain.Contact
import com.brightbulk.app.domain.ManualQueue
import com.brightbulk.app.domain.QueueItem
import com.brightbulk.app.domain.QueueItemState
import com.brightbulk.app.domain.RecipientResult
import com.brightbulk.app.domain.RecipientState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal object TextCodec {
    fun esc(s: String): String =
        s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r")

    fun unesc(s: String): String {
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
}

/**
 * Tab-separated, escaped text encoding for contacts, the manual queue and the
 * campaign report. Pure Kotlin so it is unit-testable on the JVM.
 */
object ContactCodec {

    private fun esc(s: String) = TextCodec.esc(s)
    private fun unesc(s: String) = TextCodec.unesc(s)

    private val stampFormat = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.US)

    fun stamp(ms: Long): String = if (ms <= 0L) "" else stampFormat.format(Date(ms))

    // ---- contacts ----

    fun encodeContacts(contacts: List<Contact>): String = contacts.joinToString("\n") { c ->
        listOf(
            c.name, c.phone, c.telegramChatId, if (c.optIn) "1" else "0",
            c.tags, c.source, c.lastSentAt.toString()
        ).joinToString("\t") { esc(it) }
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
                source = p.getOrElse(5) { "" },
                lastSentAt = p.getOrElse(6) { "0" }.toLongOrNull() ?: 0L
            )
        }
    }

    // ---- manual queue ----

    fun encodeQueue(queue: ManualQueue): String {
        val head = listOf("v1", queue.cursor.toString(), queue.createdAt.toString(), esc(queue.message))
            .joinToString("\t")
        val rows = queue.items.joinToString("\n") { item ->
            listOf(
                item.state.name, item.contactId, item.name, item.phone,
                item.note, item.updatedAt.toString()
            ).joinToString("\t") { esc(it) }
        }
        return if (rows.isEmpty()) head else head + "\n" + rows
    }

    fun decodeQueue(raw: String): ManualQueue? {
        if (raw.isBlank()) return null
        val lines = raw.lines().filter { it.isNotBlank() }
        if (lines.isEmpty()) return null
        val head = lines.first().split("\t").map { unesc(it) }
        if (head.size < 4 || head[0] != "v1") return null
        val cursor = head[1].toIntOrNull() ?: 0
        val createdAt = head[2].toLongOrNull() ?: 0L
        val message = head[3]
        val items = lines.drop(1).mapNotNull { line ->
            val p = line.split("\t").map { unesc(it) }
            if (p.size < 4) return@mapNotNull null
            QueueItem(
                contactId = p[1],
                name = p[2],
                phone = p[3],
                state = runCatching { QueueItemState.valueOf(p[0]) }
                    .getOrDefault(QueueItemState.PENDING),
                note = p.getOrElse(4) { "" },
                updatedAt = p.getOrElse(5) { "0" }.toLongOrNull() ?: 0L
            )
        }
        return ManualQueue(message = message, items = items, cursor = cursor, createdAt = createdAt)
    }


    // ---- automated (Telegram) results ----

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
                state = runCatching { RecipientState.valueOf(p[3]) }
                    .getOrDefault(RecipientState.PENDING),
                detail = p.getOrElse(4) { "" },
                attempts = p.getOrElse(5) { "0" }.toIntOrNull() ?: 0,
                timestampMs = p.getOrElse(6) { "0" }.toLongOrNull() ?: 0L
            )
        }
    }

    // ---- reports ----


    /** Excel-friendly report of a manual campaign (UTF-8 BOM + Arabic headers). */
    fun queueToCsv(queue: ManualQueue): String {
        val sb = StringBuilder("\uFEFF")
        sb.append("الاسم,الرقم,الحالة,الوقت,ملاحظات\n")
        queue.items.forEach { item ->
            sb.append(csv(item.name)).append(',')
                .append(csv(item.phone)).append(',')
                .append(csv(item.state.labelAr)).append(',')
                .append(csv(stamp(item.updatedAt))).append(',')
                .append(csv(item.note)).append('\n')
        }
        return sb.toString()
    }

    fun resultsToCsv(results: List<RecipientResult>): String {
        val sb = StringBuilder("\uFEFF")
        sb.append("الاسم,الرقم,الحالة,الوقت,ملاحظات\n")
        results.forEach { r ->
            val state = when (r.state) {
                RecipientState.SENT -> QueueItemState.SENT.labelAr
                RecipientState.FAILED -> QueueItemState.FAILED.labelAr
                RecipientState.SKIPPED -> QueueItemState.SKIPPED.labelAr
                else -> QueueItemState.PENDING.labelAr
            }
            sb.append(csv(r.contact.name)).append(',')
                .append(csv(r.contact.phone)).append(',')
                .append(csv(state)).append(',')
                .append(csv(stamp(r.timestampMs))).append(',')
                .append(csv(r.detail)).append('\n')
        }
        return sb.toString()
    }

    private fun csv(value: String): String = "\"" + value.replace("\"", "\"\"") + "\""
}
