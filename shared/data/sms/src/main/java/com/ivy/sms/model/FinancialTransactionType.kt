package com.ivy.sms.model

/**
 * Transaction classification produced by the parser layer.
 *
 * Richer than Ivy's [com.ivy.base.model.TransactionType] (which only has
 * INCOME / EXPENSE / TRANSFER) because Ethiopian SMS messages carry semantics
 * that must not be collapsed into "debit = expense". Unknown debits/credits
 * are kept pending until the user (or a later matching SMS) classifies them.
 */
enum class FinancialTransactionType {
    INCOME,
    EXPENSE,
    TRANSFER,
    CASH_WITHDRAWAL,
    UNKNOWN_DEBIT,
    UNKNOWN_CREDIT
}
