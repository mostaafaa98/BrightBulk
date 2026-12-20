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
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.brightbulk.app.R
import com.brightbulk.app.campaign.CampaignEngine
import com.brightbulk.app.data.ContactCodec
import com.brightbulk.app.data.ContactRepository
import com.brightbulk.app.data.SettingsRepository
import com.brightbulk.app.domain.CampaignConfig
import com.brightbulk.app.domain.CampaignPlanner
import com.brightbulk.app.domain.Channel
import com.brightbulk.app.domain.Contact
import com.brightbulk.app.domain.CsvParser
import com.brightbulk.app.domain.MessageTemplate
import com.brightbulk.app.domain.PhoneNormalizer
import com.brightbulk.app.domain.RecipientResult
import com.brightbulk.app.domain.RecipientState
import com.brightbulk.app.network.ApiResult
import com.brightbulk.app.network.TelegramApi
import com.brightbulk.app.network.WhatsAppCloudApi
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors

/**
 * Bright Bulk — campaign manager for Bright.
 *
 * Automated sending happens only through official APIs (Telegram Bot API,
 * WhatsApp Business Cloud API) and only to contacts with recorded opt-in.
 * The manual WhatsApp mode merely opens the chat; the user sends and
 * confirms each message personally.
 */
class MainActivity : ComponentActivity() {

    private lateinit var contactRepo: ContactRepository
    private lateinit var settings: SettingsRepository
    private val contacts = mutableListOf<Contact>()
    private var results: List<RecipientResult> = emptyList()
    private var engine: CampaignEngine? = null
    private val io = Executors.newCachedThreadPool()

    private lateinit var content: LinearLayout
    private lateinit var nav: LinearLayout
    private lateinit var statusPill: TextView
    private var currentTab = "الرئيسية"

    // Manual WhatsApp queue state
    private var manualQueue: List<Contact> = emptyList()
    private var manualIndex = 0
    private var manualMessage = ""
    private val manualResults = mutableListOf<RecipientResult>()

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
        settings = SettingsRepository(this)
        contacts.addAll(contactRepo.loadContacts())
        results = contactRepo.loadResults()
        buildShell()
        showTab("الرئيسية")
    }

    override fun onDestroy() {
        engine?.shutdown()
        io.shutdownNow()
        super.onDestroy()
    }

    // ---------- shell / design helpers ----------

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

    private fun btn(text: String, primary: Boolean = false) = TextView(this).apply {
        this.text = text
        textSize = 14f
        gravity = Gravity.CENTER
        setTextColor(if (primary) Color.WHITE else INK)
        typeface = Typeface.DEFAULT_BOLD
        background = rounded(if (primary) GREEN else CARD, 16, if (primary) GREEN else LINE)
        setPadding(dp(12), dp(11), dp(12), dp(11))
        isClickable = true
        isFocusable = true
        minHeight = dp(50)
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
        brand.addView(tv("مدير حملات برايت • APIs رسمية فقط", 12f, color = MUTED))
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
            setPadding(dp(16), dp(14), dp(16), dp(24))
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
        listOf("الرئيسية" to "⌂", "العملاء" to "♙", "الحملة" to "✦", "الإعدادات" to "⚙")
            .forEach { (label, icon) ->
                val selected = label == currentTab
                val item = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    background = rounded(if (selected) CARD else Color.TRANSPARENT, 16)
                    setOnClickListener { showTab(label) }
                }
                item.addView(tv(icon, 18f, bold = true, color = if (selected) INK else MUTED)
                    .apply { gravity = Gravity.CENTER })
                item.addView(tv(label, 10f, bold = selected, color = if (selected) INK else MUTED)
                    .apply { gravity = Gravity.CENTER })
                nav.addView(item, LinearLayout.LayoutParams(0, -1, 1f))
            }
    }

    private fun showTab(tab: String) {
        currentTab = tab
        buildNav()
        content.removeAllViews()
        when (tab) {
            "الرئيسية" -> dashboard()
            "العملاء" -> contactsTab()
            "الحملة" -> campaignTab()
            else -> settingsTab()
        }
    }

    private fun card(title: String, value: String) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = rounded(CARD, 18, LINE)
        }
        box.addView(tv(title, 13f, color = MUTED))
        box.addView(tv(value, 23f, bold = true))
        add(box)
    }

    private fun toast(message: String) = runOnUiThread {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    // ---------- dashboard ----------

    private fun dashboard() {
        add(tv("لوحة التحكم", 24f, bold = true), 0)
        add(tv("إدارة العملاء والحملات من مكان واحد — إرسال للموافقين فقط (opt-in) وعبر APIs رسمية.", 13f, color = MUTED))
        val optedIn = contacts.count { it.optIn }
        val sent = results.count { it.state == RecipientState.SENT }
        val failed = results.count { it.state == RecipientState.FAILED }
        card("إجمالي العملاء", contacts.size.toString())
        card("موافقون على الاستلام (opt-in)", optedIn.toString())
        card("بدون موافقة — لن يتم مراسلتهم", (contacts.size - optedIn).toString())
        card("آخر حملة: تم الإرسال", sent.toString())
        card("آخر حملة: فشل", failed.toString())
        card(
            "حالة القنوات",
            "Telegram: ${if (settings.hasTelegramToken) "مُعدّ" else "غير مُعدّ"} • " +
                "WhatsApp Cloud: ${if (settings.hasWhatsAppToken && settings.whatsAppPhoneNumberId.isNotBlank()) "مُعدّ" else "غير مُعدّ"}"
        )
        add(btn("استيراد عملاء", primary = true).apply { setOnClickListener { showTab("العملاء") } }, 14)
        add(btn("إنشاء حملة").apply { setOnClickListener { showTab("الحملة") } })
    }

    // ---------- contacts ----------

    private fun contactsTab() {
        add(tv("العملاء", 24f, bold = true), 0)
        add(tv("CSV بالأعمدة: name, phone, telegram_chat_id, opt_in, tags — أو الصق قائمة أرقام.", 13f, color = MUTED))
        add(btn("📂 استيراد CSV / TXT", primary = true).apply {
            setOnClickListener { importLauncher.launch(arrayOf("text/*", "*/*")) }
        }, 12)
        add(btn("📋 لصق قائمة / إضافة يدوية").apply { setOnClickListener { pasteDialog() } })
        add(btn("👥 إضافة من جهات اتصال الهاتف").apply {
            setOnClickListener {
                if (checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
                    pickDeviceContacts()
                } else {
                    contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                }
            }
        })
        val optedIn = contacts.count { it.optIn }
        add(tv("إجمالي: ${contacts.size} • موافقون: $optedIn • بدون موافقة: ${contacts.size - optedIn}", 14f, bold = true), 14)
        add(tv("اضغط على عميل لتبديل حالة الموافقة، واضغط مطوّلًا لحذفه.", 12f, color = MUTED))
        contacts.take(200).forEach { contact ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = rounded(CARD, 14, LINE)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                setOnClickListener { toggleOptIn(contact) }
                setOnLongClickListener { confirmDelete(contact); true }
            }
            val info = tv(
                "${contact.displayName}\n${contact.phone.ifBlank { "Telegram: " + contact.telegramChatId }}",
                14f
            )
            row.addView(info, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(tv(if (contact.optIn) "✓ موافق" else "✗ بدون موافقة", 12f, bold = true,
                color = if (contact.optIn) GREEN_LIGHT else MUTED))
            add(row, 6)
        }
        if (contacts.size > 200) add(tv("يتم عرض أول 200 عميل فقط.", 12f, color = MUTED))
        if (contacts.isNotEmpty()) {
            add(btn("🗑 مسح كل العملاء").apply { setOnClickListener { confirmClearContacts() } }, 14)
        }
    }

    private fun toggleOptIn(contact: Contact) {
        val index = contacts.indexOfFirst { it.id == contact.id }
        if (index < 0) return
        contacts[index] = contact.copy(optIn = !contact.optIn)
        contactRepo.saveContacts(contacts)
        showTab("العملاء")
    }

    private fun confirmDelete(contact: Contact) {
        AlertDialog.Builder(this)
            .setTitle("حذف عميل")
            .setMessage("حذف ${contact.displayName}؟")
            .setNegativeButton("إلغاء", null)
            .setPositiveButton("حذف") { _, _ ->
                contacts.removeAll { it.id == contact.id }
                contactRepo.saveContacts(contacts)
                showTab("العملاء")
            }
            .show()
    }

    private fun confirmClearContacts() {
        AlertDialog.Builder(this)
            .setTitle("مسح العملاء")
            .setMessage("هل تريد حذف كل العملاء المحفوظين؟")
            .setNegativeButton("إلغاء", null)
            .setPositiveButton("مسح") { _, _ ->
                contacts.clear()
                contactRepo.saveContacts(contacts)
                showTab("العملاء")
            }
            .show()
    }

    private fun pasteDialog() {
        val box = field("أحمد, 201012345678\nمحمد, 201155555555\nأو رقم في كل سطر", lines = 8)
        val consent = CheckBox(this).apply {
            text = "كل هؤلاء العملاء وافقوا على استلام رسائلنا (opt-in)"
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
                val report = CsvParser.parse(box.text.toString(), defaultOptIn = consent.isChecked, source = "manual")
                mergeImported(report.contacts)
                toast("تمت إضافة ${report.imported} — غير صالح: ${report.invalidRows} — مكرر: ${report.duplicateRows}")
                showTab("العملاء")
            }
            .show()
    }

    private fun importFromUri(uri: Uri) {
        io.execute {
            val text = runCatching {
                contentResolver.openInputStream(uri)?.use { it.readBytes().toString(StandardCharsets.UTF_8) }
            }.getOrNull()
            runOnUiThread {
                if (text.isNullOrBlank()) {
                    toast("تعذر قراءة الملف أو أنه فارغ")
                    return@runOnUiThread
                }
                val name = queryDisplayName(uri)
                // Parse without assuming consent; ask only if the file itself
                // carries no opt-in column.
                val probe = CsvParser.parse(text, defaultOptIn = false, source = name)
                if (probe.imported == 0) {
                    toast("لم يتم العثور على أرقام صالحة في الملف")
                    return@runOnUiThread
                }
                if (probe.optedIn > 0) {
                    finishImport(probe.contacts, probe)
                } else {
                    AlertDialog.Builder(this)
                        .setTitle("موافقة العملاء (opt-in)")
                        .setMessage(
                            "الملف لا يحتوي عمود موافقة. هل وافق هؤلاء العملاء (${probe.imported}) " +
                                "على استلام رسائل تسويقية من برايت؟\n\n" +
                                "بدون موافقة لن يتم مراسلتهم، ويمكنك تفعيل الموافقة لاحقًا لكل عميل."
                        )
                        .setNegativeButton("لا — استيراد بدون موافقة") { _, _ ->
                            finishImport(probe.contacts, probe)
                        }
                        .setPositiveButton("نعم — كلهم موافقون") { _, _ ->
                            val withConsent = CsvParser.parse(text, defaultOptIn = true, source = name)
                            finishImport(withConsent.contacts, withConsent)
                        }
                        .show()
                }
            }
        }
    }

    private fun finishImport(imported: List<Contact>, report: com.brightbulk.app.domain.ImportReport) {
        val before = contacts.size
        mergeImported(imported)
        toast(
            "تم الاستيراد: ${contacts.size - before} جديد من ${report.imported} " +
                "(غير صالح: ${report.invalidRows}، مكرر: ${report.duplicateRows})"
        )
        showTab("العملاء")
    }

    private fun mergeImported(imported: List<Contact>) {
        val byId = contacts.associateBy { it.id }.toMutableMap()
        for (contact in imported) {
            val existing = byId[contact.id]
            byId[contact.id] = if (existing == null) contact else existing.copy(
                name = existing.name.ifBlank { contact.name },
                telegramChatId = existing.telegramChatId.ifBlank { contact.telegramChatId },
                optIn = existing.optIn || contact.optIn,
                tags = existing.tags.ifBlank { contact.tags }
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
                            found.add(Contact(name, phone, optIn = false, source = "device-contacts"))
                        }
                    }
                }
            }
            runOnUiThread {
                if (found.isEmpty()) {
                    toast("لا توجد جهات اتصال بأرقام صالحة")
                    return@runOnUiThread
                }
                val labels = found.map { "${it.displayName}\n${it.phone}" }.toTypedArray()
                val checked = BooleanArray(found.size)
                AlertDialog.Builder(this)
                    .setTitle("اختر جهات الاتصال (بدون موافقة افتراضيًا)")
                    .setMultiChoiceItems(labels, checked) { _, which, isChecked -> checked[which] = isChecked }
                    .setNegativeButton("إلغاء", null)
                    .setPositiveButton("إضافة المحدد") { _, _ ->
                        val selected = found.filterIndexed { i, _ -> checked[i] }
                        mergeImported(selected)
                        toast("تمت إضافة ${selected.size} جهة اتصال — فعّل الموافقة لمن وافق فقط")
                        showTab("العملاء")
                    }
                    .show()
            }
        }
    }

    private fun queryDisplayName(uri: Uri): String = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: "ملف مستورد"

    // ---------- campaign ----------

    private fun campaignTab() {
        add(tv("إنشاء حملة", 24f, bold = true), 0)
        add(tv("الإرسال التلقائي عبر APIs رسمية فقط، وللعملاء الموافقين فقط، مع تأخير بين الرسائل.", 13f, color = MUTED))

        add(tv("القناة", 13f, bold = true), 12)
        val channels = Channel.values().toList()
        val channelSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                channels.map { it.labelAr }
            )
            setSelection(channels.indexOf(settings.channel).coerceAtLeast(0))
        }
        add(channelSpinner, 4)

        add(tv("الرسالة — استخدم {{name}} لاسم العميل", 13f, bold = true), 12)
        val messageField = field("نص الرسالة…", settings.draftMessage, lines = 6)
        add(messageField, 4)

        add(tv("قالب WhatsApp المعتمد (لأول تواصل خارج نافذة 24 ساعة) — اتركه فارغًا للنص الحر داخل النافذة", 12f, color = MUTED), 10)
        val templateField = field("اسم القالب، مثال: bright_offer", settings.whatsAppTemplateName)
        add(templateField, 4)

        add(tv("التأخير بين الرسائل", 13f, bold = true), 12)
        val delayValues = listOf(1, 2, 5, 10, 15, 30, 60)
        val delaySpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                delayValues.map { "$it ثانية" }
            )
            setSelection(delayValues.indexOf(settings.delaySeconds).coerceAtLeast(0))
        }
        add(delaySpinner, 4)

        val progress = tv("جاهز", 14f, bold = true)
        add(progress, 14)
        val log = tv("", 12f, color = MUTED)
        add(log, 2)

        fun selectedChannel() = channels[channelSpinner.selectedItemPosition]
        fun persistDraft() {
            settings.channel = selectedChannel()
            settings.draftMessage = messageField.text.toString()
            settings.whatsAppTemplateName = templateField.text.toString()
            settings.delaySeconds = delayValues[delaySpinner.selectedItemPosition]
        }

        val startBtn = btn("🚀 بدء الحملة", primary = true)
        val pauseBtn = btn("⏸ إيقاف مؤقت / استئناف")
        val stopBtn = btn("⛔ إيقاف نهائي")
        add(startBtn, 12); add(pauseBtn); add(stopBtn)

        startBtn.setOnClickListener {
            persistDraft()
            val channel = selectedChannel()
            val message = messageField.text.toString()
            if (message.isBlank() && templateField.text.isBlank()) {
                toast("اكتب الرسالة أو اسم القالب أولًا")
                return@setOnClickListener
            }
            val unknown = MessageTemplate.unknownPlaceholders(message)
            if (unknown.isNotEmpty()) {
                toast("متغيرات غير معروفة: ${unknown.joinToString()} — المتاح {{name}} و {{phone}}")
                return@setOnClickListener
            }
            val configError = when (channel) {
                Channel.TELEGRAM ->
                    if (settings.hasTelegramToken) null else "أدخل Telegram Bot Token من الإعدادات أولًا"
                Channel.WHATSAPP_CLOUD ->
                    if (settings.hasWhatsAppToken && settings.whatsAppPhoneNumberId.isNotBlank()) null
                    else "أدخل بيانات WhatsApp Cloud API من الإعدادات أولًا"
                Channel.WHATSAPP_MANUAL -> null
            }
            if (configError != null) {
                toast(configError)
                return@setOnClickListener
            }
            val plan = CampaignPlanner.plan(contacts, channel)
            if (plan.eligible.isEmpty()) {
                toast("لا يوجد عملاء مؤهلون — تأكد من الموافقة (opt-in) وبيانات القناة")
                return@setOnClickListener
            }
            AlertDialog.Builder(this)
                .setTitle("مراجعة قبل الإرسال")
                .setMessage(
                    "القناة: ${channel.labelAr}\n" +
                        "سيتم الإرسال إلى: ${plan.eligible.size} عميل موافق\n" +
                        "سيتم تخطي: ${plan.skipped.size} (بدون موافقة/بيانات ناقصة/مكرر)\n" +
                        "التأخير بين الرسائل: ${settings.delaySeconds} ثانية"
                )
                .setNegativeButton("إلغاء", null)
                .setPositiveButton("بدء الإرسال") { _, _ ->
                    if (channel == Channel.WHATSAPP_MANUAL) {
                        startManualQueue(plan.eligible, message, progress)
                    } else {
                        startApiCampaign(channel, plan.eligible, message, progress, log, startBtn)
                    }
                }
                .show()
        }
        pauseBtn.setOnClickListener {
            val current = engine
            when {
                current == null || !current.isRunning -> toast("لا توجد حملة تعمل")
                current.isPaused -> { current.resume(); progress.text = "▶ تم الاستئناف" }
                else -> { current.pause(); progress.text = "⏸ إيقاف مؤقت" }
            }
        }
        stopBtn.setOnClickListener {
            engine?.stop()
            progress.text = "⛔ جارٍ الإيقاف…"
        }

        // Manual queue controls (visible always; harmless when idle)
        add(tv("الوضع اليدوي (WhatsApp)", 16f, bold = true), 18)
        add(tv("يفتح محادثة العميل التالي، وأنت ترسل وتؤكد بنفسك.", 12f, color = MUTED))
        val manualNext = btn("➡️ فتح العميل التالي")
        val manualSent = btn("✓ أرسلت — التالي")
        val manualSkip = btn("تخطي هذا العميل")
        add(manualNext, 8); add(manualSent); add(manualSkip)
        manualNext.setOnClickListener { openManualCustomer(progress) }
        manualSent.setOnClickListener { advanceManual(sent = true, progress) }
        manualSkip.setOnClickListener { advanceManual(sent = false, progress) }

        add(tv("تقرير آخر حملة", 16f, bold = true), 18)
        val sent = results.count { it.state == RecipientState.SENT }
        val failed = results.count { it.state == RecipientState.FAILED }
        val skipped = results.count { it.state == RecipientState.SKIPPED }
        add(tv("تم: $sent • فشل: $failed • تخطي: $skipped • الإجمالي: ${results.size}", 13f, color = MUTED))
        add(btn("📄 تصدير التقرير CSV").apply {
            setOnClickListener {
                if (results.isEmpty()) toast("لا يوجد تقرير بعد")
                else exportLauncher.launch("bright-bulk-report.csv")
            }
        }, 8)
    }

    private fun startApiCampaign(
        channel: Channel,
        eligible: List<Contact>,
        message: String,
        progress: TextView,
        log: TextView,
        startBtn: TextView
    ) {
        val config = CampaignConfig(
            channel = channel,
            messageTemplate = message,
            delayMs = settings.delaySeconds * 1000L,
            whatsAppTemplateName = settings.whatsAppTemplateName,
            whatsAppTemplateLanguage = settings.whatsAppTemplateLanguage
        )
        val sender: (Contact, String) -> ApiResult = when (channel) {
            Channel.TELEGRAM -> {
                val api = TelegramApi(settings.telegramToken)
                ({ contact, text -> api.sendMessage(contact.telegramChatId, text) })
            }
            Channel.WHATSAPP_CLOUD -> {
                val api = WhatsAppCloudApi(settings.whatsAppPhoneNumberId, settings.whatsAppToken)
                ({ contact, text ->
                    if (config.whatsAppTemplateName.isNotBlank()) {
                        api.sendTemplate(
                            contact.phone, config.whatsAppTemplateName,
                            config.whatsAppTemplateLanguage, listOf(contact.displayName)
                        )
                    } else {
                        api.sendText(contact.phone, text)
                    }
                })
            }
            Channel.WHATSAPP_MANUAL -> ({ _, _ -> ApiResult.Failure("وضع يدوي") })
        }

        val collected = mutableListOf<RecipientResult>()
        startBtn.isEnabled = false
        startBtn.alpha = 0.5f
        statusPill.text = "● جارٍ الإرسال"
        progress.text = "بدأت الحملة: 0 / ${eligible.size}"
        log.text = ""

        engine = CampaignEngine(config, sender, object : CampaignEngine.Listener {
            override fun onProgress(done: Int, total: Int, sent: Int, failed: Int) {
                runOnUiThread { progress.text = "📤 $done / $total — ✓ $sent — ✗ $failed" }
            }

            override fun onRecipient(result: RecipientResult) {
                collected.add(result)
                runOnUiThread {
                    val mark = if (result.state == RecipientState.SENT) "✓" else "✗"
                    log.text = ("$mark ${result.contact.displayName}: ${result.detail}\n" + log.text)
                        .lines().take(12).joinToString("\n")
                }
            }

            override fun onFinished(finished: List<RecipientResult>, stopped: Boolean) {
                results = finished
                contactRepo.saveResults(finished)
                runOnUiThread {
                    startBtn.isEnabled = true
                    startBtn.alpha = 1f
                    statusPill.text = "● جاهز"
                    val sent = finished.count { it.state == RecipientState.SENT }
                    val failed = finished.count { it.state == RecipientState.FAILED }
                    progress.text = if (stopped) {
                        "⏹ أُوقفت الحملة — تم: $sent — فشل: $failed من ${eligible.size}"
                    } else {
                        "🏁 انتهت الحملة — تم: $sent — فشل: $failed"
                    }
                    toast("انتهت الحملة: تم $sent، فشل $failed")
                }
            }
        }).also { it.start(eligible) }
    }

    // ----- manual WhatsApp queue -----

    private fun startManualQueue(queue: List<Contact>, message: String, progress: TextView) {
        manualQueue = queue
        manualIndex = 0
        manualMessage = message
        manualResults.clear()
        progress.text = "وضع يدوي: ${queue.size} عميل — اضغط «فتح العميل التالي»"
        openManualCustomer(progress)
    }

    private fun openManualCustomer(progress: TextView) {
        if (manualIndex >= manualQueue.size) {
            progress.text = "لا يوجد عملاء في القائمة اليدوية — ابدأ حملة يدوية أولًا"
            return
        }
        val contact = manualQueue[manualIndex]
        val text = MessageTemplate.render(manualMessage, contact)
        val uri = Uri.parse("https://wa.me/${contact.phone}?text=${Uri.encode(text)}")
        val opened = listOf("com.whatsapp.w4b", "com.whatsapp", null).any { pkg ->
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, uri).apply { if (pkg != null) setPackage(pkg) })
                true
            }.getOrDefault(false)
        }
        progress.text = if (opened) {
            "محادثة ${contact.displayName} (${manualIndex + 1}/${manualQueue.size}) مفتوحة — أرسل ثم أكّد"
        } else {
            "تعذر فتح WhatsApp على هذا الهاتف"
        }
    }

    private fun advanceManual(sent: Boolean, progress: TextView) {
        if (manualIndex >= manualQueue.size) {
            toast("القائمة اليدوية فارغة أو انتهت")
            return
        }
        val contact = manualQueue[manualIndex]
        manualResults.add(
            RecipientResult(
                contact,
                if (sent) RecipientState.SENT else RecipientState.SKIPPED,
                if (sent) "أكّد المستخدم الإرسال يدويًا" else "تخطاه المستخدم"
            )
        )
        manualIndex++
        if (manualIndex >= manualQueue.size) {
            results = manualResults.toList()
            contactRepo.saveResults(results)
            val done = results.count { it.state == RecipientState.SENT }
            progress.text = "🏁 انتهت القائمة اليدوية — تم تأكيد: $done من ${results.size}"
            toast("انتهت الحملة اليدوية")
        } else {
            openManualCustomer(progress)
        }
    }

    private fun exportReport(uri: Uri) {
        io.execute {
            val ok = runCatching {
                contentResolver.openOutputStream(uri)?.use {
                    it.write(ContactCodec.resultsToCsv(results).toByteArray(StandardCharsets.UTF_8))
                }
                true
            }.getOrDefault(false)
            toast(if (ok) "تم تصدير التقرير" else "تعذر تصدير التقرير")
        }
    }

    // ---------- settings ----------

    private fun settingsTab() {
        add(tv("الإعدادات", 24f, bold = true), 0)
        add(tv("التوكنات تُحفظ مشفرة بمفتاح Android Keystore ولا تظهر بعد الحفظ.", 13f, color = MUTED))

        add(tv("Telegram Bot API", 17f, bold = true), 14)
        add(tv(
            "أنشئ بوتًا من @BotFather. البوت يراسل فقط من بدأ محادثة معه أو مجموعات هو عضو فيها.",
            12f, color = MUTED
        ))
        val telegramToken = field(
            if (settings.hasTelegramToken) "Bot Token محفوظ ✓ — اكتب جديدًا للاستبدال" else "Bot Token",
            password = true
        )
        add(telegramToken, 6)
        add(btn("💾 حفظ Telegram Token").apply {
            setOnClickListener {
                val value = telegramToken.text.toString().trim()
                if (value.isBlank()) toast("اكتب التوكن أولًا")
                else {
                    settings.telegramToken = value
                    telegramToken.setText("")
                    toast("تم الحفظ مشفرًا")
                    showTab("الإعدادات")
                }
            }
        })
        add(btn("🔎 اختبار اتصال Telegram").apply {
            setOnClickListener {
                val token = telegramToken.text.toString().trim().ifBlank { settings.telegramToken }
                testApi { TelegramApi(token).testConnection() }
            }
        })
        if (settings.hasTelegramToken) {
            add(btn("حذف Telegram Token").apply {
                setOnClickListener { settings.telegramToken = ""; showTab("الإعدادات") }
            })
        }

        add(tv("WhatsApp Business Cloud API", 17f, bold = true), 18)
        add(tv(
            "من Meta for Developers: أنشئ تطبيقًا، فعّل WhatsApp، وخذ Phone Number ID وAccess Token. " +
                "أول تواصل تسويقي يحتاج قالبًا معتمدًا وموافقة العميل.",
            12f, color = MUTED
        ))
        val phoneId = field("Phone Number ID", settings.whatsAppPhoneNumberId)
        add(phoneId, 6)
        val waToken = field(
            if (settings.hasWhatsAppToken) "Access Token محفوظ ✓ — اكتب جديدًا للاستبدال" else "Access Token",
            password = true
        )
        add(waToken)
        val templateLang = field("لغة القالب (ar / en)", settings.whatsAppTemplateLanguage)
        add(templateLang)
        add(btn("💾 حفظ إعدادات WhatsApp").apply {
            setOnClickListener {
                settings.whatsAppPhoneNumberId = phoneId.text.toString()
                settings.whatsAppTemplateLanguage = templateLang.text.toString()
                val token = waToken.text.toString().trim()
                if (token.isNotBlank()) settings.whatsAppToken = token
                waToken.setText("")
                toast("تم الحفظ")
                showTab("الإعدادات")
            }
        })
        add(btn("🔎 اختبار اتصال WhatsApp").apply {
            setOnClickListener {
                val token = waToken.text.toString().trim().ifBlank { settings.whatsAppToken }
                testApi { WhatsAppCloudApi(phoneId.text.toString().trim(), token).testConnection() }
            }
        })
        if (settings.hasWhatsAppToken) {
            add(btn("حذف WhatsApp Token").apply {
                setOnClickListener { settings.whatsAppToken = ""; showTab("الإعدادات") }
            })
        }

        add(tv("إمكانية الوصول", 17f, bold = true), 18)
        add(tv(
            "خدمة إمكانية الوصول اختيارية وللتنقل فقط؛ لا تضغط زر إرسال ولا تؤتمت تطبيقات المراسلة.",
            12f, color = MUTED
        ))
        add(btn("♿ فتح إعدادات إمكانية الوصول").apply {
            setOnClickListener {
                runCatching { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            }
        }, 6)

        add(tv("Bright Bulk v2.0 — برايت للخيوط", 12f, color = MUTED), 20)
    }

    private fun testApi(call: () -> ApiResult) {
        statusPill.text = "● جارٍ الاختبار"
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
