package com.ivy.sms.parser.mpesa

import com.ivy.sms.model.FinancialProvider
import com.ivy.sms.model.FinancialTransactionType
import com.ivy.sms.model.SmsMessage
import com.ivy.sms.parser.SmsFixtures
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.Test
import java.time.Instant

class MpesaSmsParserTest {

    private val parser = MpesaSmsParser()

    private fun sms(body: String, sender: String = "MPESA") =
        SmsMessage(sender = sender, body = body, receivedAt = Instant.parse("2026-08-06T10:00:00Z"))

    @Test
    fun `canParse recognizes M-PESA sender`() {
        parser.canParse(sms(SmsFixtures.Mpesa.BUNDLE_PURCHASE)) shouldBe true
    }

    @Test
    fun `canParse rejects non-financial SMS`() {
        parser.canParse(sms(SmsFixtures.NON_FINANCIAL, sender = "Friend")) shouldBe false
    }

    @Test
    fun `Amharic bundle purchase parsed as expense`() {
        val parsed = parser.parse(sms(SmsFixtures.Mpesa.BUNDLE_PURCHASE))
        parsed.shouldNotBeNull()
        parsed.provider shouldBe FinancialProvider.MPESA
        parsed.type shouldBe FinancialTransactionType.EXPENSE
        parsed.amount.toDouble() shouldBe 5.0
        parsed.transactionId shouldBe "UGI3C7QIJV"
        parsed.fee!!.toDouble() shouldBe 0.0
        parsed.description?.contains("Mobile Data") shouldBe true
    }

    @Test
    fun `Amharic airtime parsed as expense`() {
        val parsed = parser.parse(sms(SmsFixtures.Mpesa.AIRTIME))
        parsed.shouldNotBeNull()
        parsed.type shouldBe FinancialTransactionType.EXPENSE
        parsed.amount.toDouble() shouldBe 4.0
        parsed.description shouldBe "Airtime"
    }

    @Test
    fun `Amharic incoming CBE transfer parsed as income with CBE source`() {
        val parsed = parser.parse(sms(SmsFixtures.Mpesa.INCOMING_CBE_TRANSFER))
        parsed.shouldNotBeNull()
        parsed.type shouldBe FinancialTransactionType.INCOME
        parsed.amount.toDouble() shouldBe 300.0
        parsed.counterpartyName?.contains("Commercial Bank Of Ethiopia") shouldBe true
    }

    @Test
    fun `Amharic incoming Dashen transfer parsed as income with Dashen source`() {
        val parsed = parser.parse(sms(SmsFixtures.Mpesa.INCOMING_DASHEN_TRANSFER))
        parsed.shouldNotBeNull()
        parsed.type shouldBe FinancialTransactionType.INCOME
        parsed.amount.toDouble() shouldBe 300.0
        parsed.counterpartyName?.contains("DASHEN") shouldBe true
    }

    @Test
    fun `Unicode Amharic content handled without crashing`() {
        // Re-parsing must be stable and idempotent on Unicode content.
        val first = parser.parse(sms(SmsFixtures.Mpesa.BUNDLE_PURCHASE))
        val second = parser.parse(sms(SmsFixtures.Mpesa.BUNDLE_PURCHASE))
        first.shouldNotBeNull()
        second.shouldNotBeNull()
        first.amount shouldBe second.amount
        first.transactionId shouldBe second.transactionId
    }
}
