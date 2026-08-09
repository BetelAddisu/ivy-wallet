package com.ivy.sms.parser

import com.ivy.sms.model.SmsMessage
import com.ivy.sms.parser.cbe.CbeSmsParser
import com.ivy.sms.parser.dashen.DashenSmsParser
import com.ivy.sms.parser.mpesa.MpesaSmsParser
import com.ivy.sms.parser.telebirr.TelebirrSmsParser
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.junit.Test
import java.time.Instant

class ProviderParserRegistryTest {

    private val registry = ProviderParserRegistry(
        parsers = setOf(
            CbeSmsParser(),
            DashenSmsParser(),
            TelebirrSmsParser(),
            MpesaSmsParser(),
        )
    )

    private fun sms(body: String, sender: String = "CBE") =
        SmsMessage(sender = sender, body = body, receivedAt = Instant.parse("2026-08-06T10:00:00Z"))

    @Test
    fun `supported CBE message is parsed`() {
        val parsed = registry.parse(sms(SmsFixtures.Cbe.INCOMING_TRANSFER))
        parsed shouldNotBe null
    }

    @Test
    fun `unsupported non-financial message returns null`() {
        registry.parse(sms(SmsFixtures.NON_FINANCIAL, sender = "Friend")) shouldBe null
    }

    @Test
    fun `each provider parser is selected for its own fixture`() {
        registry.parse(sms(SmsFixtures.Cbe.INCOMING_TRANSFER, sender = "CBE")) shouldNotBe null
        registry.parse(sms(SmsFixtures.Dashen.INCOMING_FROM_CBE, sender = "DashenBank")) shouldNotBe null
        registry.parse(sms(SmsFixtures.Telebirr.PACKAGE_PURCHASE, sender = "telebirr")) shouldNotBe null
        registry.parse(sms(SmsFixtures.Mpesa.BUNDLE_PURCHASE, sender = "MPESA")) shouldNotBe null
    }
}
