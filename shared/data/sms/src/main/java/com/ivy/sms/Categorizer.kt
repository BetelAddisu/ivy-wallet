package com.ivy.sms

import com.ivy.sms.model.FinancialTransactionType
import com.ivy.sms.model.ParsedFinancialTransaction

/**
 * The categories Ivy auto-assigns from SMS. Names match Ivy's default
 * categories where they overlap, so existing categories are reused.
 */
@Suppress("MagicNumber")
enum class SmsCategory(
    val displayName: String,
    val icon: String,
    val color: Long,
) {
    AIRTIME("Airtime & Data", "connect", 0xFF5C3DF5),
    TRANSPORT("Transport", "transport", 0xFFF5D018),
    FOOD("Food & Drinks", "fooddrink", 0xFF12B880),
    GROCERIES("Groceries", "groceries", 0xFF63D29B),
    BILLS("Bills & Fees", "bills", 0xFFF53D3D),
    SHOPPING("Shopping", "shopping", 0xFF5C3DF5),
    HEALTH("Health", "health", 0xFF8F75FF),
    EDUCATION("Education", "education", 0xFF4F68F5),
    SALARY("Salary", "work", 0xFF12B880),
    ENTERTAINMENT("Entertainment", "game", 0xFFF29F30),
}

/**
 * Offline, keyword-based guess of a category for a parsed SMS.
 *
 * Returns null when it isn't sure: those transactions are saved without a
 * category and the user is asked once. Their answer is remembered per
 * merchant (see [SmsImporter.categorize]) so the same merchant is never asked twice.
 */
object Categorizer {

    private val keywords: List<Pair<SmsCategory, List<String>>> = listOf(
        SmsCategory.AIRTIME to listOf(
            "airtime", "recharge", "top up", "top-up", "topup", "ethio telecom",
            "ethiotelecom", "ethio-telecom", "safaricom", "internet package",
            "data package", "daily internet", "weekly internet", "monthly internet",
            "voice package", "mobile card", "የአየር ሰዓት", "ጥቅል", "ኢትዮ ቴሌኮም", "ሳፋሪኮም",
        ),
        SmsCategory.TRANSPORT to listOf(
            "ride", "feres", "zayride", "yango", "uber", "taxi", "fuel", "petrol",
            "benzine", "gas station", "total energies", "totalenergies", "noc ethiopia",
            "oil libya", "ethiopian airlines", "airline",
        ),
        SmsCategory.FOOD to listOf(
            "restaurant", "cafe", "café", "coffee", "kaldi", "pizza", "burger",
            "bakery", "juice", "deliver addis", "beu delivery", "lunch", "dinner", "breakfast",
        ),
        SmsCategory.ENTERTAINMENT to listOf(
            "cinema", "cinemas", "movie", "movies", "theatre", "theater", "netflix", "showmax", "concert",
        ),
        SmsCategory.GROCERIES to listOf(
            "supermarket", "super market", "minimarket", "mini market", "grocery",
            "shoa", "queens", "safeway", "fresh corner",
        ),
        SmsCategory.BILLS to listOf(
            "electric", "eeu", "electricity", "water", "aawsa", "dstv", "canal+",
            "canal plus", "gotv", "bill payment", "utility",
        ),
        SmsCategory.HEALTH to listOf(
            "pharmacy", "hospital", "clinic", "medical", "laboratory", "ፋርማሲ",
        ),
        SmsCategory.EDUCATION to listOf(
            "school", "academy", "university", "college", "tuition",
        ),
        SmsCategory.SALARY to listOf(
            "salary", "payroll", "payrol",
        ),
    )

    fun guess(parsed: ParsedFinancialTransaction): SmsCategory? {
        return guess(textOf(parsed), parsed.type)
    }

    /** Same rules on free text, e.g. the note the user typed in the bank app. */
    fun guess(rawText: String, type: FinancialTransactionType): SmsCategory? {
        val text = rawText.lowercase()
        if (text.isBlank()) return null
        val match = rules.firstOrNull { (_, matchers) -> matchers.any { it(text) } }?.first
        return when (type) {
            // Only salary-like keywords make an income certain.
            FinancialTransactionType.INCOME,
            FinancialTransactionType.UNKNOWN_CREDIT -> match.takeIf { it == SmsCategory.SALARY }
            // A salary keyword on a debit is noise (e.g. "paid payroll" fees).
            else -> match.takeIf { it != SmsCategory.SALARY }
        }
    }

    /**
     * The "who" of a transaction used to remember the user's answer:
     * merchant > counterparty > description. Null when there is nothing
     * stable to key on (e.g. a bare "account debited" SMS).
     */
    fun merchantKey(parsed: ParsedFinancialTransaction): String? {
        val raw = parsed.merchantName ?: parsed.counterpartyName ?: return null
        val key = raw.lowercase()
            .replace(NonWord, " ")
            .replace(Spaces, " ")
            .trim()
        return key.takeIf { it.length >= MIN_KEY_LENGTH }
    }

    /** Latin keywords match whole words only ("ride" must not match "pride"). */
    private val rules: List<Pair<SmsCategory, List<(String) -> Boolean>>> =
        keywords.map { (category, words) -> category to words.map(::matcher) }

    private fun matcher(keyword: String): (String) -> Boolean {
        val latin = keyword.all { it.code < LATIN_LIMIT }
        return if (latin) {
            val regex = Regex("(?<!\\p{L})${Regex.escape(keyword)}(?!\\p{L})")
            regex::containsMatchIn
        } else {
            { text -> keyword in text }
        }
    }

    private fun textOf(parsed: ParsedFinancialTransaction): String =
        listOfNotNull(parsed.merchantName, parsed.description, parsed.counterpartyName)
            .joinToString(" ")

    private val NonWord = Regex("[^\\p{L}\\p{N} ]")
    private val Spaces = Regex("\\s+")
    private const val MIN_KEY_LENGTH = 3
    private const val LATIN_LIMIT = 0x250
}
