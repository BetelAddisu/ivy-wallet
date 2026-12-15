package com.ivy.sms.parser.telebirr

import com.ivy.sms.model.FinancialProvider
import com.ivy.sms.model.FinancialTransactionType
import com.ivy.sms.model.ParseConfidence
import com.ivy.sms.model.ParsedFinancialTransaction
import com.ivy.sms.model.SmsMessage
import com.ivy.sms.parser.FinancialSmsParser
import com.ivy.sms.parser.SmsParseUtils
import com.ivy.sms.parser.SmsParseUtils.extractAmount
import com.ivy.sms.parser.SmsParseUtils.extractDateTime
import com.ivy.sms.parser.SmsParseUtils.extractReference
import com.ivy.sms.parser.SmsParseUtils.messageHash
import com.ivy.sms.parser.SmsParseUtils.phoneSuffix
import com.ivy.sms.parser.SmsParseUtils.round2
import java.time.Instant
import java.math.BigDecimal
import javax.inject.Inject

/**
 * Parses Telebirr (Ethio Telecom) SMS notifications.
 *
 * Supported templates:
 *  - airtime received ("You have received ETB 5.00 airtime from 251941147708")
 *  - internet package purchase ("You have paid ETB 5.00 for package Daily Internet Package 120 MB purchase made for 941147708")
 *  - transfer ("You have transferred ETB 156.00 to etenesh asefa (2519****7979) ... service fee is ETB 1.74 and 15% VAT on the service fee is ETB 0.26")
 *  - airtime recharge ("You have recharged ETB 5.00 airtime for 956818188")
 *  - incoming bank transfer ("You have received ETB 770.00 ... from Commercial Bank of Ethiopia to your telebirr Account 251941147708 - Betel Addisu Bitew")
 *  - merchant purchase ("You have paid ETB 3,331.00 for goods purchased from 514965 - KLIK INVESTMENT PLC")
 */
class TelebirrSmsParser @Inject constructor() : FinancialSmsParser {

    override fun canParse(message: SmsMessage): Boolean {
        val body = message.body
        val sender = message.sender.uppercase()
        val isTelebirrSender = sender.contains("TELEBIRR") || sender.contains("TELE")
        val hasTelebirrMarker = body.contains("telebirr", ignoreCase = true) ||
            body.contains("ethio telecom", ignoreCase = true) ||
            body.contains("Thank you for using telebirr", ignoreCase = true)
        val hasTelebirrRef = Regex("\\bDG[A-Z]?\\d[A-Z0-9]{5,}\\b", RegexOption.IGNORE_CASE).containsMatchIn(body) ||
            Regex("\\bDH\\d[A-Z0-9]{5,}\\b", RegexOption.IGNORE_CASE).containsMatchIn(body)
        return isTelebirrSender || hasTelebirrMarker || hasTelebirrRef
    }

    override fun parse(message: SmsMessage): ParsedFinancialTransaction? {
        val body = message.body
        val hash = messageHash(body)
        return parseIncomingBankTransfer(body, hash)
            ?: parseTransfer(body, hash)
            ?: parsePackagePurchase(body, hash)
            ?: parseMerchantPurchase(body, hash)
            ?: parseAirtimeRecharge(body, hash)
            ?: parseAirtimeReceived(body, hash)
    }

    // "You have received ETB 770.00 by transaction number DGS0BQV0Q6 on 2026-07-28 19:48:52 from Commercial Bank of Ethiopia to your telebirr Account 251941147708 - Betel Addisu Bitew"
    private fun parseIncomingBankTransfer(body: String, hash: String): ParsedFinancialTransaction? {
        val regex = Regex(
            "received\\s*ETB\\s*([0-9,.]+).*?from\\s*(.+?)\\s+to your telebirr Account\\s*(2519\\d{8}|09\\d{8}|9\\d{8})\\s*-\\s*([^.]+)",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        val m = regex.find(body) ?: return null
        val amount = extractAmount(m.groupValues[1]) ?: return null
        val sourceDesc = m.groupValues[2].trim().trimEnd(',')
        val destPhone = m.groupValues[3]
        val owner = m.groupValues[4].trim()
        val ref = extractReference(body)
        val time = extractDateTime(body)
        val balance = extractBalance(body)
        return parsed(
            type = FinancialTransactionType.INCOME,
            amount = amount,
            counterpartyName = sourceDesc,
            destinationAccountIdentifier = phoneSuffix(destPhone),
            description = "telebirr account: $owner",
            transactionId = ref,
            timestamp = time,
            balanceAfter = balance,
            hash = hash,
            confidence = ParseConfidence.HIGH
        )
    }

    // "You have transferred ETB 156.00 to etenesh asefa (2519****7979) ... service fee is ETB 1.74 and 15% VAT on the service fee is ETB 0.26"
    private fun parseTransfer(body: String, hash: String): ParsedFinancialTransaction? {
        val regex = Regex(
            "transferred\\s*ETB\\s*([0-9,.]+)\\s*to\\s*(.+?)\\s*\\((2519\\*+\\d{4}|2519\\d{8}|\\d+\\*+\\d+)\\)",
            RegexOption.IGNORE_CASE
        )
        val m = regex.find(body) ?: return null
        val amount = extractAmount(m.groupValues[1]) ?: return null
        val counterparty = m.groupValues[2].trim()
        val dest = m.groupValues[3]
        val fees = extractFees(body)
        val ref = extractReference(body)
        val time = extractDateTime(body)
        val balance = extractBalance(body)
        return parsed(
            type = FinancialTransactionType.TRANSFER,
            amount = amount,
            counterpartyName = counterparty,
            destinationAccountIdentifier = phoneSuffix(dest) ?: SmsParseUtils.accountSuffix(dest),
            fee = fees.serviceCharge,
            vat = fees.vat,
            balanceAfter = balance,
            transactionId = ref,
            timestamp = time,
            hash = hash,
            confidence = ParseConfidence.HIGH
        )
    }

    // "You have paid ETB 5.00 for package Daily Internet Package 120 MB purchase made for 941147708"
    private fun parsePackagePurchase(body: String, hash: String): ParsedFinancialTransaction? {
        val regex = Regex(
            "paid\\s*ETB\\s*([0-9,.]+)\\s*for\\s*package\\s*(.+?)\\s*purchase",
            RegexOption.IGNORE_CASE
        )
        val m = regex.find(body) ?: return null
        val amount = extractAmount(m.groupValues[1]) ?: return null
        val pkg = m.groupValues[2].trim()
        val ref = extractReference(body)
        val time = extractDateTime(body)
        val balance = extractBalance(body)
        return parsed(
            type = FinancialTransactionType.EXPENSE,
            amount = amount,
            description = pkg,
            merchantName = "ethio telecom",
            transactionId = ref,
            timestamp = time,
            balanceAfter = balance,
            hash = hash,
            confidence = ParseConfidence.HIGH
        )
    }

    // "You have paid ETB 3,331.00 for goods purchased from 514965 - KLIK INVESTMENT PLC on …"
    // "You have paid ETB 1,399.98 for Service Fee from 515600 - HAILE AND ALEM … CINEMA BOLE on …"
    // Whatever the merchant calls it ("goods purchased", "Service Fee", …), "from <id> - <name>" is the shop.
    private fun parseMerchantPurchase(body: String, hash: String): ParsedFinancialTransaction? {
        val regex = Regex(
            "paid\\s*ETB\\s*([0-9,.]+)\\s*for\\s+(?!package\\b).{1,60}?\\s+from\\s*(\\d+)\\s*-\\s*(.+?)\\s+on\\s+\\d",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        val m = regex.find(body) ?: return null
        val amount = extractAmount(m.groupValues[1]) ?: return null
        val merchantId = m.groupValues[2]
        val merchantName = m.groupValues[3].replace(Regex("\\s+"), " ").trim()
        val ref = extractReference(body)
        val time = extractDateTime(body)
        val balance = extractBalance(body)
        return parsed(
            type = FinancialTransactionType.EXPENSE,
            amount = amount,
            merchantName = merchantName,
            merchantId = merchantId,
            transactionId = ref,
            timestamp = time,
            balanceAfter = balance,
            hash = hash,
            confidence = ParseConfidence.HIGH
        )
    }

    // "You have recharged ETB 5.00 airtime for 956818188"
    private fun parseAirtimeRecharge(body: String, hash: String): ParsedFinancialTransaction? {
        val regex = Regex(
            "recharged\\s*ETB\\s*([0-9,.]+)\\s*airtime for\\s*(\\d+)",
            RegexOption.IGNORE_CASE
        )
        val m = regex.find(body) ?: return null
        val amount = extractAmount(m.groupValues[1]) ?: return null
        val forPhone = m.groupValues[2]
        val ref = extractReference(body)
        val time = extractDateTime(body)
        return parsed(
            type = FinancialTransactionType.EXPENSE,
            amount = amount,
            description = "Airtime recharge for $forPhone",
            merchantName = "ethio telecom",
            transactionId = ref,
            timestamp = time,
            hash = hash,
            confidence = ParseConfidence.HIGH
        )
    }

    // "You have received ETB 5.00 airtime from 251941147708"
    private fun parseAirtimeReceived(body: String, hash: String): ParsedFinancialTransaction? {
        val regex = Regex(
            "received\\s*ETB\\s*([0-9,.]+)\\s*airtime from\\s*(2519\\d{8}|09\\d{8}|9\\d{8})",
            RegexOption.IGNORE_CASE
        )
        val m = regex.find(body) ?: return null
        val amount = extractAmount(m.groupValues[1]) ?: return null
        val fromPhone = m.groupValues[2]
        val ref = extractReference(body)
        val time = extractDateTime(body)
        return parsed(
            type = FinancialTransactionType.INCOME,
            amount = amount,
            counterpartyName = fromPhone,
            description = "Airtime received",
            transactionId = ref,
            timestamp = time,
            hash = hash,
            confidence = ParseConfidence.HIGH
        )
    }

    private data class TelebirrFees(
        val serviceCharge: BigDecimal?,
        val vat: BigDecimal?,
    )

    private fun extractFees(body: String): TelebirrFees {
        val serviceCharge = Regex(
            "service fee is\\s*ETB\\s*([0-9,.]+)", RegexOption.IGNORE_CASE
        ).find(body)?.let { extractAmount(it.groupValues[1]) }
        val vat = Regex(
            "VAT on the service fee is\\s*ETB\\s*([0-9,.]+)", RegexOption.IGNORE_CASE
        ).find(body)?.let { extractAmount(it.groupValues[1]) }
        return TelebirrFees(serviceCharge, vat)
    }

    private fun extractBalance(body: String): BigDecimal? {
        val regex = Regex(
            "balance is\\s*ETB\\s*([0-9,.]+)", RegexOption.IGNORE_CASE
        )
        return regex.find(body)?.let { extractAmount(it.groupValues[1]) }
    }

    private fun parsed(
        type: FinancialTransactionType,
        amount: BigDecimal,
        counterpartyName: String? = null,
        destinationAccountIdentifier: String? = null,
        description: String? = null,
        merchantName: String? = null,
        merchantId: String? = null,
        fee: BigDecimal? = null,
        vat: BigDecimal? = null,
        balanceAfter: BigDecimal? = null,
        transactionId: String? = null,
        timestamp: Instant? = null,
        hash: String,
        confidence: ParseConfidence,
    ): ParsedFinancialTransaction = ParsedFinancialTransaction(
        provider = FinancialProvider.TELEBIRR,
        transactionId = transactionId,
        timestamp = timestamp,
        type = type,
        amount = round2(amount),
        currency = SmsParseUtils.etbCurrency,
        fee = fee?.let(::round2),
        vat = vat?.let(::round2),
        disasterRecoveryFee = null,
        totalAmount = null,
        balanceAfter = balanceAfter?.let(::round2),
        sourceAccountIdentifier = null,
        destinationAccountIdentifier = destinationAccountIdentifier,
        counterpartyName = counterpartyName,
        merchantName = merchantName,
        merchantId = merchantId,
        description = description,
        rawMessageHash = hash,
        confidence = confidence,
    )
}
