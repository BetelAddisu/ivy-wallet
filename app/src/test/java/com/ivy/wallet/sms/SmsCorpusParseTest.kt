package com.ivy.wallet.sms

import com.ivy.sms.Categorizer
import com.ivy.sms.SmsImporter
import com.ivy.sms.model.SmsMessage
import com.ivy.sms.parser.ProviderParserRegistry
import com.ivy.sms.parser.cbe.CbeSmsParser
import com.ivy.sms.parser.dashen.DashenSmsParser
import com.ivy.sms.parser.mpesa.MpesaSmsParser
import com.ivy.sms.parser.telebirr.TelebirrSmsParser
import com.ivy.sms.model.FinancialTransactionType
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.ints.shouldBeGreaterThan
import org.junit.Test
import java.time.Duration
import java.time.Instant

/**
 * Every message of a generated 6-month inbox must parse to exactly what
 * happened: provider, amount incl. fees, stated balance, time and category.
 */
class SmsCorpusParseTest {

    private val registry = ProviderParserRegistry(
        setOf(CbeSmsParser(), DashenSmsParser(), TelebirrSmsParser(), MpesaSmsParser())
    )
    private val now = Instant.now()
    private val corpus = SmsCorpusGenerator(now).generate()

    private fun parse(sms: FakeSms) = registry.parse(SmsMessage(sms.sender, sms.body, sms.receivedAt))
        ?.let { SmsImporter.validate(it, sms.body) }

    @Test
    fun `every bank SMS parses to what really happened`() {
        val problems = corpus.events.mapNotNull { e ->
            val p = parse(e.sms) ?: return@mapNotNull "not parsed: ${e.sms.body}"
            val time = SmsImporter.timeOf(p, SmsMessage(e.sms.sender, e.sms.body, e.sms.receivedAt))
            when {
                p.provider != e.provider -> "provider ${p.provider} != ${e.provider}: ${e.sms.body}"
                SmsImporter.signedTotalOf(p).compareTo(e.signedTotal) != 0 ->
                    "total ${SmsImporter.signedTotalOf(p)} != ${e.signedTotal}: ${e.sms.body}"
                e.statedBalance != null && p.balanceAfter?.compareTo(e.statedBalance) != 0 ->
                    "balance ${p.balanceAfter} != ${e.statedBalance}: ${e.sms.body}"
                Duration.between(time, e.sms.receivedAt).abs() > Duration.ofMinutes(2) ->
                    "time $time vs received ${e.sms.receivedAt}: ${e.sms.body}"
                (p.type == FinancialTransactionType.CASH_WITHDRAWAL) != (e.toCash != null) ->
                    "withdrawal ${p.type} vs toCash ${e.toCash}: ${e.sms.body}"
                e.toCash != null && p.amount.compareTo(e.toCash) != 0 ->
                    "cash ${p.amount} != ${e.toCash}: ${e.sms.body}"
                e.toCash == null && Categorizer.guess(p)?.displayName != e.category ->
                    "category ${Categorizer.guess(p)?.displayName} != ${e.category}: ${e.sms.body}"
                else -> null
            }
        }
        problems.take(10).shouldBeEmpty()
    }

    @Test
    fun `spam, OTPs, spoofed and broken SMS never become transactions`() {
        val parsed = (corpus.noise).mapNotNull { sms -> parse(sms)?.let { "${it.provider} ${it.amount}: ${sms.body}" } }
        parsed.shouldBeEmpty()
    }

    @Test
    fun `the corpus is big and covers every provider`() {
        val byProvider = corpus.events.groupingBy { it.provider }.eachCount()
        val small = byProvider.filterValues { it < 20 } + com.ivy.sms.model.FinancialProvider.entries
            .filter { it !in byProvider }.associateWith { 0 }
        small.entries.shouldBeEmpty()
        corpus.events.count { it.toCash != null } shouldBeGreaterThan 5
    }
}
