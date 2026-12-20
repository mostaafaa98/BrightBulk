package com.brightbulk.app.domain

/**
 * Normalizes phone numbers to international digit form (no +, no spaces),
 * e.g. "+20 101 234 5678", "00201012345678" and Egyptian local "01012345678"
 * all become "201012345678". Returns "" when the input has no usable digits.
 */
object PhoneNormalizer {

    fun normalize(raw: String, defaultCountryCode: String = "20"): String {
        var s = raw.trim()
        if (s.isEmpty()) return ""
        val hadPlus = s.startsWith("+")
        s = s.filter { it.isDigit() }
        if (s.isEmpty()) return ""
        if (!hadPlus && s.startsWith("00")) s = s.drop(2)
        // Egyptian local mobile: 01xxxxxxxxx (11 digits) -> 20 + 1xxxxxxxxx
        if (defaultCountryCode == "20" && s.length == 11 && s.startsWith("01")) {
            s = "20" + s.drop(1)
        } else if (!hadPlus && s.startsWith("0") && s.length in 10..11) {
            // Generic local number with trunk 0 -> prepend default country code.
            s = defaultCountryCode + s.drop(1)
        }
        return s
    }

    /** E.164 allows 7..15 digits; campaign numbers are expected to be full international. */
    fun isValid(normalized: String): Boolean =
        normalized.length in 10..15 && normalized.all { it.isDigit() } && !normalized.startsWith("0")
}
