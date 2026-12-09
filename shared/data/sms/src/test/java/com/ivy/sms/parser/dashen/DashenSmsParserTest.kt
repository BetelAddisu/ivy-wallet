package com.ivy.sms.parser.dashen

import com.ivy.sms.model.FinancialProvider
import com.ivy.sms.model.FinancialTransactionType
import com.ivy.sms.model.SmsMessage
import com.ivy.sms.parser.SmsFixtures
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.junit.Test
import java.time.Instant

class DashenSmsParserTest {

    private val parser = DashenSmsParser()

    private fun sms(body: String, sender: String = "DashenBank") =
        SmsMessage(sender = sender, body = body, receivedAt = Instant.parse("2026-08-06T10:00:00Z"))

    @Test
    fun `canParse recognizes Dashen sender`() {
        parser.canParse(sms(SmsFixtures.Dashen.INCOMING_FROM_CBE)) shouldBe true
    }

    @Test
    fun `canParse rejects non-financial SMS`() {
        parser.canParse(sms(SmsFixtures.NON_FINANCIAL, sender = "Friend")) shouldBe false
    }

    @Test
    fun `incoming from CBE parsed as income with CBE source`() {
        val parsed = parser.parse(sms(SmsFixtures.Dashen.INCOMING_FROM_CBE))
        parsed.shouldNotBeNull()
        parsed.provider shouldBe FinancialProvider.DASHEN
        parsed.type shouldBe FinancialTransactionType.INCOME
        parsed.amount.toDouble() shouldBe 3350.0
        parsed.destinationAccountIdentifier shouldBe "5387**011"
        parsed.counterpartyName?.contains("CBE") shouldBe true
        parsed.balanceAfter!!.toDouble() shouldBe 3401.87
    }

    @Test
    fun `outgoing transfer to telebirr parsed as transfer with fees`() {
        val parsed = parser.parse(sms(SmsFixtures.Dashen.TRANSFER_TO_TELEBIRR))
        parsed.shouldNotBeNull()
        parsed.type shouldBe FinancialTransactionType.TRANSFER
        parsed.amount.toDouble() shouldBe 3345.0
        parsed.fee!!.toDouble() shouldBe 5.0
        parsed.vat!!.toDouble() shouldBe 0.75
        parsed.disasterRecoveryFee!!.toDouble() shouldBe 0.25
        parsed.sourceAccountIdentifier shouldBe "5387**011"
        parsed.counterpartyName?.contains("Betel") shouldBe true
        parsed.transactionId shouldBe "387LTWS2619600Wl"
    }

    @Test
    fun `generic debit parsed with fees, not as expense`() {
        val parsed = parser.parse(sms(SmsFixtures.Dashen.GENERIC_DEBIT))
        parsed.shouldNotBeNull()
        parsed.type shouldBe FinancialTransactionType.UNKNOWN_DEBIT
        parsed.amount.toDouble() shouldBe 4000.0
        parsed.fee!!.toDouble() shouldBe 16.0
        parsed.vat!!.toDouble() shouldBe 2.4
        parsed.disasterRecoveryFee!!.toDouble() shouldBe 0.8
        parsed.sourceAccountIdentifier shouldNotBe null
        parsed.sourceAccountIdentifier!!.contains("011") shouldBe true
    }

    @Test
    fun `withdrawal in the CBE-style format has its fees taken out of the amount`() {
        val parsed = parser.parse(sms(SmsFixtures.Dashen.ASSUMED_ATM_WITHDRAWAL)).shouldNotBeNull()
        parsed.type shouldBe FinancialTransactionType.UNKNOWN_DEBIT
        parsed.amount.toDouble() shouldBe 2000.0
        parsed.fee!!.toDouble() shouldBe 14.0
        parsed.disasterRecoveryFee!!.toDouble() shouldBe 0.7
        parsed.vat!!.toDouble() shouldBe 2.1
        parsed.totalAmount!!.toDouble() shouldBe 2016.8
        parsed.balanceAfter!!.toDouble() shouldBe 3120.45
    }
}
