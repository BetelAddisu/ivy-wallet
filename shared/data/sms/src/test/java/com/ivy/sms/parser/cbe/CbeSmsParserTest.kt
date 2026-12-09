package com.ivy.sms.parser.cbe

import com.ivy.sms.model.FinancialProvider
import com.ivy.sms.model.FinancialTransactionType
import com.ivy.sms.model.SmsMessage
import com.ivy.sms.parser.SmsFixtures
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.nulls.shouldNotBeNull
import org.junit.Test
import java.math.BigDecimal
import java.time.Instant

class CbeSmsParserTest {

    private val parser = CbeSmsParser()

    private fun sms(body: String, sender: String = "CBE") =
        SmsMessage(sender = sender, body = body, receivedAt = Instant.parse("2026-08-06T10:00:00Z"))

    @Test
    fun `canParse recognizes CBE sender`() {
        parser.canParse(sms(SmsFixtures.Cbe.INCOMING_TRANSFER)) shouldBe true
    }

    @Test
    fun `canParse recognizes CBE by marker without sender`() {
        parser.canParse(sms(SmsFixtures.Cbe.INCOMING_SALARY, sender = "Unknown")) shouldBe true
    }

    @Test
    fun `canParse rejects non-financial SMS`() {
        parser.canParse(sms(SmsFixtures.NON_FINANCIAL, sender = "Friend")) shouldBe false
    }

    @Test
    fun `incoming transfer parsed correctly`() {
        val parsed = parser.parse(sms(SmsFixtures.Cbe.INCOMING_TRANSFER))
        parsed.shouldNotBeNull()
        parsed.provider shouldBe FinancialProvider.CBE
        parsed.type shouldBe FinancialTransactionType.INCOME
        parsed.amount.toDouble() shouldBe 470.0
        parsed.sourceAccountIdentifier shouldBe "1**6745"
        parsed.destinationAccountIdentifier shouldBe "1**1964"
        parsed.counterpartyName shouldBe "Etenesh Assefa Adinew"
        parsed.balanceAfter!!.toDouble() shouldBe 2948.43
    }

    @Test
    fun `outgoing transfer parsed with fees and not classified as expense`() {
        val parsed = parser.parse(sms(SmsFixtures.Cbe.OUTGOING_TRANSFER))
        parsed.shouldNotBeNull()
        parsed.provider shouldBe FinancialProvider.CBE
        parsed.type shouldBe FinancialTransactionType.TRANSFER
        parsed.amount.toDouble() shouldBe 470.0
        parsed.fee!!.toDouble() shouldBe 0.50
        parsed.vat!!.toDouble() shouldBe 0.08
        parsed.disasterRecoveryFee!!.toDouble() shouldBe 0.03
        parsed.totalAmount!!.toDouble() shouldBe 470.61
        parsed.sourceAccountIdentifier shouldBe "1**1964"
        parsed.destinationAccountIdentifier shouldBe "1**9775"
        parsed.counterpartyName shouldBe "Degu Fentahun Zeleke"
    }

    @Test
    fun `incoming salary credited parsed as income`() {
        val parsed = parser.parse(sms(SmsFixtures.Cbe.INCOMING_SALARY))
        parsed.shouldNotBeNull()
        parsed.type shouldBe FinancialTransactionType.INCOME
        parsed.amount.toDouble() shouldBe 200.0
        parsed.destinationAccountIdentifier shouldBe "1**1964"
        parsed.counterpartyName shouldBe "MEKANISA MAZORIYA PAYROL"
    }

    @Test
    fun `generic debit parsed as unknown debit, not expense`() {
        val parsed = parser.parse(sms(SmsFixtures.Cbe.GENERIC_DEBIT))
        parsed.shouldNotBeNull()
        parsed.type shouldBe FinancialTransactionType.UNKNOWN_DEBIT
        parsed.amount.toDouble() shouldBe 1200.0
        parsed.fee!!.toDouble() shouldBe 10.00
        parsed.vat!!.toDouble() shouldBe 1.50
        parsed.disasterRecoveryFee!!.toDouble() shouldBe 0.50
        parsed.totalAmount!!.toDouble() shouldBe 1212.00
        parsed.sourceAccountIdentifier shouldBe "1**1964"
    }

    @Test
    fun `debit variant with extra asterisks supported`() {
        val parsed = parser.parse(sms(SmsFixtures.Cbe.GENERIC_DEBIT_VARIANT))
        parsed.shouldNotBeNull()
        parsed.type shouldBe FinancialTransactionType.UNKNOWN_DEBIT
        parsed.amount.toDouble() shouldBe 599.99
        parsed.sourceAccountIdentifier shouldNotBe null
        parsed.sourceAccountIdentifier!!.contains("1964") shouldBe true
    }

    @Test
    fun `malformed CBE SMS returns null`() {
        parser.parse(sms(SmsFixtures.MALFORMED_CBE)) shouldBe null
    }

    @Test
    fun `ATM withdrawal with fees inside the amount`() {
        val parsed = parser.parse(sms(SmsFixtures.Cbe.ATM_WITHDRAWAL)).shouldNotBeNull()
        parsed.type shouldBe FinancialTransactionType.UNKNOWN_DEBIT
        parsed.amount shouldBe BigDecimal("4000.00")
        parsed.fee shouldBe BigDecimal("14.00")
        parsed.disasterRecoveryFee shouldBe BigDecimal("0.70")
        parsed.vat shouldBe BigDecimal("2.10")
        parsed.totalAmount shouldBe BigDecimal("4016.80")
        parsed.balanceAfter shouldBe BigDecimal("21855.07")
    }

    @Test
    fun `branch withdrawal with fees inside the amount`() {
        val parsed = parser.parse(sms(SmsFixtures.Cbe.BRANCH_WITHDRAWAL)).shouldNotBeNull()
        parsed.amount shouldBe BigDecimal("5000.00")
        parsed.fee shouldBe BigDecimal("10.00")
        parsed.disasterRecoveryFee shouldBe null
        parsed.vat shouldBe BigDecimal("1.50")
        parsed.totalAmount shouldBe BigDecimal("5011.50")
        parsed.balanceAfter shouldBe BigDecimal("11851.61")
    }
}
