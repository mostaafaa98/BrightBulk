package com.brightbulk.app

import com.brightbulk.app.data.ContactCodec
import com.brightbulk.app.domain.CampaignPlanner
import com.brightbulk.app.domain.Channel
import com.brightbulk.app.domain.Contact
import com.brightbulk.app.domain.CsvParser
import com.brightbulk.app.domain.ManualQueue
import com.brightbulk.app.domain.MessageTemplate
import com.brightbulk.app.domain.PhoneNormalizer
import com.brightbulk.app.domain.QueueItemState
import com.brightbulk.app.domain.RateLimiter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DomainTest {

    // ---- phones ----

    @Test
    fun egyptianLocalNumberBecomesInternational() {
        assertEquals("201012345678", PhoneNormalizer.normalize("01012345678"))
        assertEquals("201012345678", PhoneNormalizer.normalize("+20 101 234 5678"))
        assertEquals("201012345678", PhoneNormalizer.normalize("00201012345678"))
        assertEquals("", PhoneNormalizer.normalize("abc"))
    }

    @Test
    fun phoneValidityRejectsShortAndLeadingZero() {
        assertTrue(PhoneNormalizer.isValid("201012345678"))
        assertFalse(PhoneNormalizer.isValid("01012345678"))
        assertFalse(PhoneNormalizer.isValid("12345"))
    }

    // ---- csv import ----

    @Test
    fun csvWithConsentColumnKeepsConsent() {
        val csv = "name,phone,opt_in\nأحمد,01012345678,yes\nمنى,01155555555,no\n"
        val report = CsvParser.parse(csv)
        assertEquals(2, report.imported)
        assertEquals(1, report.optedIn)
        assertEquals("201012345678", report.contacts[0].phone)
        assertFalse(report.contacts[1].optIn)
    }

    @Test
    fun arabicHeadersAreRecognised() {
        val csv = "الاسم,الموبايل,موافقة\nسيد,01000000001,نعم\n"
        val report = CsvParser.parse(csv)
        assertEquals(1, report.imported)
        assertEquals("سيد", report.contacts[0].name)
        assertTrue(report.contacts[0].optIn)
    }

    @Test
    fun csvWithoutHeaderDetectsPhoneColumn() {
        val csv = "أحمد,01012345678\nمنى,01155555555\n"
        val report = CsvParser.parse(csv)
        assertEquals(2, report.imported)
        assertEquals("201012345678", report.contacts[0].phone)
        assertFalse(report.contacts[0].optIn)
    }

    @Test
    fun defaultOptInAppliesWhenColumnMissing() {
        val report = CsvParser.parse("أحمد,01012345678", defaultOptIn = true)
        assertTrue(report.contacts[0].optIn)
    }

    @Test
    fun duplicatesAndInvalidRowsAreCounted() {
        val csv = "name,phone\nأحمد,01012345678\nأحمد تاني,01012345678\nبلا رقم,\n"
        val report = CsvParser.parse(csv)
        assertEquals(1, report.imported)
        assertEquals(1, report.duplicateRows)
        assertEquals(1, report.invalidRows)
    }

    @Test
    fun quotedFieldsWithCommasSurvive() {
        val csv = "name,phone\n\"محمد, أحمد\",01012345678\n"
        val report = CsvParser.parse(csv)
        assertEquals("محمد, أحمد", report.contacts[0].name)
    }

    // ---- template ----

    @Test
    fun templateSubstitutesNameAndPhone() {
        val contact = Contact(name = "أحمد", phone = "201012345678", optIn = true)
        assertEquals(
            "يا أحمد، رقمك 201012345678",
            MessageTemplate.render("يا {{name}}، رقمك {{phone}}", contact)
        )
    }

    @Test
    fun templateReportsUnknownPlaceholders() {
        assertEquals(listOf("company"), MessageTemplate.unknownPlaceholders("أهلا {{name}} من {{company}}"))
    }

    @Test
    fun blankNameFallsBackToCustomer() {
        val contact = Contact(name = "", phone = "201012345678", optIn = true)
        assertEquals("عميل", MessageTemplate.render("{{name}}", contact))
    }

    // ---- planning ----

    private val optedIn = Contact("أحمد", "201012345678", optIn = true)
    private val noConsent = Contact("منى", "201155555555", optIn = false)
    private val noPhone = Contact("بلا رقم", "", telegramChatId = "555", optIn = true)

    @Test
    fun plannerSkipsContactsWithoutConsent() {
        val plan = CampaignPlanner.plan(listOf(optedIn, noConsent), Channel.WHATSAPP_MANUAL)
        assertEquals(1, plan.eligible.size)
        assertEquals(1, plan.skipped.size)
        assertEquals("بدون موافقة (opt-in)", plan.skipped[0].second)
    }

    @Test
    fun plannerSkipsInvalidPhoneAndDuplicates() {
        val plan = CampaignPlanner.plan(
            listOf(optedIn, optedIn, noPhone),
            Channel.WHATSAPP_MANUAL
        )
        assertEquals(1, plan.eligible.size)
        assertEquals(2, plan.skipped.size)
    }

    @Test
    fun plannerSkipsPreviouslyMessagedContacts() {
        val plan = CampaignPlanner.plan(
            listOf(optedIn),
            Channel.WHATSAPP_MANUAL,
            excludeIds = setOf(optedIn.id)
        )
        assertTrue(plan.eligible.isEmpty())
        assertEquals("اتبعتله رسالة قبل كده", plan.skipped[0].second)
    }

    @Test
    fun telegramRequiresChatId() {
        val plan = CampaignPlanner.plan(listOf(optedIn), Channel.TELEGRAM)
        assertTrue(plan.eligible.isEmpty())
        assertEquals("لا يوجد Telegram Chat ID", plan.skipped[0].second)
    }

    // ---- manual queue ----

    private fun sampleQueue() = ManualQueue.build(
        listOf(
            Contact("أحمد", "201012345678", optIn = true),
            Contact("منى", "201155555555", optIn = true),
            Contact("سيد", "201200000000", optIn = true)
        ),
        "أهلا {{name}}",
        now = 1000L
    )

    @Test
    fun newQueueStartsAtFirstContact() {
        val queue = sampleQueue()
        assertEquals(3, queue.total)
        assertEquals(0, queue.doneCount)
        assertEquals("أحمد", queue.current()?.name)
        assertEquals(1, queue.position)
        assertFalse(queue.isFinished)
    }

    @Test
    fun markingSentAdvancesAndCounts() {
        val queue = sampleQueue().markCurrent(QueueItemState.SENT, at = 2000L)
        assertEquals(1, queue.sentCount)
        assertEquals(2, queue.remaining)
        assertEquals("منى", queue.current()?.name)
        assertEquals(2, queue.position)
        assertEquals(QueueItemState.SENT, queue.items[0].state)
        assertEquals(2000L, queue.items[0].updatedAt)
    }

    @Test
    fun skipDoesNotCountAsSent() {
        val queue = sampleQueue().markCurrent(QueueItemState.SKIPPED)
        assertEquals(0, queue.sentCount)
        assertEquals(1, queue.skippedCount)
        assertEquals("منى", queue.current()?.name)
    }

    @Test
    fun finishingEveryContactEndsTheQueue() {
        var queue = sampleQueue()
        repeat(3) { queue = queue.markCurrent(QueueItemState.SENT) }
        assertTrue(queue.isFinished)
        assertNull(queue.current())
        assertEquals(3, queue.sentCount)
        assertEquals(0, queue.remaining)
    }

    @Test
    fun currentSkipsAlreadyDoneContactsAfterRestore() {
        val queue = sampleQueue()
            .markCurrent(QueueItemState.SENT)
            .copy(cursor = 0)
        assertEquals("منى", queue.current()?.name)
    }

    @Test
    fun undoLastReturnsContactToPending() {
        val queue = sampleQueue().markCurrent(QueueItemState.SENT)
        val undone = queue.undoLast()
        assertEquals(0, undone.sentCount)
        assertEquals("أحمد", undone.current()?.name)
    }

    @Test
    fun queueResultsCarryStatus() {
        val queue = sampleQueue()
            .markCurrent(QueueItemState.SENT)
            .markCurrent(QueueItemState.SKIPPED)
        val results = queue.toResults()
        assertEquals(2, results.size)
        assertEquals("أحمد", results[0].contact.name)
    }

    // ---- persistence ----

    @Test
    fun contactsRoundTripKeepsConsentAndLastSent() {
        val contacts = listOf(
            Contact("أحمد", "201012345678", "123", optIn = true, tags = "جملة", source = "csv", lastSentAt = 555L),
            Contact("منى", "", telegramChatId = "777", optIn = false)
        )
        val decoded = ContactCodec.decodeContacts(ContactCodec.encodeContacts(contacts))
        assertEquals(2, decoded.size)
        assertEquals(contacts[0], decoded[0])
        assertEquals(contacts[1], decoded[1])
        assertEquals(555L, decoded[0].lastSentAt)
    }

    @Test
    fun queueRoundTripKeepsCursorAndStatuses() {
        val queue = sampleQueue()
            .markCurrent(QueueItemState.SENT, note = "تم")
            .withMessage("رسالة جديدة")
        val decoded = ContactCodec.decodeQueue(ContactCodec.encodeQueue(queue))
        assertNotNull(decoded)
        assertEquals(queue.message, decoded!!.message)
        assertEquals(queue.items, decoded.items)
        assertEquals(queue.cursor, decoded.cursor)
        assertEquals(queue.createdAt, decoded.createdAt)
    }

    @Test
    fun queueMessageWithNewlinesSurvivesRoundTrip() {
        val queue = sampleQueue().withMessage("سطر أول\nسطر تاني\tبتاب")
        val decoded = ContactCodec.decodeQueue(ContactCodec.encodeQueue(queue))
        assertEquals("سطر أول\nسطر تاني\tبتاب", decoded!!.message)
    }

    @Test
    fun emptyQueueTextDecodesToNull() {
        assertNull(ContactCodec.decodeQueue(""))
    }

    @Test
    fun reportCsvStartsWithBomAndArabicHeaders() {
        val queue = sampleQueue().markCurrent(QueueItemState.SENT, at = 0L)
        val csv = ContactCodec.queueToCsv(queue)
        assertTrue(csv.startsWith("\uFEFF"))
        assertTrue(csv.contains("الاسم,الرقم,الحالة,الوقت,ملاحظات"))
        assertTrue(csv.contains("تم الإرسال"))
        assertTrue(csv.contains("لم يُرسل"))
        assertEquals(4, csv.lines().filter { it.isNotBlank() }.size)
    }

    // ---- rate limiting ----

    @Test
    fun retryDelayGrowsAndHonoursRetryAfter() {
        assertEquals(2000L, RateLimiter.retryDelayMs(1))
        assertEquals(4000L, RateLimiter.retryDelayMs(2))
        assertEquals(30_000L, RateLimiter.retryDelayMs(1, retryAfterSeconds = 30))
        assertTrue(RateLimiter.retryDelayMs(20) <= 300_000L)
    }
}
