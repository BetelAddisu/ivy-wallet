package com.ivy.sms

import com.ivy.sms.model.FinancialTransactionType
import com.ivy.sms.model.ParsedFinancialTransaction

/**
 * Short, readable transaction titles. The account tag in Ivy already says
 * which bank it was, so the title only says what or who:
 * "Alem Cinema Bole", "To Etenesh Asefa", "Airtime top-up", "Payment".
 *
 * Only the title is cleaned up; the learned category rules still key on the
 * raw name ([Categorizer.merchantKey]), so old answers keep working.
 */
object SmsTitles {

    const val WITHDRAWAL = "Cash withdrawal"
    const val PAYMENT = "Payment"
    const val RECEIVED = "Money received"
    private const val AIRTIME = "Airtime top-up"
    private const val DATA = "Data bundle"
    private const val MAX = 60

    fun of(parsed: ParsedFinancialTransaction): String {
        val merchant = parsed.merchantName?.takeIf { it.isNotBlank() }
        val who = parsed.counterpartyName?.takeIf { it.isNotBlank() }
        val credit = parsed.type == FinancialTransactionType.INCOME ||
            parsed.type == FinancialTransactionType.UNKNOWN_CREDIT
        return when {
            parsed.type == FinancialTransactionType.CASH_WITHDRAWAL -> WITHDRAWAL
            merchant != null && isTelecom(merchant) -> telecom(merchant, parsed.description)
            merchant != null -> name(merchant)
            who != null && parsed.type == FinancialTransactionType.TRANSFER -> "To ${name(who)}"
            who != null -> "From ${name(who)}"
            !parsed.description.isNullOrBlank() -> parsed.description.orEmpty()
            credit -> RECEIVED
            else -> PAYMENT
        }.take(MAX)
    }

    /**
     * "HAILE AND ALEM INTERNATIONAL PLC ALEM CINEMA BOLE" -> "Alem Cinema Bole" (the brand after the company),
     * "KLIK INVESTMENT PLC" -> "Klik Investment", "Commercial Bank Of Ethiopia - Bethel Addisu" ->
     * "Bethel Addisu (CBE)", "Other Bank (CBE)" -> "CBE", "etenesh asefa" -> "Etenesh Asefa".
     */
    fun name(raw: String): String {
        val clean = raw.replace(Spaces, " ").trim().trim('-', ',', '.', ' ')
        OtherBank.matchEntire(clean)?.let { return bank(it.groupValues[1]) }
        val viaBank = clean.split(" - ", limit = 2)
        val result = if (viaBank.size == 2 && isBank(viaBank[0]) && viaBank[1].isNotBlank()) {
            "${person(viaBank[1])} (${bank(viaBank[0])})"
        } else if (isBank(clean)) {
            bank(clean)
        } else {
            person(company(clean))
        }
        return result.ifBlank { clean }
    }

    /** Drops "PLC", "S.C.", "Share Company", … and keeps the brand when one follows it. */
    private fun company(text: String): String {
        val match = CompanySuffix.findAll(text).lastOrNull() ?: return text
        val after = text.substring(match.range.last + 1).trim().trim('-', ',', '.', ' ')
        val before = text.substring(0, match.range.first).trim().trim('-', ',', ' ')
        return when {
            after.length >= MIN_BRAND -> after
            before.isNotEmpty() -> before
            else -> text
        }
    }

    private fun bank(text: String): String {
        val lower = text.lowercase()
        return KnownBanks.firstOrNull { (key, _) -> key in lower }?.second
            ?: person(company(text.replace(BankWords, "").trim()).ifBlank { text })
    }

    private fun isBank(text: String): Boolean {
        val lower = text.lowercase()
        return BankWord.containsMatchIn(lower) || KnownBanks.any { (key, _) -> key in lower }
    }

    private fun isTelecom(merchant: String): Boolean {
        val lower = merchant.lowercase()
        return Telecoms.any { it in lower }
    }

    private fun telecom(merchant: String, description: String?): String {
        val desc = description?.trim().orEmpty()
        return when {
            desc.contains("airtime", ignoreCase = true) -> AIRTIME
            desc.contains("mobile data", ignoreCase = true) -> DATA
            desc.isNotEmpty() -> desc
            else -> person(merchant)
        }
    }

    /** Title case, but only for ALL CAPS or all lower names, so "iPhone Store" stays as typed. */
    private fun person(text: String): String {
        val letters = text.filter { it.isLetter() }
        if (letters.isEmpty() || (letters != letters.uppercase() && letters != letters.lowercase())) return text
        return text.lowercase().split(' ').mapIndexed { i, word ->
            when {
                word.uppercase() in Acronyms -> word.uppercase()
                i > 0 && word in SmallWords -> word
                else -> word.replaceFirstChar { it.titlecase() }
            }
        }.joinToString(" ")
    }

    private val Spaces = Regex("\\s+")
    private val OtherBank = Regex("other bank\\s*\\((.+)\\)", RegexOption.IGNORE_CASE)
    private val CompanySuffix = Regex(
        "(?<![\\p{L}])(?:p\\.?\\s?l\\.?\\s?c\\.?|s\\.\\s?c\\.?|sc|share\\s+company|ltd\\.?|limited|" +
            "private\\s+limited\\s+company|plc)(?![\\p{L}])",
        RegexOption.IGNORE_CASE
    )
    private val BankWord = Regex("(?<!\\p{L})bank(?!\\p{L})")
    private val BankWords = Regex("\\b(?:bank|s\\.?c\\.?)\\b", RegexOption.IGNORE_CASE)
    private val KnownBanks = listOf(
        "commercial bank of ethiopia" to "CBE",
        "dashen bank" to "Dashen",
        "awash bank" to "Awash",
        "bank of abyssinia" to "Abyssinia",
        "wegagen bank" to "Wegagen",
        "hibret bank" to "Hibret",
        "nib international bank" to "Nib",
        "cooperative bank of oromia" to "Coopbank",
        "zemen bank" to "Zemen",
        "amhara bank" to "Amhara Bank",
    )
    private val Telecoms = listOf("ethio telecom", "ethiotelecom", "safaricom")
    private val SmallWords = setOf("and", "of", "the", "for", "de", "la")
    private val Acronyms = setOf("CBE", "EEU", "AAWSA", "DSTV", "ATM", "NOC", "TV", "II", "III", "ETB", "UN", "USA")
    private const val MIN_BRAND = 3
}
