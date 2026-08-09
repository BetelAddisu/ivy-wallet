package com.ivy.sms.model

import java.math.BigDecimal
import java.time.Instant

/**
 * Provider-agnostic normalized transaction produced by [com.ivy.sms.parser.FinancialSmsParser].
 *
 * This is the boundary that prevents provider-specific parsing logic from
 * leaking into the rest of the application. Everything downstream
 * (deduplication, account matching, classification, persistence) operates
 * exclusively on this model.
 *
 * Amounts are the **principal** amounts (the merchant/transfer value). Fees,
 * VAT and DRRF are captured separately so spending statistics are not inflated
 * and so the UI can show the full fee breakdown.
 *
 * Account/phone identifiers are kept masked exactly as they appear in the SMS
 * (e.g. "1**1964", "2519****7979"); only a normalized 4-digit suffix is ever
 * persisted (see [com.ivy.sms.ingest.AccountMatcher]).
 */
data class ParsedFinancialTransaction(
    val provider: FinancialProvider,
    val transactionId: String?,
    val timestamp: Instant?,
    val type: FinancialTransactionType,
    val amount: BigDecimal,
    val currency: String,
    val fee: BigDecimal?,
    val vat: BigDecimal?,
    val disasterRecoveryFee: BigDecimal?,
    val totalAmount: BigDecimal?,
    val balanceAfter: BigDecimal?,
    val sourceAccountIdentifier: String?,
    val destinationAccountIdentifier: String?,
    val counterpartyName: String?,
    val merchantName: String?,
    val merchantId: String?,
    val description: String?,
    val rawMessageHash: String,
    val confidence: ParseConfidence,
)
