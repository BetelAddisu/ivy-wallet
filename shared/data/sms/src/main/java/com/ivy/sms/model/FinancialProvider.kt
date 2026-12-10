package com.ivy.sms.model

/**
 * Ethiopian financial service providers whose SMS notifications are supported.
 */
enum class FinancialProvider(val displayName: String, val icon: String) {
    CBE("CBE", "bank"),
    DASHEN("Dashen Bank", "bank"),
    TELEBIRR("telebirr", "account"),
    MPESA("M-PESA", "account"),
}
