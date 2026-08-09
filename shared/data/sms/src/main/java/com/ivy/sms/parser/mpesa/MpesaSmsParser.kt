package com.ivy.sms.parser.mpesa

import com.ivy.sms.model.FinancialProvider
import com.ivy.sms.model.FinancialTransactionType
import com.ivy.sms.model.ParseConfidence
import com.ivy.sms.model.ParsedFinancialTransaction
import com.ivy.sms.model.SmsMessage
import com.ivy.sms.parser.FinancialSmsParser
import com.ivy.sms.parser.SmsParseUtils
import com.ivy.sms.parser.SmsParseUtils.messageHash
import com.ivy.sms.parser.SmsParseUtils.round2
import java.math.BigDecimal
import javax.inject.Inject

/**
 * Parses M-PESA (Safaricom Ethiopia) SMS notifications.
 *
 * Messages are frequently Amharic and use the Ge'ez script. This parser is
 * Unicode-aware (Regex runs on the raw String). Supported templates:
 *
 *  - bundle purchase: "ውድ Etinesh፣ የ5.00 ብር የሳፋሪኮም ጥቅል ... በ18/7/26 በ9:39 PM ላይ ገዝተዋል። የገንዘብ ዝውውር መለያ ቁጥር UGI3C7QIJV ነው። የአገልግሎት ክፍያ 0.00 ብር ነው።"
 *  - airtime: "ውድ Etinesh፣ የ4.00 ብር የአየር ሰዓት ለራስዎ ስልክ ... ገዝተዋል።"
 *  - incoming CBE transfer: "ውድ Etinesh፣ 300.00 ብር ከ Commercial Bank Of Ethiopia-B2C - ከ Bethel Addisu በ 6/7/26 በ 12:20 PM ላይ ተቀብለዋል።"
 *  - incoming Dashen transfer: "ውድ Etinesh፣ 300.00 ብር ከ DASHEN BANK SHARE COMPANY- B2C - ከ BETEL ADDISU BITEW በ 26/6/26 በ 7:59 AM ላይ ተቀብለዋል።"
 */
class MpesaSmsParser @Inject constructor() : FinancialSmsParser {

    // Amharic markers
    private val dearMarker = "ውድ"
    private val birr = "ብር"
    private val purchased = "ገዝተዋል"
    private val receivedAm = "ተቀብለዋል"
    private val airtimeAm = "የአየር ሰዓት"
    private val packageAm = "ጥቅል"
    private val txnIdAm = "የገንዘብ ዝውውር መለያ ቁጥር"
    private val feeAm = "የአገልግሎት ክፍያ"

    override fun canParse(message: SmsMessage): Boolean {
        val body = message.body
        val sender = message.sender.uppercase()
        val isMpesaSender = sender.contains("M-PESA") || sender.contains("MPESA") || sender.contains("SAFARICOM")
        val hasAmharicMarker = body.contains(dearMarker) &&
            (body.contains(birr) || body.contains(purchased) || body.contains(receivedAm))
        val hasMpesaMarker = body.contains("M-PESA", ignoreCase = true) ||
            body.contains("Safaricom", ignoreCase = true)
        return isMpesaSender || hasAmharicMarker || hasMpesaMarker
    }

    override fun parse(message: SmsMessage): ParsedFinancialTransaction? {
        val body = message.body
        val hash = messageHash(body)
        return parseIncomingTransfer(body, hash)
            ?: parseBundlePurchase(body, hash)
            ?: parseAirtime(body, hash)
    }

    // incoming: "ውድ Etinesh፣ 300.00 ብር ከ Commercial Bank Of Ethiopia-B2C - ከ Bethel Addisu በ 6/7/26 በ 12:20 PM ላይ ተቀብለዋል።"
    private fun parseIncomingTransfer(body: String, hash: String): ParsedFinancialTransaction? {
        if (!body.contains(receivedAm)) return null
        val regex = Regex("([0-9,.]+)\\s*ብር\\s*ከ\\s*(.+?)\\s*-\\s*B2C\\s*-\\s*ከ\\s*(.+?)\\s*በ")
        val m = regex.find(body) ?: return null
        val amount = SmsParseUtils.parseAmount(m.groupValues[1]) ?: return null
        val sourceBank = m.groupValues[2].trim()
        val senderName = m.groupValues[3].trim()
        return parsed(
            type = FinancialTransactionType.INCOME,
            amount = amount,
            counterpartyName = "$sourceBank - $senderName",
            description = "B2C transfer from $sourceBank",
            hash = hash,
            confidence = ParseConfidence.HIGH
        )
    }

    // bundle: "ውድ Etinesh፣ የ5.00 ብር የሳፋሪኮም ጥቅል ... በ18/7/26 በ9:39 PM ላይ ገዝተዋል። የገንዘብ ዝውውር መለያ ቁጥር UGI3C7QIJV ነው። የአገልግሎት ክፍያ 0.00 ብር ነው።"
    private fun parseBundlePurchase(body: String, hash: String): ParsedFinancialTransaction? {
        if (!body.contains(purchased) || !body.contains(packageAm)) return null
        val amountRegex = Regex("የ([0-9,.]+)\\s*ብር")
        val amount = amountRegex.find(body)?.let { SmsParseUtils.parseAmount(it.groupValues[1]) }
            ?: return null
        val ref = extractAmharicReference(body)
        val fee = extractAmharicFee(body)
        return parsed(
            type = FinancialTransactionType.EXPENSE,
            amount = amount,
            description = "Mobile Data / Telecom package",
            merchantName = "Safaricom",
            transactionId = ref,
            fee = fee,
            hash = hash,
            confidence = ParseConfidence.HIGH
        )
    }

    // airtime: "ውድ Etinesh፣ የ4.00 ብር የአየር ሰዓት ለራስዎ ስልክ ... ገዝተዋል።"
    private fun parseAirtime(body: String, hash: String): ParsedFinancialTransaction? {
        if (!body.contains(purchased) || !body.contains(airtimeAm)) return null
        val amountRegex = Regex("የ([0-9,.]+)\\s*ብር")
        val amount = amountRegex.find(body)?.let { SmsParseUtils.parseAmount(it.groupValues[1]) }
            ?: return null
        val ref = extractAmharicReference(body)
        return parsed(
            type = FinancialTransactionType.EXPENSE,
            amount = amount,
            description = "Airtime",
            merchantName = "Safaricom",
            transactionId = ref,
            hash = hash,
            confidence = ParseConfidence.HIGH
        )
    }

    private fun extractAmharicReference(body: String): String? {
        val regex = Regex("$txnIdAm\\s+([A-Z0-9]+)", RegexOption.IGNORE_CASE)
        return regex.find(body)?.groupValues?.get(1)
    }

    private fun extractAmharicFee(body: String): BigDecimal? {
        val regex = Regex("$feeAm\\s*([0-9,.]+)\\s*ብር")
        return regex.find(body)?.let { SmsParseUtils.parseAmount(it.groupValues[1]) }
    }

    private fun parsed(
        type: FinancialTransactionType,
        amount: BigDecimal,
        counterpartyName: String? = null,
        description: String? = null,
        merchantName: String? = null,
        transactionId: String? = null,
        fee: BigDecimal? = null,
        hash: String,
        confidence: ParseConfidence,
    ): ParsedFinancialTransaction = ParsedFinancialTransaction(
        provider = FinancialProvider.MPESA,
        transactionId = transactionId,
        timestamp = null,
        type = type,
        amount = round2(amount),
        currency = SmsParseUtils.etbCurrency,
        fee = fee?.let(::round2),
        vat = null,
        disasterRecoveryFee = null,
        totalAmount = null,
        balanceAfter = null,
        sourceAccountIdentifier = null,
        destinationAccountIdentifier = null,
        counterpartyName = counterpartyName,
        merchantName = merchantName,
        merchantId = null,
        description = description,
        rawMessageHash = hash,
        confidence = confidence,
    )
}
