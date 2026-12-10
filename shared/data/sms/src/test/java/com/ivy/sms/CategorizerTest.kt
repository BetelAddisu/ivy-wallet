package com.ivy.sms

import com.ivy.sms.model.ParsedFinancialTransaction
import com.ivy.sms.model.SmsMessage
import com.ivy.sms.parser.ProviderParserRegistry
import com.ivy.sms.parser.SmsFixtures
import com.ivy.sms.parser.cbe.CbeSmsParser
import com.ivy.sms.parser.dashen.DashenSmsParser
import com.ivy.sms.parser.mpesa.MpesaSmsParser
import com.ivy.sms.parser.telebirr.TelebirrSmsParser
import io.kotest.matchers.shouldBe
import org.junit.Test
import java.math.BigDecimal
import java.time.Instant

class CategorizerTest {

    private val registry = ProviderParserRegistry(
        setOf(CbeSmsParser(), DashenSmsParser(), TelebirrSmsParser(), MpesaSmsParser())
    )

    private fun parse(body: String, sender: String): ParsedFinancialTransaction =
        requireNotNull(registry.parse(SmsMessage(sender, body, Instant.parse("2026-08-06T10:00:00Z"))))

    @Test
    fun `airtime recharge is Airtime and Data without asking`() {
        Categorizer.guess(parse(SmsFixtures.Telebirr.AIRTIME_RECHARGE, "127")) shouldBe SmsCategory.AIRTIME
    }

    @Test
    fun `ethio telecom internet package is Airtime and Data`() {
        Categorizer.guess(parse(SmsFixtures.Telebirr.PACKAGE_PURCHASE, "127")) shouldBe SmsCategory.AIRTIME
    }

    @Test
    fun `M-PESA Amharic airtime is Airtime and Data`() {
        Categorizer.guess(parse(SmsFixtures.Mpesa.AIRTIME, "M-PESA")) shouldBe SmsCategory.AIRTIME
    }

    @Test
    fun `payroll credit is Salary`() {
        Categorizer.guess(parse(SmsFixtures.Cbe.INCOMING_SALARY, "CBE")) shouldBe SmsCategory.SALARY
    }

    @Test
    fun `unknown merchant asks the user`() {
        Categorizer.guess(parse(SmsFixtures.Telebirr.MERCHANT_PURCHASE, "127")) shouldBe null
    }

    @Test
    fun `transfer to a person asks the user`() {
        Categorizer.guess(parse(SmsFixtures.Telebirr.TRANSFER, "127")) shouldBe null
    }

    @Test
    fun `bare debit asks the user`() {
        Categorizer.guess(parse(SmsFixtures.Cbe.GENERIC_DEBIT, "CBE")) shouldBe null
    }

    @Test
    fun `keywords match whole words only`() {
        val parsed = parse(SmsFixtures.Telebirr.MERCHANT_PURCHASE, "127")
        Categorizer.guess(parsed.copy(merchantName = "PRIDE HOTEL")) shouldBe null
        Categorizer.guess(parsed.copy(merchantName = "Feres ride")) shouldBe SmsCategory.TRANSPORT
    }

    @Test
    fun `merchant key is normalized so the user's answer is reused`() {
        val parsed = parse(SmsFixtures.Telebirr.MERCHANT_PURCHASE, "127")
        Categorizer.merchantKey(parsed) shouldBe "klik investment plc"
        Categorizer.merchantKey(parsed.copy(merchantName = "  KLIK  Investment PLC. ")) shouldBe "klik investment plc"
    }

    @Test
    fun `expense amount includes fees so balances match the bank`() {
        val parsed = parse(SmsFixtures.Cbe.OUTGOING_TRANSFER, "CBE")
        SmsImporter.totalOf(parsed) shouldBe BigDecimal("470.61")
    }

    @Test
    fun `fees are added when the SMS has no total`() {
        val parsed = parse(SmsFixtures.Telebirr.TRANSFER, "127")
        SmsImporter.totalOf(parsed).compareTo(BigDecimal("158.00")) shouldBe 0
    }

    @Test
    fun `titles are readable`() {
        SmsImporter.titleOf(parse(SmsFixtures.Telebirr.TRANSFER, "127")) shouldBe "To etenesh asefa"
        SmsImporter.titleOf(parse(SmsFixtures.Telebirr.MERCHANT_PURCHASE, "127")) shouldBe "KLIK INVESTMENT PLC"
    }

    @Test
    fun `telebirr transfer from short code 127 is telebirr, not Dashen`() {
        parse(SmsFixtures.Telebirr.TRANSFER, "127").provider shouldBe com.ivy.sms.model.FinancialProvider.TELEBIRR
    }
}
