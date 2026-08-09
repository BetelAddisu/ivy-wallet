package com.ivy.sms.ingest

import com.ivy.data.db.sms.AccountExternalIdentifierDao
import com.ivy.data.db.sms.AccountExternalIdentifierEntity
import com.ivy.sms.model.FinancialProvider
import com.ivy.sms.model.ParsedFinancialTransaction
import com.ivy.sms.parser.SmsParseUtils
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Resolves the external (masked) account/phone identifiers in a parsed
 * transaction to an Ivy [AccountId].
 *
 * Only the normalized 4-digit suffix is ever stored or compared — never a full
 * account/phone number (see security/privacy requirements). Multiple accounts
 * from the same provider are disambiguated by their distinct suffixes.
 */
@Singleton
class AccountMatcher @Inject constructor(
    private val identifierDao: AccountExternalIdentifierDao,
) {

    /**
     * Resolves the Ivy account for [parsed].
     *
     * For income the destination account is matched; for expenses/transfers the
     * source account is matched first. Returns null when no mapping exists
     * (the transaction is left pending for the user to map once).
     */
    suspend fun resolveAccount(parsed: ParsedFinancialTransaction): UUID? {
        val provider = parsed.provider
        return when (parsed.type) {
            com.ivy.sms.model.FinancialTransactionType.INCOME,
            com.ivy.sms.model.FinancialTransactionType.UNKNOWN_CREDIT ->
                matchAccount(provider, parsed.destinationAccountIdentifier)
                    ?: matchAccount(provider, parsed.sourceAccountIdentifier)
            com.ivy.sms.model.FinancialTransactionType.EXPENSE,
            com.ivy.sms.model.FinancialTransactionType.CASH_WITHDRAWAL,
            com.ivy.sms.model.FinancialTransactionType.UNKNOWN_DEBIT ->
                matchAccount(provider, parsed.sourceAccountIdentifier)
            com.ivy.sms.model.FinancialTransactionType.TRANSFER -> {
                // Prefer the source for the "from" account.
                matchAccount(provider, parsed.sourceAccountIdentifier)
                    ?: matchAccount(provider, parsed.destinationAccountIdentifier)
            }
        }
    }

    /**
     * Resolves *both* ends of a transfer, when present. Returns
     * (fromAccountId, toAccountId) — either may be null when not configured.
     */
    suspend fun resolveTransferAccounts(
        parsed: ParsedFinancialTransaction
    ): TransferAccountMatch {
        val from = matchAccount(parsed.provider, parsed.sourceAccountIdentifier)
        val to = matchAccount(parsed.provider, parsed.destinationAccountIdentifier)
        return TransferAccountMatch(fromAccountId = from, toAccountId = to)
    }

    /** Returns true when [identifier] maps to one of the user's accounts. */
    suspend fun isUserAccount(provider: FinancialProvider, identifier: String?): Boolean {
        return matchAccount(provider, identifier) != null
    }

    private suspend fun matchAccount(
        provider: FinancialProvider,
        identifier: String?,
    ): UUID? {
        if (identifier.isNullOrBlank()) return null
        val suffix = SmsParseUtils.accountSuffix(identifier)
            ?: SmsParseUtils.phoneSuffix(identifier)
            ?: return null
        return identifierDao.find(provider.name, suffix)?.ivyAccountId
    }
}

data class TransferAccountMatch(
    val fromAccountId: UUID?,
    val toAccountId: UUID?,
)

/** Convenience DTO for the account-linking UI. */
data class AccountLink(
    val provider: FinancialProvider,
    val suffix: String,
    val ivyAccountId: UUID,
    val label: String?,
) {
    companion object {
        fun fromEntity(e: AccountExternalIdentifierEntity) = AccountLink(
            provider = FinancialProvider.valueOf(e.provider),
            suffix = e.normalizedSuffix,
            ivyAccountId = e.ivyAccountId,
            label = e.label,
        )
    }
}
