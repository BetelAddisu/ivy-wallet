package com.ivy.sms.parser.telebirr

import com.ivy.sms.model.FinancialProvider
import com.ivy.sms.model.FinancialTransactionType
import com.ivy.sms.model.SmsMessage
import com.ivy.sms.parser.SmsFixtures
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.Test
import java.time.Instant

class TelebirrSmsParserTest {

    private val parser = TelebirrSmsParser()

    private fun sms(body: String, sender: String = "telebirr") =
        SmsMessage(sender = sender, body = body, receivedAt = Instant.parse("2026-08-06T10:00:00Z"))

    @Test
    fun `canParse recognizes telebirr sender`() {
        parser.canParse(sms(SmsFixtures.Telebirr.PACKAGE_PURCHASE)) shouldBe true
    }

    @Test
    fun `canParse rejects non-financial SMS`() {
        parser.canParse(sms(SmsFixtures.NON_FINANCIAL, sender = "Friend")) shouldBe false
    }

    @Test
    fun `airtime received parsed as income`() {
        val parsed = parser.parse(sms(SmsFixtures.Telebirr.AIRTIME_RECEIVED))
        parsed.shouldNotBeNull()
        parsed.provider shouldBe FinancialProvider.TELEBIRR
        parsed.type shouldBe FinancialTransactionType.INCOME
        parsed.amount.toDouble() shouldBe 5.0
        parsed.transactionId shouldBe "DH60KHUWLK"
        parsed.description?.contains("Airtime") shouldBe true
    }

    @Test
    fun `package purchase parsed as expense`() {
        val parsed = parser.parse(sms(SmsFixtures.Telebirr.PACKAGE_PURCHASE))
        parsed.shouldNotBeNull()
        parsed.type shouldBe FinancialTransactionType.EXPENSE
        parsed.amount.toDouble() shouldBe 5.0
        parsed.transactionId shouldBe "DH30HLPNYU"
        parsed.description?.contains("Daily Internet Package") shouldBe true
    }

    @Test
    fun `transfer parsed with fees, not as purchase`() {
        val parsed = parser.parse(sms(SmsFixtures.Telebirr.TRANSFER))
        parsed.shouldNotBeNull()
        parsed.type shouldBe FinancialTransactionType.TRANSFER
        parsed.amount.toDouble() shouldBe 156.0
        parsed.fee!!.toDouble() shouldBe 1.74
        parsed.vat!!.toDouble() shouldBe 0.26
        parsed.transactionId shouldBe "DH35HHZ5YR"
        parsed.counterpartyName?.contains("etenesh asefa") shouldBe true
    }

    @Test
    fun `airtime recharge parsed as expense`() {
        val parsed = parser.parse(sms(SmsFixtures.Telebirr.AIRTIME_RECHARGE))
        parsed.shouldNotBeNull()
        parsed.type shouldBe FinancialTransactionType.EXPENSE
        parsed.amount.toDouble() shouldBe 5.0
        parsed.transactionId shouldBe "DH16FE4ZEY"
        parsed.description?.contains("Airtime") shouldBe true
    }

    @Test
    fun `incoming bank transfer parsed as income with CBE source`() {
        val parsed = parser.parse(sms(SmsFixtures.Telebirr.INCOMING_BANK_TRANSFER))
        parsed.shouldNotBeNull()
        parsed.type shouldBe FinancialTransactionType.INCOME
        parsed.amount.toDouble() shouldBe 770.0
        parsed.transactionId shouldBe "DGS0BQV0Q6"
        parsed.counterpartyName?.contains("Commercial Bank of Ethiopia") shouldBe true
        parsed.destinationAccountIdentifier shouldBe "7708"
    }

    @Test
    fun `merchant purchase parsed with merchant name and id`() {
        val parsed = parser.parse(sms(SmsFixtures.Telebirr.MERCHANT_PURCHASE))
        parsed.shouldNotBeNull()
        parsed.type shouldBe FinancialTransactionType.EXPENSE
        parsed.amount.toDouble() shouldBe 3331.0
        parsed.merchantName shouldBe "KLIK INVESTMENT PLC"
        parsed.merchantId shouldBe "514965"
        parsed.transactionId shouldBe "DGF0V1SRNA"
    }

    @Test
    fun `parses merchant payment worded as Service Fee`() {
        val parsed = parser.parse(sms(SmsFixtures.Telebirr.MERCHANT_SERVICE_FEE))
        parsed.shouldNotBeNull()
        parsed.type shouldBe FinancialTransactionType.EXPENSE
        parsed.amount.toDouble() shouldBe 1399.98
        parsed.merchantName shouldBe "HAILE AND ALEM INTERNATIONAL PLC ALEM CINEMA BOLE"
        parsed.merchantId shouldBe "515600"
        parsed.transactionId shouldBe "DLB0A0AAAA"
        parsed.balanceAfter?.toDouble() shouldBe 50.09
    }

    @Test
    fun `package purchase is not taken for a merchant payment`() {
        val parsed = parser.parse(sms(SmsFixtures.Telebirr.PACKAGE_PURCHASE))
        parsed.shouldNotBeNull()
        parsed.merchantName shouldBe "ethio telecom"
    }
}
