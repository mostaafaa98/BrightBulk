package com.brightbulk.app.ui

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.brightbulk.app.R
import com.brightbulk.app.campaign.CampaignEngine
import com.brightbulk.app.data.ContactCodec
import com.brightbulk.app.data.ContactRepository
import com.brightbulk.app.data.QueueRepository
import com.brightbulk.app.data.SettingsRepository
import com.brightbulk.app.domain.CampaignConfig
import com.brightbulk.app.domain.CampaignPlanner
import com.brightbulk.app.domain.Channel
import com.brightbulk.app.domain.Contact
import com.brightbulk.app.domain.CsvParser
import com.brightbulk.app.domain.ImportReport
import com.brightbulk.app.domain.ManualQueue
import com.brightbulk.app.domain.MessageTemplate
import com.brightbulk.app.domain.PhoneNormalizer
import com.brightbulk.app.domain.QueueItemState
import com.brightbulk.app.domain.RecipientResult
import com.brightbulk.app.domain.RecipientState
import com.brightbulk.app.network.ApiResult
import com.brightbulk.app.network.TelegramApi
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors

/**
 * Bright Bulk — WhatsApp campaign runner for Bright Threads.
 *
 * The main flow is manual: the app shows the next opted-in customer, opens
 * WhatsApp with the personalised message ready, and the user taps send and
 * confirms. Telegram Bot API stays available for customers who messaged the
 * bot first. Nothing is automated inside WhatsApp and no paid API is used.
 */
class MainActivity : ComponentActivity() {

    private lateinit var contactRepo: ContactRepository
    private lateinit var queueRepo: QueueRepository
    private lateinit var settings: SettingsRepository

    private val contacts = mutableListOf<Contact>()
    private var queue: ManualQueue? = null
    private var results: List<RecipientResult> = emptyList()
    private var engine: CampaignEngine? = null
    private val io = Executors.newCachedThreadPool()

    private lateinit var content: LinearLayout
    private lateinit var nav: LinearLayout
    private lateinit var statusPill: TextView

    private var currentTab = TAB_HOME
    private var contactQuery = ""
    private var contactFilter = FILTER_ALL
    private var contactLimit = CONTACTS_PAGE
    private var rowsHost: LinearLayout? = null

    private var awaitingConfirm = false
    private var confirmContactId: String? = null

    private val importLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) importFromUri(uri)
        }
    private val exportLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
            if (uri != null) exportReport(uri)
        }
    private val contactsPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) pickDeviceContacts() else toast("لازم تسمح بقراءة جهات الاتصال")
        }

    // ---------- lifecycle ----------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        contactRepo = ContactRepository(this)
        queueRepo = QueueRepository(this)
        settings = SettingsRepository(this)
        contacts.addAll(contactRepo.loadContacts())
        queue = queueRepo.load()
        results = contactRepo.loadResults()
        buildShell()
        showTab(TAB_HOME)
    }

    override fun onResume() {
        super.onResume()
        val current = queue?.current()
        if (awaitingConfirm && current != null && current.contactId == confirmContactId &&
            currentTab == TAB_CAMPAIGN
        ) {
            showTab(TAB_CAMPAIGN)
        }
    }

    override fun onDestroy() {
        engine?.shutdown()
        io.shutdownNow()
        super.onDestroy()
    }

    // ---------- design helpers ----------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun rounded(fill: Int, radius: Int, stroke: Int = Color.TRANSPARENT) =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radius).toFloat()
            setColor(fill)
            if (stroke != Color.TRANSPARENT) setStroke(dp(1), stroke)
        }

    private fun tv(text: String, size: Float = 15f, bold: Boolean = false, color: Int = INK) =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(3), dp(5), dp(3), dp(5))
        }

    private fun btn(text: String, primary: Boolean = false, big: Boolean = false) = TextView(this).apply {
        this.text = text
        textSize = if (big) 18f else 15f
        gravity = Gravity.CENTER
        setTextColor(if (primary) Color.WHITE else INK)
        typeface = Typeface.DEFAULT_BOLD
        background = rounded(if (primary) GREEN else CARD, if (big) 20 else 16, if (primary) GREEN else LINE)
        setPadding(dp(14), if (big) dp(18) else dp(12), dp(14), if (big) dp(18) else dp(12))
        isClickable = true
        isFocusable = true
        minHeight = if (big) dp(64) else dp(50)
    }

    private fun field(hint: String, value: String = "", lines: Int = 1, password: Boolean = false) =
        EditText(this).apply {
            this.hint = hint
            setText(value)
            setTextColor(INK)
            setHintTextColor(MUTED)
            background = rounded(CARD, 14, LINE)
            setPadding(dp(14), dp(11), dp(14), dp(11))
            if (lines > 1) {
                minLines = lines
                gravity = Gravity.TOP
            }
            if (password) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }

    private fun add(view: View, topMargin: Int = 8) {
        content.addView(view, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(topMargin), 0, 0) })
    }

    private fun card(title: String, value: String, hint: String = ""): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = rounded(CARD, 18, LINE)
        }
        box.addView(tv(title, 13f, color = MUTED))
        box.addView(tv(value, 22f, bold = true))
        if (hint.isNotBlank()) box.addView(tv(hint, 12f, color = MUTED))
        return box
    }

    private fun chip(label: String, selected: Boolean, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(if (selected) Color.WHITE else MUTED)
        background = rounded(if (selected) GREEN else CARD, 18, if (selected) GREEN else LINE)
        setPadding(dp(14), dp(9), dp(14), dp(9))
        gravity = Gravity.CENTER
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun row(vararg views: View, weights: IntArray? = null, topMargin: Int = 8): LinearLayout {
        val holder = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        views.forEachIndexed { index, view ->
            val weight = weights?.getOrNull(index) ?: 1
            holder.addView(
                view,
                LinearLayout.LayoutParams(0, -2, weight.toFloat())
                    .apply { if (index > 0) marginStart = dp(8) }
            )
        }
        content.addView(holder, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(topMargin), 0, 0) })
        return holder
    }

    private fun toast(message: String) = runOnUiThread {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    // ---------- shell ----------

    private fun buildShell() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setBackgroundColor(HEADER)
        }
        head.addView(
            ImageView(this).apply {
                setImageResource(R.drawable.splash_logo)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                background = rounded(CARD, 16, LINE)
                setPadding(dp(4), dp(4), dp(4), dp(4))
            },
            LinearLayout.LayoutParams(dp(48), dp(48))
        )
        val brand = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
        }
        brand.addView(tv("BRIGHT BULK", 18f, bold = true))
        brand.addView(tv("حملات واتساب يدوية • من غير أي مدفوعات", 12f, color = MUTED))
        head.addView(brand, LinearLayout.LayoutParams(0, -2, 1f))
        statusPill = tv("● جاهز", 12f, bold = true).apply {
            background = rounded(CARD, 18, LINE)
            setPadding(dp(12), dp(7), dp(12), dp(7))
        }
        head.addView(statusPill)
        root.addView(head)

        val scroll = ScrollView(this).apply { isFillViewport = true }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(28))
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(6), dp(8), dp(8))
            setBackgroundColor(HEADER)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        root.addView(nav, LinearLayout.LayoutParams(-1, dp(72)))
        setContentView(root)
    }

    private fun buildNav() {
        nav.removeAllViews()
        listOf(
            TAB_HOME to ("⌂" to "الرئيسية"),
            TAB_CONTACTS to ("♙" to "العملاء"),
            TAB_CAMPAIGN to ("✦" to "الحملة"),
            TAB_SETTINGS to ("⚙" to "الإعدادات")
        ).forEach { (tab, label) ->
            val selected = tab == currentTab
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = rounded(if (selected) CARD else Color.TRANSPARENT, 16)
                setOnClickListener { showTab(tab) }
            }
            item.addView(
                tv(label.first, 18f, bold = true, color = if (selected) INK else MUTED)
                    .apply { gravity = Gravity.CENTER }
            )
            item.addView(
                tv(label.second, 10f, bold = selected, color = if (selected) INK else MUTED)
                    .apply { gravity = Gravity.CENTER }
            )
            nav.addView(item, LinearLayout.LayoutParams(0, -1, 1f))
        }
    }

    private fun showTab(tab: String) {
        currentTab = tab
        rowsHost = null
        buildNav()
        content.removeAllViews()
        when (tab) {
            TAB_CONTACTS -> contactsTab()
            TAB_CAMPAIGN -> campaignTab()
            TAB_SETTINGS -> settingsTab()
            else -> homeTab()
        }
    }

    // ---------- home ----------

    private fun homeTab() {
        add(tv("لوحة التحكم", 24f, bold = true), 0)
        val optedIn = contacts.count { it.optIn }
        val contacted = contacts.count { it.lastSentAt > 0L }
        val active = queue?.takeIf { !it.isFinished }

        if (active != null) {
            add(
                card(
                    "حملة واتساب شغالة",
                    "أرسلت ${active.sentCount} من ${active.total}",
                    "باقي ${active.remaining} — بتكمل من حيث وقفت"
                ),
                12
            )
            add(btn("كمّل الحملة", primary = true, big = true).apply {
                setOnClickListener { showTab(TAB_CAMPAIGN) }
            }, 10)
        } else {
            add(btn("ابدأ حملة واتساب", primary = true, big = true).apply {
                setOnClickListener { showTab(TAB_CAMPAIGN) }
            }, 12)
        }

        add(card("إجمالي العملاء", contacts.size.toString()))
        add(card("موافقون على الاستلام", optedIn.toString(), "هُم بس اللي بيوصلهم أي رسالة"))
        add(card("بدون موافقة", (contacts.size - optedIn).toString(), "مش هيتكلم معاهم"))
        add(card("اتبعتلهم رسالة قبل كده", contacted.toString()))

        if (contacts.isEmpty()) {
            add(
                tv(
                    "ابدأ باستيراد ملف CSV فيه الاسم والرقم وعمود الموافقة، أو الصق قائمة أرقام.",
                    13f, color = MUTED
                ),
                12
            )
            add(btn("استيراد عملاء").apply { setOnClickListener { showTab(TAB_CONTACTS) } })
        }

        add(
            tv(
                "الرسالة بتتفتح في واتساب جاهزة بالاسم، وأنت اللي بتدوس إرسال. " +
                    "التطبيق بيسجّل مين اتبعتله عشان متبعتش لحد مرتين.",
                12f, color = MUTED
            ),
            18
        )
    }

    // ---------- contacts ----------

    private fun contactsTab() {
        add(tv("العملاء", 24f, bold = true), 0)
        add(
            tv(
                "الموافقة (opt-in) شرط الإرسال. الأعمدة المتعارف عليها: name, phone, opt_in, tags.",
                12f, color = MUTED
            )
        )
        add(btn("📂 استيراد ملف CSV", primary = true).apply {
            setOnClickListener { importLauncher.launch(arrayOf("text/*", "*/*")) }
        }, 12)
        row(
            btn("📋 لصق أرقام").apply { setOnClickListener { pasteDialog() } },
            btn("👥 من جهات الاتصال").apply {
                setOnClickListener {
                    if (checkSelfPermission(Manifest.permission.READ_CONTACTS) ==
                        PackageManager.PERMISSION_GRANTED
                    ) {
                        pickDeviceContacts()
                    } else {
                        contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                    }
                }
            }
        )

        val search = field("ابحث بالاسم أو الرقم", contactQuery)
        search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                contactQuery = s?.toString() ?: ""
                contactLimit = CONTACTS_PAGE
                rebuildRows()
            }

            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        })
        add(search, 12)

        val chips = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        listOf(
            FILTER_ALL to "الكل",
            FILTER_OPTED_IN to "موافقون",
            FILTER_NO_CONSENT to "بدون موافقة"
        ).forEachIndexed { index, pair ->
            val view = chip(pair.second, contactFilter == pair.first) {
                contactFilter = pair.first
                contactLimit = CONTACTS_PAGE
                showTab(TAB_CONTACTS)
            }
            chips.addView(
                view,
                LinearLayout.LayoutParams(0, -2, 1f).apply { if (index > 0) marginStart = dp(8) }
            )
        }
        add(chips, 10)

        val optedIn = contacts.count { it.optIn }
        add(
            tv(
                "إجمالي ${contacts.size} • موافقون $optedIn • بدون موافقة ${contacts.size - optedIn}",
                13f, bold = true
            ),
            12
        )

        val host = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        rowsHost = host
        add(host, 4)
        rebuildRows()

        if (contacts.isNotEmpty()) {
            add(btn("🗑 مسح كل العملاء").apply { setOnClickListener { confirmClearContacts() } }, 18)
        }
    }

    private fun filteredContacts(): List<Contact> {
        val query = contactQuery.trim()
        return contacts.filter { contact ->
            val matchesFilter = when (contactFilter) {
                FILTER_OPTED_IN -> contact.optIn
                FILTER_NO_CONSENT -> !contact.optIn
                else -> true
            }
            val matchesQuery = query.isBlank() ||
                contact.name.contains(query, ignoreCase = true) ||
                contact.phone.contains(query) ||
                contact.tags.contains(query, ignoreCase = true)
            matchesFilter && matchesQuery
        }
    }

    private fun rebuildRows() {
        val host = rowsHost ?: return
        host.removeAllViews()
        val filtered = filteredContacts()
        if (filtered.isEmpty()) {
            host.addView(
                tv(
                    if (contacts.isEmpty()) "مفيش عملاء لسه — استورد ملف أو الصق أرقام."
                    else "مفيش نتائج مطابقة.",
                    13f, color = MUTED
                ),
                LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(10), 0, 0) }
            )
            return
        }
        filtered.take(contactLimit).forEach { contact ->
            host.addView(contactRow(contact), LinearLayout.LayoutParams(-1, -2).apply {
                setMargins(0, dp(6), 0, 0)
            })
        }
        if (filtered.size > contactLimit) {
            host.addView(
                btn("عرض المزيد (${filtered.size - contactLimit})").apply {
                    setOnClickListener {
                        contactLimit += CONTACTS_PAGE
                        rebuildRows()
                    }
                },
                LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(8), 0, 0) }
            )
        }
    }

    private fun contactRow(contact: Contact): LinearLayout {
        val rowView = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(CARD, 14, LINE)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        info.addView(tv(contact.displayName, 15f, bold = true))
        val detail = StringBuilder(contact.phone.ifBlank { "تيليجرام: ${contact.telegramChatId}" })
        if (contact.lastSentAt > 0L) detail.append(" • اتبعتله ${ContactCodec.stamp(contact.lastSentAt)}")
        info.addView(tv(detail.toString(), 12f, color = MUTED))
        rowView.addView(info, LinearLayout.LayoutParams(0, -2, 1f))
        val toggle = CheckBox(this).apply {
            text = if (contact.optIn) "موافق" else "بدون"
            setTextColor(if (contact.optIn) GREEN_LIGHT else MUTED)
            textSize = 12f
            isChecked = contact.optIn
            setOnCheckedChangeListener { _, checked -> setOptIn(contact, checked) }
        }
        rowView.addView(toggle)
        rowView.setOnClickListener { contactDialog(contact) }
        return rowView
    }

    private fun setOptIn(contact: Contact, checked: Boolean) {
        val index = contacts.indexOfFirst { it.id == contact.id }
        if (index < 0) return
        contacts[index] = contact.copy(optIn = checked)
        contactRepo.saveContacts(contacts)
        content.post { rebuildRows() }
    }

    private fun contactDialog(contact: Contact) {
        val body = buildString {
            append("الرقم: ").append(contact.phone.ifBlank { "—" }).append('\n')
            if (contact.telegramChatId.isNotBlank()) append("Telegram: ${contact.telegramChatId}\n")
            if (contact.tags.isNotBlank()) append("التصنيف: ${contact.tags}\n")
            append("المصدر: ").append(contact.source.ifBlank { "—" }).append('\n')
            append("آخر رسالة: ").append(ContactCodec.stamp(contact.lastSentAt).ifBlank { "لسه" })
        }
        AlertDialog.Builder(this)
            .setTitle(contact.displayName)
            .setMessage(body)
            .setNeutralButton("حذف") { _, _ -> confirmDelete(contact) }
            .setNegativeButton("إغلاق", null)
            .setPositiveButton(if (contact.optIn) "شيل الموافقة" else "سجّل موافقة") { _, _ ->
                setOptIn(contact, !contact.optIn)
                showTab(TAB_CONTACTS)
            }
            .show()
    }

    private fun confirmDelete(contact: Contact) {
        AlertDialog.Builder(this)
            .setTitle("حذف عميل")
            .setMessage("حذف ${contact.displayName}؟")
            .setNegativeButton("إلغاء", null)
            .setPositiveButton("حذف") { _, _ ->
                contacts.removeAll { it.id == contact.id }
                contactRepo.saveContacts(contacts)
                showTab(TAB_CONTACTS)
            }
            .show()
    }

    private fun confirmClearContacts() {
        AlertDialog.Builder(this)
            .setTitle("مسح العملاء")
            .setMessage("هيتحذف كل العملاء المحفوظين. متأكد؟")
            .setNegativeButton("إلغاء", null)
            .setPositiveButton("مسح") { _, _ ->
                contacts.clear()
                contactRepo.saveContacts(contacts)
                showTab(TAB_CONTACTS)
            }
            .show()
    }

    // ---------- import ----------

    private fun pasteDialog() {
        val box = field("أحمد, 201012345678\nمحمد, 201155555555\nأو رقم في كل سطر", lines = 8)
        val consent = CheckBox(this).apply {
            text = "كل الأرقام دي وافقوا على استلام رسائلنا"
            setTextColor(INK)
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), 0)
            addView(box)
            addView(consent)
        }
        AlertDialog.Builder(this)
            .setTitle("إضافة أرقام")
            .setView(container)
            .setNegativeButton("إلغاء", null)
            .setPositiveButton("إضافة") { _, _ ->
                val report = CsvParser.parse(
                    box.text.toString(),
                    defaultOptIn = consent.isChecked,
                    source = "لصق يدوي"
                )
                mergeImported(report.contacts)
                toast(
                    "اتضاف ${report.imported} • غير صالح ${report.invalidRows} • مكرر ${report.duplicateRows}"
                )
                showTab(TAB_CONTACTS)
            }
            .show()
    }

    private fun importFromUri(uri: Uri) {
        io.execute {
            val text = runCatching {
                contentResolver.openInputStream(uri)?.use {
                    it.readBytes().toString(StandardCharsets.UTF_8)
                }
            }.getOrNull()
            runOnUiThread {
                if (text.isNullOrBlank()) {
                    toast("مقدرتش أقرأ الملف أو إنه فاضي")
                    return@runOnUiThread
                }
                val fileName = queryDisplayName(uri)
                val probe = CsvParser.parse(text, defaultOptIn = false, source = fileName)
                if (probe.imported == 0) {
                    toast("مفيش أرقام صالحة في الملف")
                    return@runOnUiThread
                }
                if (probe.optedIn > 0) {
                    finishImport(probe.contacts, probe)
                } else {
                    AlertDialog.Builder(this)
                        .setTitle("عمود الموافقة")
                        .setMessage(
                            "الملف مفيهوش عمود موافقة. هل الـ${probe.imported} عميل دول " +
                                "وافقوا على استلام رسائل من برايت؟\n\n" +
                                "بدون موافقة مش هيتبعتلهم، وتقدر تسجّل الموافقة لأي عميل بعدين من القائمة."
                        )
                        .setNegativeButton("لا — استيراد بدون موافقة") { _, _ ->
                            finishImport(probe.contacts, probe)
                        }
                        .setPositiveButton("نعم — كلهم موافقون") { _, _ ->
                            val withConsent = CsvParser.parse(text, defaultOptIn = true, source = fileName)
                            finishImport(withConsent.contacts, withConsent)
                        }
                        .show()
                }
            }
        }
    }

    private fun finishImport(imported: List<Contact>, report: ImportReport) {
        val before = contacts.size
        mergeImported(imported)
        toast(
            "اتضاف ${contacts.size - before} جديد من ${report.imported} " +
                "(غير صالح ${report.invalidRows}، مكرر ${report.duplicateRows})"
        )
        showTab(TAB_CONTACTS)
    }

    private fun mergeImported(imported: List<Contact>) {
        val byId = contacts.associateBy { it.id }.toMutableMap()
        for (contact in imported) {
            val existing = byId[contact.id]
            byId[contact.id] = if (existing == null) contact else existing.copy(
                name = existing.name.ifBlank { contact.name },
                telegramChatId = existing.telegramChatId.ifBlank { contact.telegramChatId },
                optIn = existing.optIn || contact.optIn,
                tags = existing.tags.ifBlank { contact.tags },
                lastSentAt = maxOf(existing.lastSentAt, contact.lastSentAt)
            )
        }
        contacts.clear()
        contacts.addAll(byId.values)
        contactRepo.saveContacts(contacts)
    }

    private fun pickDeviceContacts() {
        io.execute {
            val found = mutableListOf<Contact>()
            runCatching {
                contentResolver.query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    arrayOf(
                        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                        ContactsContract.CommonDataKinds.Phone.NUMBER
                    ),
                    null, null,
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC"
                )?.use { cursor ->
                    while (cursor.moveToNext() && found.size < 2000) {
                        val name = cursor.getString(0) ?: ""
                        val phone = PhoneNormalizer.normalize(cursor.getString(1) ?: "")
                        if (PhoneNormalizer.isValid(phone)) {
                            found.add(Contact(name, phone, optIn = false, source = "جهات الاتصال"))
                        }
                    }
                }
            }
            runOnUiThread {
                if (found.isEmpty()) {
                    toast("مفيش جهات اتصال بأرقام صالحة")
                    return@runOnUiThread
                }
                val labels = found.map { "${it.displayName}\n${it.phone}" }.toTypedArray()
                val checked = BooleanArray(found.size)
                AlertDialog.Builder(this)
                    .setTitle("اختار جهات الاتصال (بدون موافقة افتراضيًا)")
                    .setMultiChoiceItems(labels, checked) { _, which, isChecked -> checked[which] = isChecked }
                    .setNegativeButton("إلغاء", null)
                    .setPositiveButton("إضافة المحدد") { _, _ ->
                        val selected = found.filterIndexed { index, _ -> checked[index] }
                        mergeImported(selected)
                        toast("اتضاف ${selected.size} — سجّل الموافقة لمن وافق بس")
                        showTab(TAB_CONTACTS)
                    }
                    .show()
            }
        }
    }

    private fun queryDisplayName(uri: Uri): String = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull() ?: "ملف مستورد"

    // ---------- campaign ----------

    private fun campaignTab() {
        val active = queue?.takeIf { !it.isFinished }
        if (active == null) {
            campaignSetup(queue)
        } else {
            campaignRunning(active)
        }
        telegramSection()
    }

    private fun campaignSetup(last: ManualQueue?) {
        add(tv("حملة واتساب", 24f, bold = true), 0)
        add(
            tv(
                "اكتب الرسالة مرة واحدة. {{name}} بيتحوّل لاسم العميل، {{phone}} لرقمه.",
                13f, color = MUTED
            )
        )
        val messageField = field("نص الرسالة…", settings.draftMessage, lines = 6)
        add(messageField, 10)

        val previewName = CampaignPlanner
            .plan(contacts, Channel.WHATSAPP_MANUAL)
            .eligible.firstOrNull()?.displayName ?: "أحمد"
        val previewBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = rounded(CARD, 18, LINE)
        }
        previewBox.addView(tv("معاينة الرسالة", 12f, color = MUTED))
        val previewText = tv("", 14f)
        previewBox.addView(previewText)
        fun refreshPreview() {
            val template = messageField.text.toString()
            previewText.text = if (template.isBlank()) {
                "لسه مفيش رسالة"
            } else {
                MessageTemplate.render(template, Contact(name = previewName, phone = "", optIn = true))
            }
        }
        refreshPreview()
        messageField.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = refreshPreview()
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        })
        add(previewBox, 10)

        val skipPrevious = CheckBox(this).apply {
            text = "متكلمش مع اللي اتبعتلهم رسالة قبل كده"
            setTextColor(INK)
            isChecked = true
            setOnCheckedChangeListener { _, _ ->
                settings.draftMessage = messageField.text.toString()
                showTab(TAB_CAMPAIGN)
            }
        }
        add(skipPrevious, 8)

        val exclude = contacts.filter { it.lastSentAt > 0L }.map { it.id }.toSet()
        val plan = CampaignPlanner.plan(contacts, Channel.WHATSAPP_MANUAL, exclude)
        add(
            tv(
                "هيتبعت لـ ${plan.eligible.size} من ${contacts.size} • هيتخطى ${plan.skipped.size}",
                13f, bold = true
            ),
            10
        )

        add(btn("ابدأ الحملة", primary = true, big = true).apply {
            setOnClickListener { startCampaign(messageField.text.toString(), skipPrevious.isChecked) }
        }, 12)

        if (last != null && last.total > 0) {
            add(
                card(
                    "آخر حملة",
                    "أرسلت ${last.sentCount} من ${last.total}",
                    "بدأت ${ContactCodec.stamp(last.createdAt)}"
                ),
                20
            )
            add(btn("📄 تصدير تقرير آخر حملة").apply {
                setOnClickListener { exportLauncher.launch("bright-bulk-report.csv") }
            })
        }
    }

    private fun campaignRunning(active: ManualQueue) {
        add(tv("حملة واتساب", 24f, bold = true), 0)
        add(card("التقدّم", "أرسلت ${active.sentCount} من ${active.total}", "باقي ${active.remaining}"))

        val item = active.current()
        if (item == null) {
            add(btn("ابدأ حملة جديدة").apply {
                setOnClickListener {
                    queue = null
                    queueRepo.clear()
                    showTab(TAB_CAMPAIGN)
                }
            })
            return
        }
        val contact = Contact(name = item.name, phone = item.phone, optIn = true)
        val text = MessageTemplate.render(active.message, contact)

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = rounded(CARD, 18, LINE)
        }
        box.addView(tv("رقم ${active.position} من ${active.total}", 12f, color = MUTED))
        box.addView(tv(item.name, 19f, bold = true))
        box.addView(tv(item.phone, 13f, color = MUTED))
        box.addView(tv(text, 14f).apply { setPadding(dp(3), dp(10), dp(3), dp(3)) })
        add(box, 10)

        val confirming = awaitingConfirm && confirmContactId == item.contactId
        if (confirming) {
            add(tv("رجعت من واتساب — أكّد إنك بعت", 14f, bold = true, color = GREEN_LIGHT), 12)
            add(btn("✓ تم الإرسال — التالي", primary = true, big = true).apply {
                setOnClickListener { markCurrentSent() }
            }, 8)
            row(
                btn("لسه مبعتش").apply {
                    setOnClickListener {
                        awaitingConfirm = false
                        confirmContactId = null
                        showTab(TAB_CAMPAIGN)
                    }
                },
                btn("تخطي").apply { setOnClickListener { skipCurrent() } }
            )
        } else {
            add(btn("افتح واتساب — الرسالة جاهزة", primary = true, big = true).apply {
                setOnClickListener { openCurrent() }
            }, 12)
            row(
                btn("تخطي").apply { setOnClickListener { skipCurrent() } },
                btn("إيقاف مؤقت").apply { setOnClickListener { pauseCampaign() } }
            )
        }

        add(btn("✏️ تعديل رسالة الحملة").apply { setOnClickListener { editQueueMessage() } }, 14)
        add(btn("📄 تصدير التقرير").apply {
            setOnClickListener { exportLauncher.launch("bright-bulk-report.csv") }
        })

        val done = active.items.filter { it.isDone }.takeLast(4).reversed()
        if (done.isNotEmpty()) {
            add(tv("آخر اللي اتعمل", 13f, bold = true), 18)
            done.forEach { doneItem ->
                add(
                    tv(
                        (if (doneItem.state == QueueItemState.SENT) "✓ " else "↷ ") +
                            doneItem.name + " — " + doneItem.state.labelAr,
                        12f, color = MUTED
                    ),
                    2
                )
            }
        }
    }

    // ---------- queue actions ----------

    private fun startCampaign(message: String, skipPrevious: Boolean) {
        val text = message.trim()
        if (text.isBlank()) {
            toast("اكتب الرسالة الأول")
            return
        }
        val unknown = MessageTemplate.unknownPlaceholders(text)
        if (unknown.isNotEmpty()) {
            toast("متغيرات مش معروفة: ${unknown.joinToString()} — المتاح {{name}} و {{phone}}")
            return
        }
        val exclude = if (skipPrevious) {
            contacts.filter { it.lastSentAt > 0L }.map { it.id }.toSet()
        } else {
            emptySet()
        }
        val plan = CampaignPlanner.plan(contacts, Channel.WHATSAPP_MANUAL, exclude)
        if (plan.eligible.isEmpty()) {
            toast("مفيش عملاء مؤهلين — سجّل الموافقة وتأكد إن فيه أرقام صالحة")
            return
        }
        val newQueue = ManualQueue.build(plan.eligible, text)
        queue = newQueue
        queueRepo.save(newQueue)
        settings.draftMessage = text
        awaitingConfirm = false
        confirmContactId = null
        showTab(TAB_CAMPAIGN)
        toast("الحملة بدأت — ${plan.eligible.size} عميل")
    }

    private fun openCurrent() {
        val active = queue ?: return
        val item = active.current() ?: return
        if (!PhoneNormalizer.isValid(item.phone)) {
            toast("رقم ${item.name} غير صالح — اتخطاه")
            return
        }
        val contact = Contact(name = item.name, phone = item.phone, optIn = true)
        val text = MessageTemplate.render(active.message, contact)
        if (openWhatsApp(item.phone, text)) {
            awaitingConfirm = true
            confirmContactId = item.contactId
            showTab(TAB_CAMPAIGN)
            toast("واتساب اتفتح — ابعت الرسالة وارجع للتطبيق")
        } else {
            toast("مقدرتش أفتح واتساب — تأكد إنه متثبت")
        }
    }

    private fun openWhatsApp(phone: String, text: String): Boolean {
        val uri = Uri.parse("https://wa.me/$phone?text=${Uri.encode(text)}")
        for (pkg in listOf("com.whatsapp", "com.whatsapp.w4b")) {
            val intent = Intent(Intent.ACTION_VIEW, uri).setPackage(pkg)
            if (intent.resolveActivity(packageManager) != null) {
                if (runCatching { startActivity(intent); true }.getOrDefault(false)) return true
            }
        }
        return runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
            true
        }.getOrDefault(false)
    }

    private fun markCurrentSent() {
        val active = queue ?: return
        val item = active.current() ?: return
        val now = System.currentTimeMillis()
        val updated = active.markCurrent(QueueItemState.SENT, "تم الإرسال يدويًا", now)
        applyQueue(updated)
        markContactSent(item.contactId, now)
        awaitingConfirm = false
        confirmContactId = null
        showTab(TAB_CAMPAIGN)
        if (updated.isFinished) {
            toast("خلصت الحملة — أرسلت ${updated.sentCount} من ${updated.total}")
        }
    }

    private fun skipCurrent() {
        val active = queue ?: return
        val item = active.current() ?: return
        val updated = active.markCurrent(QueueItemState.SKIPPED, "اتخطى")
        applyQueue(updated)
        awaitingConfirm = false
        confirmContactId = null
        showTab(TAB_CAMPAIGN)
        if (updated.isFinished) toast("خلصت الحملة — ${updated.sentCount} أرسلت، ${updated.skippedCount} اتخطى")
        else toast("اتخطى ${item.name}")
    }

    private fun pauseCampaign() {
        awaitingConfirm = false
        confirmContactId = null
        queue?.let { queueRepo.save(it) }
        showTab(TAB_HOME)
        toast("اتحفظ — هتكمل من نفس المكان")
    }

    private fun editQueueMessage() {
        val active = queue ?: return
        val editor = field("نص الرسالة", active.message, lines = 6)
        AlertDialog.Builder(this)
            .setTitle("رسالة الحملة")
            .setView(editor)
            .setNegativeButton("إلغاء", null)
            .setPositiveButton("حفظ") { _, _ ->
                val text = editor.text.toString().trim()
                if (text.isBlank()) {
                    toast("الرسالة فاضية")
                    return@setPositiveButton
                }
                val updated = active.withMessage(text)
                applyQueue(updated)
                settings.draftMessage = text
                showTab(TAB_CAMPAIGN)
            }
            .show()
    }

    private fun applyQueue(updated: ManualQueue) {
        queue = updated
        queueRepo.save(updated)
        results = updated.toResults()
        contactRepo.saveResults(results)
    }

    private fun markContactSent(contactId: String, at: Long) {
        val index = contacts.indexOfFirst { it.id == contactId }
        if (index < 0) return
        contacts[index] = contacts[index].copy(lastSentAt = at)
        contactRepo.saveContacts(contacts)
    }

    private fun exportReport(uri: Uri) {
        io.execute {
            val active = queue
            val csv = if (active != null) ContactCodec.queueToCsv(active) else ContactCodec.resultsToCsv(results)
            val ok = runCatching {
                contentResolver.openOutputStream(uri)?.use {
                    it.write(csv.toByteArray(StandardCharsets.UTF_8))
                }
                true
            }.getOrDefault(false)
            toast(if (ok) "التقرير اتصدّر" else "مقدرتش أصدّر التقرير")
        }
    }

    // ---------- telegram ----------

    private fun telegramSection() {
        add(tv("تيليجرام (اختياري)", 17f, bold = true), 24)
        add(
            tv(
                "للموافقين اللي كلّموا البوت الأول بس — تيليجرام مش بيسمح بمراسلة من لم يبدأ محادثة.",
                12f, color = MUTED
            )
        )
        if (!settings.hasTelegramToken) {
            add(btn("ضبط توكن تيليجرام").apply { setOnClickListener { showTab(TAB_SETTINGS) } }, 8)
            return
        }
        add(tv("التوكن محفوظ ✓", 13f, color = GREEN_LIGHT), 6)
        val progress = tv("", 13f, bold = true)
        val log = tv("", 12f, color = MUTED)
        add(progress, 6)
        add(log, 2)
        add(btn("إرسال تيليجرام للموافقين").apply {
            setOnClickListener { startTelegramCampaign(progress, log) }
        }, 8)
        row(
            btn("إيقاف مؤقت / استئناف").apply {
                setOnClickListener {
                    val current = engine
                    when {
                        current == null || !current.isRunning -> toast("مفيش حملة تيليجرام شغالة")
                        current.isPaused -> {
                            current.resume()
                            progress.text = "▶ رجع يكمل"
                        }
                        else -> {
                            current.pause()
                            progress.text = "⏸ وقف مؤقت"
                        }
                    }
                }
            },
            btn("إيقاف نهائي").apply { setOnClickListener { engine?.stop() } }
        )
    }

    private fun startTelegramCampaign(progress: TextView, log: TextView) {
        val message = settings.draftMessage.ifBlank { queue?.message ?: "" }
        if (message.isBlank()) {
            toast("اكتب الرسالة في شاشة الحملة الأول")
            return
        }
        val plan = CampaignPlanner.plan(contacts, Channel.TELEGRAM)
        if (plan.eligible.isEmpty()) {
            toast("مفيش عملاء عندهم Telegram Chat ID وموافقين")
            return
        }
        val config = CampaignConfig(
            channel = Channel.TELEGRAM,
            messageTemplate = message,
            delayMs = settings.delaySeconds * 1000L
        )
        val api = TelegramApi(settings.telegramToken)
        val sender: (Contact, String) -> ApiResult = { contact, text ->
            api.sendMessage(contact.telegramChatId, text)
        }
        progress.text = "بدأت: 0 / ${plan.eligible.size}"
        log.text = ""
        engine = CampaignEngine(config, sender, object : CampaignEngine.Listener {
            override fun onProgress(done: Int, total: Int, sent: Int, failed: Int) {
                runOnUiThread { progress.text = "📤 $done / $total — ✓ $sent — ✗ $failed" }
            }

            override fun onRecipient(result: RecipientResult) {
                runOnUiThread {
                    val mark = if (result.state == RecipientState.SENT) "✓" else "✗"
                    log.text = ("$mark ${result.contact.displayName}: ${result.detail}\n" + log.text)
                        .lines().take(10).joinToString("\n")
                }
            }

            override fun onFinished(finished: List<RecipientResult>, stopped: Boolean) {
                results = finished
                contactRepo.saveResults(finished)
                runOnUiThread {
                    val sent = finished.count { it.state == RecipientState.SENT }
                    progress.text = if (stopped) "⏹ وقفت — تم $sent" else "🏁 خلصت — تم $sent"
                }
            }
        }).also { it.start(plan.eligible) }
    }

    // ---------- settings ----------

    private fun settingsTab() {
        add(tv("الإعدادات", 24f, bold = true), 0)
        add(
            tv(
                "كل حاجة على الموبايل بس: مفيش سيرفر، مفيش حساب، ومفيش أي خدمة مدفوعة.",
                13f, color = MUTED
            )
        )

        add(tv("Telegram Bot API", 17f, bold = true), 16)
        add(
            tv(
                "اختياري: أنشئ بوت من @BotFather وخد التوكن. البوت بيراسل بس اللي بدأ محادثة معاه.",
                12f, color = MUTED
            )
        )
        val telegramToken = field(
            if (settings.hasTelegramToken) "التوكن محفوظ ✓ — اكتب جديد للاستبدال" else "Bot Token",
            password = true
        )
        add(telegramToken, 6)
        add(btn("💾 حفظ التوكن").apply {
            setOnClickListener {
                val value = telegramToken.text.toString().trim()
                if (value.isBlank()) {
                    toast("اكتب التوكن الأول")
                } else {
                    settings.telegramToken = value
                    toast("اتحفظ مشفّر")
                    showTab(TAB_SETTINGS)
                }
            }
        })
        add(btn("🔎 اختبار الاتصال").apply {
            setOnClickListener {
                val token = telegramToken.text.toString().trim().ifBlank { settings.telegramToken }
                testApi { TelegramApi(token).testConnection() }
            }
        })
        if (settings.hasTelegramToken) {
            add(btn("حذف التوكن").apply {
                setOnClickListener {
                    settings.telegramToken = ""
                    showTab(TAB_SETTINGS)
                }
            })
        }

        add(tv("الفاصل بين رسائل تيليجرام (ثواني)", 14f, bold = true), 18)
        val delayField = field("5", settings.delaySeconds.toString())
        add(delayField, 4)
        add(btn("حفظ الفاصل").apply {
            setOnClickListener {
                settings.delaySeconds = delayField.text.toString().toIntOrNull() ?: 5
                toast("اتحفظ")
                showTab(TAB_SETTINGS)
            }
        })

        add(tv("إمكانية الوصول", 17f, bold = true), 20)
        add(
            tv(
                "خدمة اختيارية للتنقل بس؛ مش بتقرأ الشاشة ومش بتضغط إرسال.",
                12f, color = MUTED
            )
        )
        add(btn("فتح إعدادات إمكانية الوصول").apply {
            setOnClickListener {
                runCatching { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            }
        }, 6)

        add(tv("البيانات", 17f, bold = true), 20)
        add(btn("مسح الحملة الحالية").apply {
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("مسح الحملة")
                    .setMessage("هيتشال سجل الحملة الحالية. العملاء هيفضلوا زي ما هُم.")
                    .setNegativeButton("إلغاء", null)
                    .setPositiveButton("مسح") { _, _ ->
                        queue = null
                        queueRepo.clear()
                        results = emptyList()
                        contactRepo.saveResults(results)
                        showTab(TAB_SETTINGS)
                    }
                    .show()
            }
        }, 8)
        add(btn("مسح كل العملاء").apply {
            setOnClickListener { confirmClearContacts() }
        })

        add(tv("Bright Bulk 3.0 — برايت للخيوط", 12f, color = MUTED), 22)
    }

    private fun testApi(call: () -> ApiResult) {
        statusPill.text = "● جاري الاختبار"
        io.execute {
            val result = runCatching(call).getOrElse { ApiResult.Failure(it.message ?: "خطأ") }
            runOnUiThread {
                statusPill.text = "● جاهز"
                when (result) {
                    is ApiResult.Success -> toast("✓ ${result.detail}")
                    is ApiResult.Failure -> toast("✗ ${result.message}")
                }
            }
        }
    }

    private companion object {
        const val TAB_HOME = "الرئيسية"
        const val TAB_CONTACTS = "العملاء"
        const val TAB_CAMPAIGN = "الحملة"
        const val TAB_SETTINGS = "الإعدادات"

        const val FILTER_ALL = 0
        const val FILTER_OPTED_IN = 1
        const val FILTER_NO_CONSENT = 2

        const val CONTACTS_PAGE = 60

        val BG = Color.rgb(12, 13, 15)
        val HEADER = Color.rgb(20, 21, 24)
        val CARD = Color.rgb(31, 34, 39)
        val LINE = Color.rgb(70, 76, 85)
        val INK = Color.rgb(240, 242, 245)
        val MUTED = Color.rgb(160, 166, 175)
        val GREEN = Color.rgb(10, 140, 90)
        val GREEN_LIGHT = Color.rgb(80, 220, 160)
    }
}
