package com.ivy.sms.parser

import com.ivy.sms.model.ParsedFinancialTransaction
import com.ivy.sms.model.SmsMessage

/**
 * Parses financial SMS notifications for a single provider into the normalized
 * [ParsedFinancialTransaction]. Each provider has its own implementation with
 * its own grammar — there is no shared mega-regex.
 */
interface FinancialSmsParser {

    /**
     * Whether this parser recognizes [message] as one of its supported
     * provider templates. Must be cheap and side-effect free.
     */
    fun canParse(message: SmsMessage): Boolean

    /**
     * Parses [message]. Returns null when the message is recognized as
     * belonging to this provider but cannot be reliably parsed (malformed).
     * Never throws for unparseable input.
     */
    fun parse(message: SmsMessage): ParsedFinancialTransaction?
}
