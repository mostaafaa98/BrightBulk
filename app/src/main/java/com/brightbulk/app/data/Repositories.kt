package com.brightbulk.app.data

import android.content.Context
import com.brightbulk.app.domain.Channel
import com.brightbulk.app.domain.Contact
import com.brightbulk.app.domain.ManualQueue
import com.brightbulk.app.domain.RecipientResult

/** Persists the contact list and the last automated (Telegram) report. */
class ContactRepository(context: Context) {
    private val prefs = context.getSharedPreferences("bright_bulk", Context.MODE_PRIVATE)

    fun loadContacts(): List<Contact> {
        val encoded = prefs.getString(KEY_CONTACTS, null)
        if (encoded != null) return ContactCodec.decodeContacts(encoded)
        // Migrate the legacy "name|phone" format from v1. Legacy contacts had
        // no recorded consent, so they migrate as optIn = false.
        val legacy = prefs.getString("customers", "") ?: ""
        if (legacy.isBlank()) return emptyList()
        val migrated = legacy.lines().mapNotNull { line ->
            val parts = line.split("|", limit = 2)
            if (parts.size == 2 && parts[1].isNotBlank()) {
                Contact(name = parts[0], phone = parts[1], optIn = false, source = "legacy")
            } else null
        }
        saveContacts(migrated)
        prefs.edit().remove("customers").apply()
        return migrated
    }

    fun saveContacts(contacts: List<Contact>) {
        prefs.edit().putString(KEY_CONTACTS, ContactCodec.encodeContacts(contacts)).apply()
    }

    fun saveResults(results: List<RecipientResult>) {
        prefs.edit().putString(KEY_RESULTS, ContactCodec.encodeResults(results)).apply()
    }

    fun loadResults(): List<RecipientResult> =
        ContactCodec.decodeResults(prefs.getString(KEY_RESULTS, "") ?: "")

    private companion object {
        const val KEY_CONTACTS = "contacts_v2"
        const val KEY_RESULTS = "last_campaign_results"
    }
}

/** The running manual campaign, saved after every step so it survives a restart. */
class QueueRepository(context: Context) {
    private val prefs = context.getSharedPreferences("bright_bulk", Context.MODE_PRIVATE)

    fun load(): ManualQueue? = ContactCodec.decodeQueue(prefs.getString(KEY_QUEUE, "") ?: "")

    fun save(queue: ManualQueue) {
        prefs.edit().putString(KEY_QUEUE, ContactCodec.encodeQueue(queue)).apply()
    }

    fun clear() {
        prefs.edit().remove(KEY_QUEUE).apply()
    }

    private companion object {
        const val KEY_QUEUE = "manual_queue"
    }
}

/**
 * Non-secret settings in plain preferences; the Telegram token goes through
 * [SecureStore]. Any plaintext token left by older versions is migrated.
 */
class SettingsRepository(context: Context) {
    private val prefs = context.getSharedPreferences("bright_bulk", Context.MODE_PRIVATE)
    private val secure = SecureStore(context)

    init {
        migratePlaintextSecret("telegram_bot_token", SecureStore.KEY_TELEGRAM_TOKEN)
        // The WhatsApp Cloud API path was removed; drop anything it left behind.
        prefs.edit()
            .remove("wa_token")
            .remove("wa_phone_id")
            .remove("wa_template_name")
            .remove("wa_template_lang")
            .apply()
    }

    private fun migratePlaintextSecret(legacyKey: String, secureKey: String) {
        val legacy = prefs.getString(legacyKey, null)
        if (!legacy.isNullOrBlank() && !secure.has(secureKey)) secure.put(secureKey, legacy)
        if (legacy != null) prefs.edit().remove(legacyKey).apply()
    }

    var telegramToken: String
        get() = secure.get(SecureStore.KEY_TELEGRAM_TOKEN)
        set(value) = secure.put(SecureStore.KEY_TELEGRAM_TOKEN, value)

    val hasTelegramToken: Boolean get() = secure.has(SecureStore.KEY_TELEGRAM_TOKEN)

    var draftMessage: String
        get() = prefs.getString("draft_message", "") ?: ""
        set(value) = prefs.edit().putString("draft_message", value).apply()

    var delaySeconds: Int
        get() = prefs.getInt("delay_seconds", 5)
        set(value) = prefs.edit().putInt("delay_seconds", value.coerceIn(1, 120)).apply()

    var channel: Channel
        get() = runCatching {
            Channel.valueOf(prefs.getString("channel_v2", Channel.WHATSAPP_MANUAL.name)!!)
        }.getOrDefault(Channel.WHATSAPP_MANUAL)
        set(value) = prefs.edit().putString("channel_v2", value.name).apply()
}
