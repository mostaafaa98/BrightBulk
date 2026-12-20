package com.brightbulk.app

import com.brightbulk.app.data.ContactCodec
import com.brightbulk.app.domain.CampaignPlanner
import com.brightbulk.app.domain.Channel
import com.brightbulk.app.domain.Contact
import com.brightbulk.app.domain.CsvParser
import com.brightbulk.app.domain.MessageTemplate
import com.brightbulk.app.domain.PhoneNormalizer
import com.brightbulk.app.domain.RateLimiter
import com.brightbulk.app.domain.RecipientResult
import com.brightbulk.app.domain.RecipientState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneNormalizerTest {
    @Test fun egyptianLocalBecomesInternational() {
        assertEquals("201012345678", PhoneNormalizer.normalize("01012345678"))
    }
    @Test fun plusAndSpacesStripped() {
        assertEquals("201012345678", PhoneNormalizer.normalize("+20 101 234 5678"))
    }
    @Test fun doubleZeroPrefixStripped() {
        assertEquals("201012345678", PhoneNormalizer.normalize("00201012345678"))
    }
    @Test fun dashesAndParenthesesStripped() {
        assertEquals("14155552671", PhoneNormalizer.normalize("+1 (415) 555-2671"))
    }
    @Test fun validity() {
        assertTrue(PhoneNormalizer.isValid("201012345678"))
        assertFalse(PhoneNormalizer.isValid("01012345678"))
        assertFalse(PhoneNormalizer.isValid("12345"))
        assertFalse(PhoneNormalizer.isValid(""))
    }
}

class CsvParserTest {
    @Test fun englishHeadersWithOptIn() {
        val report = CsvParser.parse(
            "name,phone,opt_in\nAhmed,01012345678,yes\nMona,01155555555,no\n"
        )
        assertEquals(2, report.imported)
        assertEquals("201012345678", report.contacts[0].phone)
        assertTrue(report.contacts[0].optIn)
        assertFalse(report.contacts[1].optIn)
        assertEquals(1, report.optedIn)
    }

    @Test fun arabicHeaders() {
        val report = CsvParser.parse("الاسم,رقم الهاتف,موافقة\nأحمد,01012345678,نعم\n")
        assertEquals(1, report.imported)
        assertEquals("أحمد", report.contacts[0].name)
        assertTrue(report.contacts[0].optIn)
    }

    @Test fun noHeaderDetectsPhoneColumn() {
        val report = CsvParser.parse("Ahmed,01012345678\n01098765432\n")
        assertEquals(2, report.imported)
        assertEquals("Ahmed", report.contacts[0].name)
        assertFalse(report.contacts[0].optIn) // no consent column => no consent
    }

    @Test fun quotedFieldsWithCommas() {
        val report = CsvParser.parse(
            "name,phone\n\"Ahmed, Jr.\",01012345678\n"
        )
        assertEquals(1, report.imported)
        assertEquals("Ahmed, Jr.", report.contacts[0].name)
    }

    @Test fun duplicatesAndInvalidCounted() {
        val report = CsvParser.parse(
            "name,phone\nA,01012345678\nB,+201012345678\nC,123\n"
        )
        assertEquals(1, report.imported)
        assertEquals(1, report.duplicateRows)
        assertEquals(1, report.invalidRows)
    }

    @Test fun semicolonAndTelegramColumn() {
        val report = CsvParser.parse(
            "name;phone;telegram_chat_id;opt_in\nA;01012345678;998877;true\n"
        )
        assertEquals(1, report.imported)
        assertEquals("998877", report.contacts[0].telegramChatId)
        assertTrue(report.contacts[0].optIn)
    }

    @Test fun defaultOptInOnlyWhenConfirmed() {
        val report = CsvParser.parse("01012345678\n", defaultOptIn = true)
        assertTrue(report.contacts[0].optIn)
    }
}

class MessageTemplateTest {
    @Test fun rendersNameAndPhone() {
        val contact = Contact("أحمد", "201012345678", optIn = true)
        assertEquals(
            "أهلًا أحمد، رقمك 201012345678",
            MessageTemplate.render("أهلًا {{name}}، رقمك {{phone}}", contact)
        )
    }
    @Test fun unknownPlaceholdersReported() {
        assertEquals(listOf("city"), MessageTemplate.unknownPlaceholders("Hi {{name}} from {{city}}"))
        assertTrue(MessageTemplate.unknownPlaceholders("Hi {{name}}").isEmpty())
    }
}

class CampaignPlannerTest {
    private val optedIn = Contact("A", "201012345678", telegramChatId = "111", optIn = true)
    private val noConsent = Contact("B", "201155555555", telegramChatId = "222", optIn = false)
    private val noChatId = Contact("C", "201222222222", optIn = true)

    @Test fun onlyOptedInAreEligible() {
        val plan = CampaignPlanner.plan(listOf(optedIn, noConsent), Channel.WHATSAPP_CLOUD)
        assertEquals(listOf(optedIn), plan.eligible)
        assertEquals(1, plan.skipped.size)
    }

    @Test fun telegramRequiresChatId() {
        val plan = CampaignPlanner.plan(listOf(optedIn, noChatId), Channel.TELEGRAM)
        assertEquals(listOf(optedIn), plan.eligible)
        assertEquals(noChatId, plan.skipped[0].first)
    }

    @Test fun duplicatesSkipped() {
        val plan = CampaignPlanner.plan(listOf(optedIn, optedIn.copy(name = "A2")), Channel.WHATSAPP_MANUAL)
        assertEquals(1, plan.eligible.size)
        assertEquals(1, plan.skipped.size)
    }
}

class RateLimiterTest {
    @Test fun honorsRetryAfter() {
        assertEquals(30_000L, RateLimiter.retryDelayMs(1, retryAfterSeconds = 30))
    }
    @Test fun exponentialBackoffCapped() {
        assertEquals(2_000L, RateLimiter.retryDelayMs(1))
        assertEquals(4_000L, RateLimiter.retryDelayMs(2))
        assertTrue(RateLimiter.retryDelayMs(20) <= 300_000L)
    }
}

class ContactCodecTest {
    @Test fun contactsRoundTripWithSpecialChars() {
        val contacts = listOf(
            Contact("أحمد\tTab\nNewline", "201012345678", "111", optIn = true, tags = "vip", source = "csv"),
            Contact("Mona", "201155555555", optIn = false)
        )
        assertEquals(contacts, ContactCodec.decodeContacts(ContactCodec.encodeContacts(contacts)))
    }

    @Test fun resultsRoundTripAndCsv() {
        val results = listOf(
            RecipientResult(Contact("A", "201012345678", optIn = true), RecipientState.SENT, "ok", 1, 123L),
            RecipientResult(Contact("B", "201155555555", optIn = true), RecipientState.FAILED, "bad, \"quoted\"", 3, 456L)
        )
        val decoded = ContactCodec.decodeResults(ContactCodec.encodeResults(results))
        assertEquals(2, decoded.size)
        assertEquals(RecipientState.FAILED, decoded[1].state)
        assertEquals(3, decoded[1].attempts)
        val csv = ContactCodec.resultsToCsv(results)
        assertTrue(csv.startsWith("name,phone,telegram_chat_id,status"))
        assertTrue(csv.contains("\"bad, \"\"quoted\"\"\""))
    }
}
