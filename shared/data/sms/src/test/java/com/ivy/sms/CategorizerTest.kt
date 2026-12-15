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
        title(SmsFixtures.Telebirr.TRANSFER, "127") shouldBe "To Etenesh Asefa"
        title(SmsFixtures.Telebirr.MERCHANT_PURCHASE, "127") shouldBe "Klik Investment"
        title(SmsFixtures.Telebirr.MERCHANT_SERVICE_FEE, "127") shouldBe "Alem Cinema Bole"
        title(SmsFixtures.Telebirr.AIRTIME_RECHARGE, "127") shouldBe "Airtime top-up"
        title(SmsFixtures.Telebirr.PACKAGE_PURCHASE, "127") shouldBe "Daily Internet Package 120 MB"
        title(SmsFixtures.Telebirr.INCOMING_BANK_TRANSFER, "127") shouldBe "From CBE"
        title(SmsFixtures.Cbe.INCOMING_TRANSFER, "CBE") shouldBe "From Etenesh Assefa Adinew"
        title(SmsFixtures.Cbe.GENERIC_DEBIT_VARIANT, "CBE") shouldBe "Payment"
        title(SmsFixtures.Cbe.ATM_WITHDRAWAL, "CBE") shouldBe "Cash withdrawal"
        title(SmsFixtures.Mpesa.AIRTIME, "M-PESA") shouldBe "Airtime top-up"
        title(SmsFixtures.Mpesa.BUNDLE_PURCHASE, "M-PESA") shouldBe "Data bundle"
        title(SmsFixtures.Dashen.INCOMING_FROM_CBE, "DashenBank") shouldBe "From CBE"
    }

    @Test
    fun `names are cleaned up but mixed case is kept`() {
        SmsTitles.name("HAILE AND ALEM INTERNATIONAL PLC ALEM CINEMA BOLE") shouldBe "Alem Cinema Bole"
        SmsTitles.name("ABEBE GENERAL TRADING P.L.C.") shouldBe "Abebe General Trading"
        SmsTitles.name("Commercial Bank Of Ethiopia - Abebe Kebede") shouldBe "Abebe Kebede (CBE)"
        SmsTitles.name("DASHEN BANK SHARE COMPANY - ABEBE KEBEDE") shouldBe "Abebe Kebede (Dashen)"
        SmsTitles.name("Other Bank (CBE)") shouldBe "CBE"
        SmsTitles.name("MINISTRY OF HEALTH") shouldBe "Ministry of Health"
        SmsTitles.name("iPhone Store") shouldBe "iPhone Store"
        SmsTitles.name("  abebe   kebede ") shouldBe "Abebe Kebede"
    }

    @Test
    fun `cinema is Entertainment`() {
        Categorizer.guess(parse(SmsFixtures.Telebirr.MERCHANT_SERVICE_FEE, "127")) shouldBe SmsCategory.ENTERTAINMENT
    }

    @Test
    fun `telebirr transfer from short code 127 is telebirr, not Dashen`() {
        parse(SmsFixtures.Telebirr.TRANSFER, "127").provider shouldBe com.ivy.sms.model.FinancialProvider.TELEBIRR
    }

    private fun title(body: String, sender: String): String =
        SmsImporter.titleOf(requireNotNull(SmsImporter.validate(parse(body, sender), body)))
}
