package com.ivy.sms.parser

import com.ivy.sms.model.FinancialProvider
import com.ivy.sms.model.ParsedFinancialTransaction
import com.ivy.sms.model.SmsMessage
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Holds all [FinancialSmsParser] implementations and selects the one capable
 * of parsing a given message. Returns null when no parser recognizes the
 * message (unsupported / non-financial SMS) — false positives are worse than
 * ignoring an unsupported SMS.
 */
@Singleton
class ProviderParserRegistry @Inject constructor(
    private val parsers: Set<@JvmSuppressWildcards FinancialSmsParser>,
) {

    /**
     * Returns the normalized transaction for [message], or null when the
     * message is not recognized as a supported financial SMS.
     */
    fun parse(message: SmsMessage): ParsedFinancialTransaction? =
        ordered.asSequence()
            .filter { it.canParse(message) }
            .firstNotNullOfOrNull { it.parse(message) }

    /**
     * Most specific detection first: Dashen relies partly on generic wording
     * ("transferred … ETB … service fee") that telebirr/CBE SMS share too.
     */
    private val ordered: List<FinancialSmsParser> = parsers.sortedBy {
        when (it.provider()) {
            FinancialProvider.TELEBIRR -> 0
            FinancialProvider.CBE -> 1
            FinancialProvider.MPESA -> 2
            FinancialProvider.DASHEN -> 3
            null -> 4
        }
    }

    /** The provider a message seems to come from (sender or wording), even if it can't be parsed. */
    fun providerFor(message: SmsMessage): FinancialProvider? =
        ordered.firstOrNull { it.canParse(message) }?.provider()

    /** The set of providers that have a registered parser. */
    fun supportedProviders(): Set<FinancialProvider> =
        parsers.mapNotNull { it.provider() }.toSet()
}

/** Provider a parser handles, when statically known. */
fun FinancialSmsParser.provider(): FinancialProvider? = when (this) {
    is com.ivy.sms.parser.cbe.CbeSmsParser -> FinancialProvider.CBE
    is com.ivy.sms.parser.dashen.DashenSmsParser -> FinancialProvider.DASHEN
    is com.ivy.sms.parser.telebirr.TelebirrSmsParser -> FinancialProvider.TELEBIRR
    is com.ivy.sms.parser.mpesa.MpesaSmsParser -> FinancialProvider.MPESA
    else -> null
}
