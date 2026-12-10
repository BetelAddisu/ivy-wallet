package com.ivy.sms

import com.ivy.sms.model.SmsMessage
import com.ivy.sms.parser.ProviderParserRegistry
import com.ivy.sms.parser.SmsFixtures
import com.ivy.sms.parser.cbe.CbeSmsParser
import com.ivy.sms.parser.dashen.DashenSmsParser
import com.ivy.sms.parser.mpesa.MpesaSmsParser
import com.ivy.sms.parser.telebirr.TelebirrSmsParser
import io.kotest.matchers.collections.shouldBeEmpty
import io.mockk.mockk
import org.junit.Test
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import kotlin.random.Random

/**
 * Thousands of mangled and random SMS: the pipeline must never crash, never
 * accept an unsafe amount and never date money in the future.
 */
class SmsFuzzTest {

    private val importer = SmsImporter(
        registry = ProviderParserRegistry(
            setOf(CbeSmsParser(), DashenSmsParser(), TelebirrSmsParser(), MpesaSmsParser())
        ),
        recordDao = mockk(),
        writeRecordDao = mockk(),
        identifierDao = mockk(),
        writeIdentifierDao = mockk(),
        ruleDao = mockk(),
        writeRuleDao = mockk(),
        accountRepository = mockk(),
        categoryRepository = mockk(),
        transactionRepository = mockk(),
        accountBalanceUseCase = mockk(),
        dataObserver = mockk(),
    )

    private val seeds = listOf(
        SmsFixtures.Cbe.INCOMING_TRANSFER, SmsFixtures.Cbe.OUTGOING_TRANSFER, SmsFixtures.Cbe.INCOMING_SALARY,
        SmsFixtures.Cbe.GENERIC_DEBIT, SmsFixtures.Cbe.GENERIC_DEBIT_VARIANT,
        SmsFixtures.Telebirr.AIRTIME_RECEIVED, SmsFixtures.Telebirr.PACKAGE_PURCHASE, SmsFixtures.Telebirr.TRANSFER,
        SmsFixtures.Telebirr.AIRTIME_RECHARGE, SmsFixtures.Telebirr.INCOMING_BANK_TRANSFER,
        SmsFixtures.Telebirr.MERCHANT_PURCHASE,
        SmsFixtures.Mpesa.BUNDLE_PURCHASE, SmsFixtures.Mpesa.AIRTIME, SmsFixtures.Mpesa.INCOMING_CBE_TRANSFER,
        SmsFixtures.Mpesa.INCOMING_DASHEN_TRANSFER,
        SmsFixtures.Dashen.INCOMING_FROM_CBE, SmsFixtures.Dashen.TRANSFER_TO_TELEBIRR, SmsFixtures.Dashen.GENERIC_DEBIT,
    )
    private val senders = listOf("CBE", "127", "DashenBank", "MPESA", "+251911000111", "", "telebirr")
    private val alphabet = "0123456789.,ETB ብር፣።ውድ\n\t()-*/:'\"\u0000￿%\$#@!aAzZ"

    @Test
    fun `mutated real SMS never crash and never produce unsafe transactions`() {
        val random = Random(7)
        val problems = mutableListOf<String>()
        repeat(ITERATIONS) {
            val body = mutate(seeds.random(random), random)
            check(SmsMessage(senders.random(random), body, RECEIVED), problems)
        }
        problems.take(5).shouldBeEmpty()
    }

    @Test
    fun `random garbage never crashes`() {
        val random = Random(11)
        val problems = mutableListOf<String>()
        repeat(ITERATIONS) {
            val length = random.nextInt(0, 600)
            val body = (1..length).map { alphabet.random(random) }.joinToString("")
            check(SmsMessage(senders.random(random), body, RECEIVED), problems)
        }
        problems.take(5).shouldBeEmpty()
    }

    @Test
    fun `absurd amounts are rejected`() {
        val problems = mutableListOf<String>()
        listOf("0.00", "0", "-5.00", "1000000000.01", "99999999999999999999.99", "1e12", "١٢٣").forEach { amount ->
            seeds.forEach { seed ->
                val body = Regex("ETB ?[0-9][0-9,]*\\.?[0-9]*").replaceFirst(seed, "ETB $amount")
                senders.forEach { check(SmsMessage(it, body, RECEIVED), problems) }
            }
        }
        problems.take(5).shouldBeEmpty()
    }

    private fun check(message: SmsMessage, problems: MutableList<String>) {
        val parsed = try {
            importer.parse(message)
        } catch (e: Exception) {
            problems += "crash ${e::class.simpleName}: ${message.body}"
            return
        }
        parsed ?: return
        val time = SmsImporter.timeOf(parsed, message)
        when {
            parsed.amount.signum() <= 0 || parsed.amount > MAX -> problems += "amount ${parsed.amount}: ${message.body}"
            SmsImporter.totalOf(parsed) < parsed.amount -> problems += "total < amount: ${message.body}"
            time.isAfter(message.receivedAt.plus(Duration.ofMinutes(10))) -> problems += "future $time"
            SmsImporter.titleOf(parsed).length > MAX_TITLE -> problems += "title too long"
        }
    }

    private fun mutate(seed: String, random: Random): String {
        val chars = StringBuilder(seed)
        repeat(random.nextInt(1, 8)) {
            if (chars.isEmpty()) return@repeat
            val i = random.nextInt(chars.length)
            when (random.nextInt(6)) {
                0 -> chars.deleteCharAt(i)
                1 -> chars.insert(i, alphabet.random(random))
                2 -> chars.setCharAt(i, alphabet.random(random))
                3 -> chars.insert(i, random.nextLong(0, Long.MAX_VALUE).toString())
                4 -> chars.setLength(i)
                else -> chars.append(seed.substring(0, minOf(i, seed.length)))
            }
        }
        return chars.toString()
    }

    private companion object {
        const val ITERATIONS = 5_000
        const val MAX_TITLE = 60
        val MAX = BigDecimal("1000000000")
        val RECEIVED: Instant = Instant.parse("2026-08-10T12:00:00Z")
    }
}
