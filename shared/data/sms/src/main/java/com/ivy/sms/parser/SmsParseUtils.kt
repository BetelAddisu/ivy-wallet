package com.ivy.sms.parser

import java.math.BigDecimal
import java.math.RoundingMode
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.util.Locale

/**
 * Shared, dependency-free helpers for SMS parsing. All functions are tolerant
 * of extra whitespace, thousands separators and mixed Amharic/English content.
 */
internal object SmsParseUtils {

    private const val ETB = "ETB"

    /**
     * Extracts the first monetary amount mentioned after [marker], parsing
     * "ETB 470.00", "ETB470.00", "ETB2,948.43", "5.00 ብር" etc.
     *
     * @param marker optional regex fragment used to locate the amount; when
     * null the first amount-looking token in [text] is returned.
     */
    fun extractAmount(text: String, marker: String? = null): BigDecimal? {
        val source = marker?.let { m ->
            Regex(m, RegexOption.IGNORE_CASE).find(text)?.let { mr ->
                text.substring(mr.range.first)
            }
        } ?: text

        // "ETB 2,948.43", "ETB2,948.43", "5.00 ብር", "300.00 ብር"
        val amountRegex = Regex(
            "(?:ETB|ብር)?\\s*([0-9][0-9,]*(?:\\.\\d+)?)(?:\\s*ብር)?",
            RegexOption.IGNORE_CASE
        )
        val match = amountRegex.find(source) ?: return null
        return parseAmount(match.groupValues[1])
    }

    /**
     * Parses "2,948.43" / "470.00" / "470" into a [BigDecimal], or null.
     */
    fun parseAmount(raw: String): BigDecimal? {
        val cleaned = raw.replace(",", "").replace(" ", "").trim()
        return cleaned.toBigDecimalOrNull()
    }

    /**
     * Extracts a masked account identifier such as "1**1964", "1****1964",
     * "5387**011", "5387****011" — any digit run preceded by asterisks or a
     * leading digit. Returns the matched substring (kept masked).
     */
    fun extractMaskedAccount(text: String): String? {
        val patterns = listOf(
            Regex("\\d+\\*{2,}\\d+"),
            Regex("\\b\\d{1,4}\\*{2,}\\d{2,6}\\b"),
            Regex("account\\s+(\\d+\\*+\\d+)", RegexOption.IGNORE_CASE)
        )
        for (p in patterns) {
            val m = p.find(text)
            if (m != null) {
                val value = if (m.groupValues.size > 1 && m.groupValues[1].isNotEmpty()) {
                    m.groupValues[1]
                } else {
                    m.value
                }
                return value
            }
        }
        return null
    }

    /**
     * Normalized account suffix used for matching. Only the unmasked tail
     * digits are ever stored (never the full account/phone number).
     *
     * For masked identifiers such as "1**1964" or "5387****011" the suffix is
     * taken from the digit run *after* the asterisks (the unmasked tail), not
     * from the concatenation of prefix+suffix digits — otherwise "5387****011"
     * would wrongly yield "7011" instead of "011". Providers use different
     * tail lengths (CBE 4 digits, Dashen 3), so any non-empty digit tail is
     * accepted; matching compares the stored suffix verbatim.
     */
    fun accountSuffix(masked: String): String? {
        // If the identifier is masked, prefer the digit run following the
        // last block of asterisks (the unmasked tail).
        if ('*' in masked) {
            val afterMask = masked.substringAfterLast('*')
            val tailDigits = afterMask.filter { it.isDigit() }
            if (tailDigits.isNotEmpty()) return tailDigits
        }
        // No mask (or empty tail) — fall back to the last 4 digits of the
        // full run, so a plain account/phone number is still reduced.
        val digits = masked.filter { it.isDigit() }
        return digits.takeIf { it.length >= 4 }?.takeLast(4)
    }

    /**
     * Extracts a phone number such as "251941147708", "+251941147708",
     * "956818188" or "941147708" and returns its 4-digit suffix.
     */
    fun phoneSuffix(text: String): String? {
        val phoneRegex = Regex("(?:\\+?251|0)?9\\d{8}")
        val match = phoneRegex.find(text) ?: return null
        return match.value.filter { it.isDigit() }.takeLast(4)
    }

    /**
     * Extracts the full phone number (digits only) when present, e.g. for
     * counterparty/destination display. Used only in-memory, never persisted
     * in full.
     */
    fun phoneNumber(text: String): String? {
        val phoneRegex = Regex("(?:\\+?251|0)?9\\d{8}")
        return phoneRegex.find(text)?.value?.filter { it.isDigit() }
    }

    /**
     * Parses a transaction reference such as "DH60KHUWLK", "DGS0BQV0Q6",
     * "DGF0V1SRNA", "387LTWS2619600Wl", "UGI3C7QIJV".
     */
    fun extractReference(text: String): String? {
        val patterns = listOf(
            Regex("transaction\\s+(?:number|reference|id)\\s+is\\s+([A-Z0-9]{6,})", RegexOption.IGNORE_CASE),
            Regex("transaction\\s+reference\\s+(\\S+)", RegexOption.IGNORE_CASE),
            Regex("\\b(DG[A-Z]?\\d[A-Z0-9]{5,})\\b", RegexOption.IGNORE_CASE),
            Regex("\\b(DH\\d[A-Z0-9]{5,})\\b", RegexOption.IGNORE_CASE),
            Regex("\\b(UGI[A-Z0-9]{4,})\\b", RegexOption.IGNORE_CASE),
            Regex("\\b(\\d{3}LTWS\\d+[A-Za-z]+)\\b"),
            Regex("የገንዘብ ዝውውር መለያ ቁጥር\\s+([A-Z0-9]+)", RegexOption.IGNORE_CASE)
        )
        for (p in patterns) {
            val m = p.find(text)
            if (m != null) {
                val ref = if (m.groupValues.size > 1 && m.groupValues[1].isNotEmpty()) {
                    m.groupValues[1]
                } else {
                    m.value
                }
                return ref.trim().removeSuffix(".")
            }
        }
        return null
    }

    /**
     * Parses dates/times appearing in the supported SMS formats:
     * "06/08/2026 13:34:09", "2026-07-28 19:48:52", "15/07/2026 at 05:18:19 PM",
     * "18/7/26 በ9:39 PM", "26/6/26 በ 7:59 AM".
     *
     * @param zone time zone to interpret the local wall-clock time in
     * (Ethiopia/Addis_Ababa by default).
     */
    private fun caseInsensitive(pattern: String): DateTimeFormatter = DateTimeFormatterBuilder()
        .parseCaseInsensitive()
        .appendPattern(pattern)
        .toFormatter(Locale.US)

    fun extractDateTime(text: String, zone: ZoneId = ZoneId.of("Africa/Addis_Ababa")): Instant? {
        // Try full date-time patterns first
        val dateTimeRegexes = listOf(
            Regex("(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2})"),
            Regex("(\\d{1,2}/\\d{1,2}/\\d{4} \\d{2}:\\d{2}:\\d{2})"),
            Regex("(\\d{1,2}/\\d{1,2}/\\d{4} at \\d{1,2}:\\d{2}:\\d{2} [AP]M)", RegexOption.IGNORE_CASE),
            Regex("(\\d{1,2}/\\d{1,2}/\\d{2}) \\D{0,3}(\\d{1,2}:\\d{2} [AP]M)", RegexOption.IGNORE_CASE)
        )

        for ((regex, pattern) in dateTimeRegexes.zip(
            listOf("yyyy-MM-dd H:mm:ss", "d/M/yyyy H:mm:ss", "d/M/yyyy 'at' h:mm:ss a", null)
        )) {
            val m = regex.find(text)
            if (m != null) {
                val dateStr = m.groupValues[1]
                val timeStr = if (m.groupValues.size > 2) m.groupValues[2] else null
                if (pattern != null) {
                    // Keep the time of day: same-day SMS must stay in order.
                    runCatching {
                        LocalDateTime.parse(dateStr, caseInsensitive(pattern))
                    }
                } else {
                    // dd/MM/yy + h:mm a
                    val dp = m.groupValues[1]
                    val date = runCatching {
                        val parts = dp.split("/")
                        LocalDate.of(
                            2000 + parts[2].toInt(),
                            parts[1].toInt(),
                            parts[0].toInt()
                        )
                    }.getOrNull()
                    val time = runCatching {
                        LocalTime.parse(
                            timeStr?.uppercase(Locale.US) ?: "",
                            DateTimeFormatter.ofPattern("h:mm a", Locale.US)
                        )
                    }.getOrNull()
                    if (date != null && time != null) runCatching { date.atTime(time) } else null
                }?.getOrNull()?.let { ldt ->
                    return ldt.atZone(zone).toInstant()
                }
            }
        }
        return null
    }

    /**
     * SHA-256 of the normalized message body (whitespace collapsed, trimmed).
     * Used as a deduplication fingerprint.
     */
    fun messageHash(body: String): String {
        val normalized = body.trim().replace(Regex("\\s+"), " ")
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(normalized.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    /**
     * Rounds a [BigDecimal] to 2 decimal places for storage/comparison.
     */
    fun round2(value: BigDecimal): BigDecimal = value.setScale(2, RoundingMode.HALF_UP)

    /** A debit whose stated amount already contains its fees. */
    data class IncludedFees(
        val principal: BigDecimal,
        val serviceCharge: BigDecimal,
        val disasterRecovery: BigDecimal?,
        val vat: BigDecimal?,
        val total: BigDecimal,
    )

    /**
     * "debited with ETB 4016.8 including Service charge ETB14.00ETB0.70 and VAT(15%) ETB2.10"
     * (CBE ATM; Dashen assumed to match). The first number after "Service charge" is
     * the charge, a second one the 5% disaster-recovery fee on it (14.00 × 5% = 0.70),
     * then the VAT. Null when [stated] doesn't say "including Service charge" or the
     * fees don't fit inside it.
     */
    fun extractIncludedFees(body: String, stated: BigDecimal): IncludedFees? {
        val start = Regex("including\\s*Service (?:charge|fee)s?", RegexOption.IGNORE_CASE).find(body)
            ?: return null
        val rest = body.substring(start.range.last + 1)
        val vatMatch = Regex("VAT\\s*\\(?\\s*15\\s*%\\s*\\)?", RegexOption.IGNORE_CASE).find(rest)
        val chargeText = rest.substring(0, vatMatch?.range?.first ?: minOf(rest.length, MAX_FEE_TEXT))
        val charges = FEE_NUMBER.findAll(chargeText).mapNotNull { extractAmount(it.value) }.toList()
        val vat = vatMatch?.let { FEE_NUMBER.find(rest.substring(it.range.last + 1))?.value }
            ?.let { extractAmount(it) }
        val drrf = charges.getOrNull(1)
        val fees = listOfNotNull(charges.firstOrNull(), drrf, vat).fold(BigDecimal.ZERO, BigDecimal::add)
        return charges.firstOrNull()
            ?.takeIf { fees.signum() > 0 && fees < stated }
            ?.let { service -> IncludedFees(round2(stated - fees), service, drrf, vat, round2(stated)) }
    }

    private val FEE_NUMBER = Regex("[0-9][0-9,]*(?:\\.[0-9]+)?")
    private const val MAX_FEE_TEXT = 60

    /** Ethiopian Birr currency code. */
    val etbCurrency: String = ETB
}
