package com.brightbulk.app.domain

import java.util.Locale

/**
 * Parses contact lists from CSV/TSV/TXT content (also used for pasted lists).
 *
 * Recognized headers (English/Arabic): name, phone/mobile/whatsapp, telegram
 * chat id, opt-in/consent, tags. Without a header row the phone column is
 * detected by content and the first other column is treated as the name.
 * Quoted fields, embedded delimiters and escaped quotes ("") are supported.
 *
 * Contacts are imported with optIn=false unless the file has an explicit
 * opt-in column saying yes, or [defaultOptIn] is true (the UI only passes
 * true after the user confirms these contacts consented).
 */
object CsvParser {

    private val nameHeaders = setOf(
        "name", "full name", "customer", "customer name", "client",
        "الاسم", "اسم", "اسم العميل", "العميل"
    )
    private val phoneHeaders = setOf(
        "phone", "mobile", "telephone", "tel", "number", "phone number",
        "mobile number", "whatsapp", "whatsapp number",
        "رقم", "رقم الهاتف", "الموبايل", "المحمول", "واتساب", "رقم الواتساب"
    )
    private val telegramHeaders = setOf(
        "telegram", "telegram chat id", "chat id", "telegram id",
        "تيليجرام", "معرف تيليجرام"
    )
    private val optInHeaders = setOf(
        "opt in", "optin", "consent", "subscribed", "موافقة", "موافق", "اشتراك"
    )
    private val tagHeaders = setOf("tags", "tag", "group", "المجموعة", "تصنيف")

    private val yesValues = setOf("yes", "y", "true", "1", "نعم", "موافق", "ok")

    fun parse(text: String, defaultOptIn: Boolean = false, source: String = "import"): ImportReport {
        val rows = parseRows(text.removePrefix("\uFEFF"))
            .filter { row -> row.any { it.isNotBlank() } }
        if (rows.isEmpty()) return ImportReport(emptyList(), 0, 0, 0)

        val header = rows.first().map {
            it.trim().lowercase(Locale.ROOT).replace('_', ' ').replace('-', ' ')
        }
        val nameIdx = header.indexOfFirst { it in nameHeaders }
        val phoneIdx = header.indexOfFirst { it in phoneHeaders }
        val telegramIdx = header.indexOfFirst { it in telegramHeaders }
        val optInIdx = header.indexOfFirst { it in optInHeaders }
        val tagIdx = header.indexOfFirst { it in tagHeaders }
        val hasHeader = listOf(nameIdx, phoneIdx, telegramIdx, optInIdx).any { it >= 0 }
        val dataRows = if (hasHeader) rows.drop(1) else rows

        val contacts = mutableListOf<Contact>()
        val seen = mutableSetOf<String>()
        var invalid = 0
        var duplicates = 0

        for (cells in dataRows) {
            val trimmed = cells.map { it.trim() }
            var pIdx = phoneIdx
            if (pIdx !in trimmed.indices) {
                pIdx = trimmed.indexOfFirst { PhoneNormalizer.isValid(PhoneNormalizer.normalize(it)) }
            }
            val phone = if (pIdx in trimmed.indices) PhoneNormalizer.normalize(trimmed[pIdx]) else ""
            val chatId = if (telegramIdx in trimmed.indices) trimmed[telegramIdx] else ""
            if (!PhoneNormalizer.isValid(phone) && chatId.isBlank()) {
                invalid++
                continue
            }
            val nIdx = when {
                nameIdx in trimmed.indices -> nameIdx
                else -> trimmed.indices.firstOrNull { it != pIdx && trimmed[it].isNotBlank() } ?: -1
            }
            val name = if (nIdx >= 0) trimmed[nIdx] else ""
            val optIn = if (optInIdx in trimmed.indices) {
                trimmed[optInIdx].lowercase(Locale.ROOT) in yesValues
            } else {
                defaultOptIn
            }
            val contact = Contact(
                name = name,
                phone = if (PhoneNormalizer.isValid(phone)) phone else "",
                telegramChatId = chatId,
                optIn = optIn,
                tags = if (tagIdx in trimmed.indices) trimmed[tagIdx] else "",
                source = source
            )
            if (!seen.add(contact.id)) {
                duplicates++
                continue
            }
            contacts.add(contact)
        }
        return ImportReport(contacts, dataRows.size, invalid, duplicates)
    }

    /** Splits CSV text into rows, honoring quoted fields with embedded newlines. */
    internal fun parseRows(text: String): List<List<String>> {
        val delimiter = detectDelimiter(text.lineSequence().firstOrNull { it.isNotBlank() } ?: "")
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val field = StringBuilder()
        var quoted = false
        var i = 0
        fun endField() {
            row.add(field.toString())
            field.setLength(0)
        }
        fun endRow() {
            endField()
            rows.add(row)
            row = mutableListOf()
        }
        while (i < text.length) {
            val ch = text[i]
            when {
                quoted && ch == '"' && i + 1 < text.length && text[i + 1] == '"' -> {
                    field.append('"'); i++
                }
                ch == '"' -> quoted = !quoted
                !quoted && ch == delimiter -> endField()
                !quoted && ch == '\n' -> endRow()
                !quoted && ch == '\r' -> Unit
                else -> field.append(ch)
            }
            i++
        }
        if (field.isNotEmpty() || row.isNotEmpty()) endRow()
        return rows
    }

    private fun detectDelimiter(firstLine: String): Char {
        val counts = listOf(',', ';', '\t', '،').associateWith { d -> firstLine.count { it == d } }
        return counts.maxByOrNull { it.value }?.takeIf { it.value > 0 }?.key ?: ','
    }
}
