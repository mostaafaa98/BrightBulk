package com.brightbulk.app.domain

/**
 * Message personalization. Supported placeholders: {{name}}, {{phone}}.
 * Unknown placeholders are reported by [unknownPlaceholders] so the UI can
 * warn instead of silently sending literal braces to customers.
 */
object MessageTemplate {

    private val placeholderRegex = Regex("""\{\{\s*([a-zA-Z_]+)\s*}}""")
    private val known = setOf("name", "phone")

    fun render(template: String, contact: Contact): String =
        placeholderRegex.replace(template) { match ->
            when (match.groupValues[1].lowercase()) {
                "name" -> contact.displayName
                "phone" -> contact.phone
                else -> match.value
            }
        }

    fun unknownPlaceholders(template: String): List<String> =
        placeholderRegex.findAll(template)
            .map { it.groupValues[1].lowercase() }
            .filter { it !in known }
            .distinct()
            .toList()
}
