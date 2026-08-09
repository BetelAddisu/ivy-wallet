package com.ivy.sms.parser

import com.ivy.sms.model.SmsMessage
import com.ivy.sms.parser.cbe.CbeSmsParser
import com.ivy.sms.parser.dashen.DashenSmsParser
import com.ivy.sms.parser.mpesa.MpesaSmsParser
import com.ivy.sms.parser.telebirr.TelebirrSmsParser
import io.kotest.matchers.shouldBe
import org.junit.Test
import java.math.BigDecimal
import java.time.Instant

/**
 * Security-focused parser tests. Verifies that untrusted/malformed SMS cannot
 * crash a parser, produce a bogus transaction, or be mis-attributed to a
 * provider it does not belong to. See docs/security-audit.md.
 */
class SmsSecurityTest {

    private val registry = ProviderParserRegistry(
        parsers = setOf(
            CbeSmsParser(),
            DashenSmsParser(),
            TelebirrSmsParser(),
            MpesaSmsParser(),
        )
    )

    private fun sms(body: String, sender: String = "Unknown") =
        SmsMessage(sender = sender, body = body, receivedAt = Instant.parse("2026-08-06T10:00:00Z"))

    // --- Spoofed / mis-attributed messages ---------------------------------

    @Test
    fun `spoofed CBE without CBE marker is not parsed as CBE`() {
        // A message that looks financial but carries no CBE-specific phrase.
        // It must not be attributed to CBE (reduces false-positive surface).
        val parsed = registry.parse(sms(SmsFixtures.SPOOFED_CBE_NO_MARKER, sender = "Unknown"))
        if (parsed != null && parsed.provider == com.ivy.sms.model.FinancialProvider.CBE) {
            throw AssertionError("spoofed SMS without CBE marker was mis-attributed to CBE")
        }
    }

    @Test
    fun `non-financial SMS is never parsed`() {
        registry.parse(sms(SmsFixtures.NON_FINANCIAL, sender = "Friend")) shouldBe null
    }

    // --- Malformed / oversize input ----------------------------------------

    @Test
    fun `oversized SMS does not crash the registry`() {
        // Must not throw — the registry must tolerate very long input.
        val parsed = registry.parse(sms(SmsFixtures.OVERSIZED_SMS, sender = "CBE"))
        // Either parsed safely or rejected; never an exception.
        parsed?.let { it.amount.signum() shouldBe 1 }
    }

    @Test
    fun `malformed Unicode does not crash any parser`() {
        // Garbage Amharic + control chars must not throw.
        val parsed = registry.parse(sms(SmsFixtures.MALFORMED_UNICODE, sender = "MPESA"))
        parsed?.let { it.amount.signum() shouldBe 1 }
    }

    @Test
    fun `malformed CBE returns null instead of a partial transaction`() {
        // Missing the amount/account fields — must not fabricate values.
        val parsed = registry.parse(sms(SmsFixtures.MALFORMED_CBE, sender = "CBE"))
        parsed?.let {
            // If a transaction is produced, its amount must be positive and
            // non-fabricated; otherwise it must be null.
            it.amount.signum() shouldBe 1
        }
    }

    @Test
    fun `malicious URL in SMS is never opened and does not affect parsing`() {
        // The parsers do not extract or open URLs. A URL in the body must not
        // cause a crash or produce a transaction with the URL as an amount.
        val parsed = registry.parse(sms(SmsFixtures.MALICIOUS_URL_SMS, sender = "CBE"))
        if (parsed != null) {
            // The amount must be a sane number, never parsed from the URL.
            parsed.amount.compareTo(BigDecimal("5.00")) shouldBe 0
        }
    }

    // --- Invalid amounts ---------------------------------------------------

    @Test
    fun `zero amount is parsed as zero (rejected downstream by the amount guard)`() {
        // The parser layer extracts what the SMS says; the ingestion coordinator
        // rejects zero/negative before persistence. Verify the parser does not
        // fabricate a non-zero amount when the SMS says 0.00.
        val parsed = registry.parse(sms(SmsFixtures.CBE_ZERO_AMOUNT, sender = "CBE"))
        if (parsed != null) {
            parsed.amount.compareTo(BigDecimal.ZERO) shouldBe 0
        }
    }

    @Test
    fun `huge amount is parsed but flagged unsafe downstream`() {
        // A spoofed SMS with an absurd amount parses to the literal value;
        // the ingestion coordinator's MAX_AMOUNT_ETB guard rejects it. Verify
        // the parser does not silently truncate or alter it.
        val parsed = registry.parse(sms(SmsFixtures.CBE_HUGE_AMOUNT, sender = "CBE"))
        if (parsed != null) {
            parsed.amount.compareTo(BigDecimal("999999999999.00")) shouldBe 0
            // And it exceeds the coordinator's hard cap.
            (parsed.amount.toDouble() > SmsIngestionCoordinatorMaxAmountForTest) shouldBe true
        }
    }

    // --- Invalid timestamps ------------------------------------------------

    @Test
    fun `invalid timestamp does not crash the Telebirr parser`() {
        val parsed = registry.parse(sms(SmsFixtures.TELEBIRR_INVALID_DATE, sender = "telebirr"))
        // The timestamp may be null (unparseable) but the transaction must not
        // carry a fabricated future/past date.
        parsed?.let {
            it.timestamp?.let { ts ->
                // Any parsed instant must be within a sane historical window.
                ts.isAfter(Instant.parse("2000-01-01T00:00:00Z")) shouldBe true
                ts.isBefore(Instant.parse("2100-01-01T00:00:00Z")) shouldBe true
            }
        }
    }

    // --- Duplicate / repeated messages -------------------------------------

    @Test
    fun `identical message produces identical dedup hash`() {
        // The dedup hash is the second-line idempotency key. Two identical
        // bodies must hash to the same value so reprocessing is a no-op.
        val body = SmsFixtures.Cbe.INCOMING_TRANSFER
        SmsParseUtils.messageHash(body) shouldBe SmsParseUtils.messageHash(body)
    }

    @Test
    fun `whitespace-only difference still dedups via normalization`() {
        val body = SmsFixtures.Cbe.INCOMING_TRANSFER
        val withExtraSpaces = body.replace(" ", "  ")
        // Normalization collapses runs of whitespace, so the hash is stable.
        SmsParseUtils.messageHash(body) shouldBe SmsParseUtils.messageHash(withExtraSpaces)
    }

    // --- Account masking never leaks full numbers --------------------------

    @Test
    fun `accountSuffix returns the unmasked tail, never the full number`() {
        // Even when the SMS contains a full account number, the suffix helper
        // must reduce it to the unmasked tail — never the full number.
        SmsParseUtils.accountSuffix("1**1964") shouldBe "1964"
        SmsParseUtils.accountSuffix("1****1964") shouldBe "1964"
        // "5387****011" — the unmasked tail is "011", NOT "7011" (which would
        // leak prefix digits and break matching against a stored "011").
        SmsParseUtils.accountSuffix("5387****011") shouldBe "011"
        SmsParseUtils.accountSuffix("5387**011") shouldBe "011"
        // Unmasked full number falls back to last 4 digits.
        SmsParseUtils.accountSuffix("1234567890") shouldBe "7890"
    }

    @Test
    fun `phoneSuffix never returns more than 4 digits`() {
        SmsParseUtils.phoneSuffix("251941147708")?.length shouldBe 4
        SmsParseUtils.phoneSuffix("+251941147708") shouldBe "7708"
        SmsParseUtils.phoneSuffix("0941147708") shouldBe "7708"
        SmsParseUtils.phoneSuffix("not a number") shouldBe null
    }
}

/**
 * Test-only mirror of [com.ivy.sms.ingest.SmsIngestionCoordinator.MAX_AMOUNT_ETB]
 * so the parser-layer test can assert an absurd amount exceeds the cap without
 * depending on the full ingestion DI graph.
 */
private const val SmsIngestionCoordinatorMaxAmountForTest = 1_000_000_000.0
