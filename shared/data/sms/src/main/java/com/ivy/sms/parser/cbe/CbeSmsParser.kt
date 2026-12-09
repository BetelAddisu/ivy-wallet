package com.ivy.sms.parser.cbe

import com.ivy.sms.model.FinancialProvider
import com.ivy.sms.model.FinancialTransactionType
import com.ivy.sms.model.ParseConfidence
import com.ivy.sms.model.ParsedFinancialTransaction
import com.ivy.sms.model.SmsMessage
import com.ivy.sms.parser.FinancialSmsParser
import com.ivy.sms.parser.SmsParseUtils
import com.ivy.sms.parser.SmsParseUtils.extractAmount
import com.ivy.sms.parser.SmsParseUtils.messageHash
import com.ivy.sms.parser.SmsParseUtils.round2
import java.math.BigDecimal
import javax.inject.Inject

/**
 * Parses Commercial Bank of Ethiopia (CBE) SMS notifications.
 *
 * Supported templates (see docs/ethiopian-sms-finance-integration.md):
 *  - incoming transfer ("You have received ETB X from account ... to your account ...")
 *  - account-to-account transfer ("You have successfully transferred ETB X from account ... to account ... (Name). Service charge ... VAT ... Disaster Recovery ...")
 *  - payroll / credit ("your Account ... has been credited by NAME with ETB X")
 *  - generic debit ("A debit transaction of ETB X has occurred on your account ...")
 *  - debit variant ("your Account ... has been debited with ETB X"), also with the
 *    fees inside the amount ("... with ETB 4016.8 including Service charge ETB14.00ETB0.70
 *    and VAT(15%) ETB2.10"), as sent for ATM and branch withdrawals
 *
 * Account masking variations (1**1964, 1****1964) are handled generically —
 * a fixed number of asterisks is never assumed.
 */
class CbeSmsParser @Inject constructor() : FinancialSmsParser {

    override fun canParse(message: SmsMessage): Boolean {
        val body = message.body
        val sender = message.sender.uppercase()
        val isCbeSender = sender.contains("CBE") || sender.contains("COMMERCIAL BANK")
        // A CBE SMS must carry at least one CBE-specific marker. Relying only
        // on "Dear + account + ETB" would match any bank's SMS (false positive
        // surface for spoofed/misrired messages); require a CBE phrase.
        val hasCbeMarker = body.contains("Banking with CBE", ignoreCase = true) ||
            body.contains("Thank you for Banking with CBE", ignoreCase = true) ||
            body.contains("Commercial Bank of Ethiopia", ignoreCase = true)
        val hasCbeStructure = hasCbeMarker &&
            body.contains("Dear ", ignoreCase = true) &&
            (body.contains("account", ignoreCase = true) || body.contains("Account", ignoreCase = true)) &&
            (body.contains("ETB", ignoreCase = true) || body.contains("credited", ignoreCase = true) ||
                body.contains("debited", ignoreCase = true) || body.contains("transferred", ignoreCase = true))
        return isCbeSender || hasCbeStructure
    }

    override fun parse(message: SmsMessage): ParsedFinancialTransaction? {
        val body = message.body
        val hash = messageHash(body)
        return parseIncomingTransfer(body, hash)
            ?: parseOutgoingTransfer(body, hash)
            ?: parseCredit(body, hash)
            ?: parseGenericDebit(body, hash)
            ?: parseDebitVariant(body, hash)
    }

    // "You have received ETB 470.00 from account 1**6745 (Etenesh Assefa Adinew) to your account 1**1964."
    private fun parseIncomingTransfer(body: String, hash: String): ParsedFinancialTransaction? {
        val regex = Regex(
            "You have received\\s*ETB\\s*([0-9,.]+)\\s*from account\\s*([0-9*]+)\\s*\\(([^)]+)\\)\\s*to your account\\s*([0-9*]+)",
            RegexOption.IGNORE_CASE
        )
        val m = regex.find(body) ?: return null
        val amount = extractAmount(m.groupValues[1]) ?: return null
        val sourceAccount = m.groupValues[2]
        val counterparty = m.groupValues[3].trim()
        val destAccount = m.groupValues[4]
        val balance = extractBalance(body)
        return parsed(
            type = FinancialTransactionType.INCOME,
            amount = amount,
            sourceAccountIdentifier = sourceAccount,
            destinationAccountIdentifier = destAccount,
            counterpartyName = counterparty,
            balanceAfter = balance,
            hash = hash,
            confidence = ParseConfidence.HIGH
        )
    }

    // "You have successfully transferred ETB470.00 from account 1**1964 to account 1**9775 (Degu Fentahun Zeleke).
    //  Service charge of ETB 0.50 and VAT(15%) of ETB0.08 and Disaster Recovery(5%) of 0.03 with total of ETB470.61"
    private fun parseOutgoingTransfer(body: String, hash: String): ParsedFinancialTransaction? {
        val regex = Regex(
            "transferred\\s*ETB\\s*([0-9,.]+)\\s*from account\\s*([0-9*]+)\\s*to account\\s*([0-9*]+)\\s*\\(([^)]+)\\)",
            RegexOption.IGNORE_CASE
        )
        val m = regex.find(body) ?: return null
        val amount = extractAmount(m.groupValues[1]) ?: return null
        val sourceAccount = m.groupValues[2]
        val destAccount = m.groupValues[3]
        val counterparty = m.groupValues[4].trim()
        val fees = extractFees(body)
        val balance = extractBalance(body)
        return parsed(
            type = FinancialTransactionType.TRANSFER,
            amount = amount,
            sourceAccountIdentifier = sourceAccount,
            destinationAccountIdentifier = destAccount,
            counterpartyName = counterparty,
            fee = fees.serviceCharge,
            vat = fees.vat,
            disasterRecoveryFee = fees.drrf,
            totalAmount = fees.total ?: round2(amount + (fees.serviceCharge ?: BigDecimal.ZERO) +
                (fees.vat ?: BigDecimal.ZERO) + (fees.drrf ?: BigDecimal.ZERO)),
            balanceAfter = balance,
            hash = hash,
            confidence = ParseConfidence.HIGH
        )
    }

    // "your Account 1**1964 has been credited by MEKANISA MAZORIYA PAYROL with ETB 200"
    private fun parseCredit(body: String, hash: String): ParsedFinancialTransaction? {
        val regex = Regex(
            "Account\\s*([0-9*]+)\\s*has been credited by\\s*([^wW]+?)\\s*with\\s*ETB\\s*([0-9,.]+)",
            RegexOption.IGNORE_CASE
        )
        val m = regex.find(body) ?: return null
        val account = m.groupValues[1]
        val counterparty = m.groupValues[2].trim().trimEnd(',')
        val amount = extractAmount(m.groupValues[3]) ?: return null
        val balance = extractBalance(body)
        return parsed(
            type = FinancialTransactionType.INCOME,
            amount = amount,
            destinationAccountIdentifier = account,
            counterpartyName = counterparty,
            balanceAfter = balance,
            hash = hash,
            confidence = ParseConfidence.HIGH
        )
    }

    // "A debit transaction of ETB 1200.0. has occurred on your account 1**1964.
    //  Service charge of ETB 10.00 and VAT(15%) of ETB1.50 and Disaster Recovery(5%) of 0.50 with total of ETB1212.00"
    private fun parseGenericDebit(body: String, hash: String): ParsedFinancialTransaction? {
        val regex = Regex(
            "debit transaction of\\s*ETB\\s*([0-9,.]+).*?account\\s*([0-9*]+)",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        val m = regex.find(body) ?: return null
        val amount = extractAmount(m.groupValues[1]) ?: return null
        val account = m.groupValues[2]
        val fees = extractFees(body)
        val balance = extractBalance(body)
        return parsed(
            type = FinancialTransactionType.UNKNOWN_DEBIT,
            amount = amount,
            sourceAccountIdentifier = account,
            fee = fees.serviceCharge,
            vat = fees.vat,
            disasterRecoveryFee = fees.drrf,
            totalAmount = fees.total,
            balanceAfter = balance,
            hash = hash,
            confidence = ParseConfidence.MEDIUM
        )
    }

    // "your Account 1****1964 has been debited with ETB 599.99"
    // "your Account 1****1964 has been debited with ETB 5011.50 including Service charge 10.00 and VAT(15%) 1.50"
    private fun parseDebitVariant(body: String, hash: String): ParsedFinancialTransaction? {
        val regex = Regex(
            "Account\\s*([0-9*]+)\\s*has been debited with\\s*ETB\\s*([0-9,.]+)",
            RegexOption.IGNORE_CASE
        )
        val m = regex.find(body) ?: return null
        val account = m.groupValues[1]
        val stated = extractAmount(m.groupValues[2]) ?: return null
        val fees = extractIncludedFees(body)
        val feeSum = listOfNotNull(fees?.serviceCharge, fees?.drrf, fees?.vat).fold(BigDecimal.ZERO, BigDecimal::add)
        // The stated amount already contains the fees: principal = stated − fees.
        val included = fees != null && feeSum.signum() > 0 && feeSum < stated
        return parsed(
            type = FinancialTransactionType.UNKNOWN_DEBIT,
            amount = if (included) stated - feeSum else stated,
            sourceAccountIdentifier = account,
            fee = fees?.serviceCharge?.takeIf { included },
            vat = fees?.vat?.takeIf { included },
            disasterRecoveryFee = fees?.drrf?.takeIf { included },
            totalAmount = stated.takeIf { included },
            balanceAfter = extractBalance(body),
            hash = hash,
            confidence = ParseConfidence.MEDIUM
        )
    }

    /**
     * "including Service charge ETB14.00ETB0.70 and VAT(15%) ETB2.10": the first
     * number after "Service charge" is the charge, a second one is the 5% disaster
     * recovery fee (14.00 × 5% = 0.70); then the VAT.
     */
    private fun extractIncludedFees(body: String): CbeFees? {
        val start = Regex("including\\s*Service charge", RegexOption.IGNORE_CASE).find(body) ?: return null
        val rest = body.substring(start.range.last + 1)
        val vatMatch = Regex("VAT\\s*\\(?\\s*15\\s*%\\s*\\)?", RegexOption.IGNORE_CASE).find(rest)
        val chargeText = rest.substring(0, vatMatch?.range?.first ?: minOf(rest.length, MAX_FEE_TEXT))
        val charges = NUMBER.findAll(chargeText).mapNotNull { extractAmount(it.value) }.toList()
        val vat = vatMatch?.let { NUMBER.find(rest.substring(it.range.last + 1))?.value }?.let { extractAmount(it) }
        return CbeFees(
            serviceCharge = charges.getOrNull(0),
            vat = vat,
            drrf = charges.getOrNull(1),
            total = null,
        )
    }

    private companion object {
        val NUMBER = Regex("[0-9][0-9,]*(?:\\.[0-9]+)?")
        const val MAX_FEE_TEXT = 60
    }

    private data class CbeFees(
        val serviceCharge: BigDecimal?,
        val vat: BigDecimal?,
        val drrf: BigDecimal?,
        val total: BigDecimal?,
    )

    private fun extractFees(body: String): CbeFees {
        val serviceCharge = Regex("Service charge of\\s*ETB\\s*([0-9,.]+)", RegexOption.IGNORE_CASE)
            .find(body)?.let { extractAmount(it.groupValues[1]) }
        val vat = Regex("VAT\\(?15%\\)?\\s*of\\s*ETB\\s*([0-9,.]+)", RegexOption.IGNORE_CASE)
            .find(body)?.let { extractAmount(it.groupValues[1]) }
        val drrf = Regex("Disaster Recovery\\(?5%\\)?\\s*of\\s*([0-9,.]+)", RegexOption.IGNORE_CASE)
            .find(body)?.let { extractAmount(it.groupValues[1]) }
        val total = Regex("total of\\s*ETB\\s*([0-9,.]+)", RegexOption.IGNORE_CASE)
            .find(body)?.let { extractAmount(it.groupValues[1]) }
        return CbeFees(serviceCharge, vat, drrf, total)
    }

    private fun extractBalance(body: String): BigDecimal? {
        val regex = Regex(
            "current balance is\\s*ETB\\s*([0-9,.]+)",
            RegexOption.IGNORE_CASE
        )
        return regex.find(body)?.let { extractAmount(it.groupValues[1]) }
    }

    private fun parsed(
        type: FinancialTransactionType,
        amount: BigDecimal,
        sourceAccountIdentifier: String? = null,
        destinationAccountIdentifier: String? = null,
        counterpartyName: String? = null,
        merchantName: String? = null,
        fee: BigDecimal? = null,
        vat: BigDecimal? = null,
        disasterRecoveryFee: BigDecimal? = null,
        totalAmount: BigDecimal? = null,
        balanceAfter: BigDecimal? = null,
        hash: String,
        confidence: ParseConfidence,
    ): ParsedFinancialTransaction = ParsedFinancialTransaction(
        provider = FinancialProvider.CBE,
        transactionId = null,
        timestamp = null,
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
        merchantName = merchantName,
        merchantId = null,
        description = null,
        rawMessageHash = hash,
        confidence = confidence,
    )
}
