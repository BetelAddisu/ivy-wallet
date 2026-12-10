package com.ivy.sms.parser.dashen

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
import java.math.BigDecimal
import javax.inject.Inject

/**
 * Parses Dashen Bank / Dashen SuperApp SMS notifications.
 *
 * Supported templates:
 *  - incoming from other bank ("Account '5387**011' has been credited with ETB 3,350.00 from Other Bank (CBE)")
 *  - outgoing transfer to telebirr ("transferred ETB 3,345.00 from your account 5387**011 to ... tele birr account +251941147708 ... transaction reference 387LTWS2619600Wl. service charge ... VAT ... DRRF ...")
 *  - generic debit ("your account 5387****011 has been debited with ETB 4,000.00 ... service fee ... VAT ... DRRF fee ...")
 */
class DashenSmsParser @Inject constructor() : FinancialSmsParser {

    override fun canParse(message: SmsMessage): Boolean {
        val body = message.body
        val sender = message.sender.uppercase()
        val isDashenSender = sender.contains("DASHEN")
        val hasDashenMarker = body.contains("Dashen", ignoreCase = true)
        val hasDashenStructure = body.contains("account", ignoreCase = true) &&
            (body.contains("credited with", ignoreCase = true) ||
                body.contains("debited with", ignoreCase = true) ||
                body.contains("transferred", ignoreCase = true)) &&
            body.contains("ETB", ignoreCase = true) &&
            (body.contains("current balance", ignoreCase = true) ||
                body.contains("service charge", ignoreCase = true) ||
                body.contains("service fee", ignoreCase = true) ||
                body.contains("DRRF", ignoreCase = true))
        // Generic wording is shared with other providers: don't claim theirs.
        val otherProvider = body.contains("telebirr", ignoreCase = true) ||
            body.contains("transaction number is", ignoreCase = true) ||
            body.contains("E-Money", ignoreCase = true) ||
            body.contains("Banking with CBE", ignoreCase = true)
        return isDashenSender || hasDashenMarker || (hasDashenStructure && !otherProvider)
    }

    override fun parse(message: SmsMessage): ParsedFinancialTransaction? {
        val body = message.body
        val hash = messageHash(body)
        return parseIncomingFromOtherBank(body, hash)
            ?: parseOutgoingTransfer(body, hash)
            ?: parseGenericDebit(body, hash)
    }

    // "Your Account '5387**011' has been credited with ETB 3,350.00 from Other Bank (CBE) on 15/07/2026 at 05:18:19 PM"
    private fun parseIncomingFromOtherBank(body: String, hash: String): ParsedFinancialTransaction? {
        val regex = Regex(
            "Account\\s*'([0-9*]+)'\\s*has been credited with\\s*ETB\\s*([0-9,.]+)\\s*from\\s*(.+?)\\s+on\\s",
            RegexOption.IGNORE_CASE
        )
        val m = regex.find(body) ?: return null
        val account = m.groupValues[1]
        val amount = extractAmount(m.groupValues[2]) ?: return null
        val sourceDesc = m.groupValues[3].trim()
        val balance = extractBalance(body)
        val time = extractDateTime(body)
        return parsed(
            type = FinancialTransactionType.INCOME,
            amount = amount,
            destinationAccountIdentifier = account,
            counterpartyName = sourceDesc,
            balanceAfter = balance,
            timestamp = time,
            hash = hash,
            confidence = ParseConfidence.HIGH
        )
    }

    // "transferred ETB 3,345.00 from your account 5387**011 to Betel Addisu Bitew tele birr account +251941147708 ... transaction reference 387LTWS2619600Wl. service charge is ETB 5, VAT (15%) ETB 0.75 and DRRF (5%) ETB 0.25"
    private fun parseOutgoingTransfer(body: String, hash: String): ParsedFinancialTransaction? {
        val regex = Regex(
            "transferred\\s*ETB\\s*([0-9,.]+)\\s*from your account\\s*([0-9*]+)\\s*to\\s*(.+?)\\s+(?:tele\\s*birr|telebirr)\\s*account\\s*\\+?(2519\\d{8}|09\\d{8})",
            RegexOption.IGNORE_CASE
        )
        val m = regex.find(body) ?: return null
        val amount = extractAmount(m.groupValues[1]) ?: return null
        val sourceAccount = m.groupValues[2]
        val counterparty = m.groupValues[3].trim()
        val destPhone = m.groupValues[4]
        val fees = extractFees(body)
        val balance = extractBalance(body)
        val ref = extractReference(body)
        val time = extractDateTime(body)
        return parsed(
            type = FinancialTransactionType.TRANSFER,
            amount = amount,
            sourceAccountIdentifier = sourceAccount,
            destinationAccountIdentifier = phoneSuffix(destPhone),
            counterpartyName = counterparty,
            fee = fees.serviceCharge,
            vat = fees.vat,
            disasterRecoveryFee = fees.drrf,
            totalAmount = fees.total ?: round2(
                amount + (fees.serviceCharge ?: BigDecimal.ZERO) +
                    (fees.vat ?: BigDecimal.ZERO) + (fees.drrf ?: BigDecimal.ZERO)
            ),
            balanceAfter = balance,
            transactionId = ref,
            timestamp = time,
            hash = hash,
            confidence = ParseConfidence.HIGH
        )
    }

    // "your account 5387****011 has been debited with ETB 4,000.00 ... service fee of ETB 16, VAT of ETB 2.4 and DRRF fee of ETB 0.8"
    private fun parseGenericDebit(body: String, hash: String): ParsedFinancialTransaction? {
        val regex = Regex(
            "account\\s*([0-9*]+)\\s*has been debited with\\s*ETB\\s*([0-9,.]+)",
            RegexOption.IGNORE_CASE
        )
        val m = regex.find(body) ?: return null
        val account = m.groupValues[1]
        val amount = extractAmount(m.groupValues[2]) ?: return null
        val balance = extractBalance(body)
        val time = extractDateTime(body)
        // Assumed to match CBE's "... with ETB 4016.8 including Service charge ... VAT(15%) ...":
        // there the fees are inside the stated amount.
        val included = SmsParseUtils.extractIncludedFees(body, amount)
        val fees = included?.let { DashenFees(it.serviceCharge, it.vat, it.disasterRecovery, it.total) }
            ?: extractFees(body)
        val principal = included?.principal ?: amount
        return parsed(
            type = FinancialTransactionType.UNKNOWN_DEBIT,
            amount = principal,
            sourceAccountIdentifier = account,
            fee = fees.serviceCharge,
            vat = fees.vat,
            disasterRecoveryFee = fees.drrf,
            totalAmount = fees.total ?: round2(
                principal + (fees.serviceCharge ?: BigDecimal.ZERO) +
                    (fees.vat ?: BigDecimal.ZERO) + (fees.drrf ?: BigDecimal.ZERO)
            ),
            balanceAfter = balance,
            timestamp = time,
            hash = hash,
            confidence = ParseConfidence.MEDIUM
        )
    }

    private data class DashenFees(
        val serviceCharge: BigDecimal?,
        val vat: BigDecimal?,
        val drrf: BigDecimal?,
        val total: BigDecimal?,
    )

    private fun extractFees(body: String): DashenFees {
        val serviceCharge = Regex(
            "service (?:charge|fee)(?:\\s*is)?\\s*(?:of\\s*)?ETB\\s*([0-9,.]+)",
            RegexOption.IGNORE_CASE
        ).find(body)?.let { extractAmount(it.groupValues[1]) }
        val vat = Regex(
            "VAT(?:\\s*\\(?15%\\)?)?(?:\\s*(?:is|of))*\\s*ETB\\s*([0-9,.]+)",
            RegexOption.IGNORE_CASE
        ).find(body)?.let { extractAmount(it.groupValues[1]) }
        val drrf = Regex(
            "DRRF(?:\\s*\\(?5%\\)?)?(?:\\s*(?:is|fee|of))*\\s*ETB\\s*([0-9,.]+)",
            RegexOption.IGNORE_CASE
        ).find(body)?.let { extractAmount(it.groupValues[1]) }
        val total = Regex("total of\\s*ETB\\s*([0-9,.]+)", RegexOption.IGNORE_CASE)
            .find(body)?.let { extractAmount(it.groupValues[1]) }
        return DashenFees(serviceCharge, vat, drrf, total)
    }

    private fun extractBalance(body: String): BigDecimal? {
        val regex = Regex("current balance is\\s*ETB\\s*([0-9,.]+)", RegexOption.IGNORE_CASE)
        return regex.find(body)?.let { extractAmount(it.groupValues[1]) }
    }

    private fun parsed(
        type: FinancialTransactionType,
        amount: BigDecimal,
        sourceAccountIdentifier: String? = null,
        destinationAccountIdentifier: String? = null,
        counterpartyName: String? = null,
        fee: BigDecimal? = null,
        vat: BigDecimal? = null,
        disasterRecoveryFee: BigDecimal? = null,
        totalAmount: BigDecimal? = null,
        balanceAfter: BigDecimal? = null,
        transactionId: String? = null,
        timestamp: java.time.Instant? = null,
        hash: String,
        confidence: ParseConfidence,
    ): ParsedFinancialTransaction = ParsedFinancialTransaction(
        provider = FinancialProvider.DASHEN,
        transactionId = transactionId,
        timestamp = timestamp,
        type = type,
        amount = round2(amount),
        currency = SmsParseUtils.etbCurrency,
        fee = fee?.let(::round2),
        vat = vat?.let(::round2),
        disasterRecoveryFee = disasterRecoveryFee?.let(::round2),
        totalAmount = totalAmount?.let(::round2),
        balanceAfter = balanceAfter?.let(::round2),
        sourceAccountIdentifier = sourceAccountIdentifier,
        destinationAccountIdentifier = destinationAccountIdentifier,
        counterpartyName = counterpartyName,
        merchantName = null,
        merchantId = null,
        description = null,
        rawMessageHash = hash,
        confidence = confidence,
    )
}
