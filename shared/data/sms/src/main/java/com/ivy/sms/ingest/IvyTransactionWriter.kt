package com.ivy.sms.ingest

import com.ivy.data.DataObserver
import com.ivy.data.DataWriteEvent
import com.ivy.data.model.AccountId
import com.ivy.data.model.CategoryId
import com.ivy.data.model.Expense
import com.ivy.data.model.Income
import com.ivy.data.model.PositiveValue
import com.ivy.data.model.Transaction
import com.ivy.data.model.TransactionId
import com.ivy.data.model.TransactionMetadata
import com.ivy.data.model.Transfer
import com.ivy.data.model.primitive.AssetCode
import com.ivy.data.model.primitive.NotBlankTrimmedString
import com.ivy.data.model.primitive.PositiveDouble
import com.ivy.data.repository.TransactionRepository
import com.ivy.sms.classify.ClassificationResult
import com.ivy.sms.classify.TransactionClassifier
import com.ivy.sms.model.FinancialTransactionType
import com.ivy.sms.model.ParseConfidence
import com.ivy.sms.model.ParsedFinancialTransaction
import java.time.Instant
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Converts a [ParsedFinancialTransaction] into an Ivy [Transaction] and
 * persists it through the existing [TransactionRepository], then posts a
 * [DataWriteEvent] so the UI updates reactively.
 *
 * The Ivy transaction `amount` records the **principal** amount (merchant /
 * transfer value). Fees/VAT/DRRF are stored separately on the
 * [com.ivy.data.db.sms.SmsImportRecordEntity] so spending statistics are not
 * inflated and the sealed Transaction model is left untouched.
 *
 * Unknown debits/credits (insufficient information) are stored as
 * [Expense]/[Income] with [Transaction.title] = "Needs classification" and no
 * category, so they surface in the review queue without fabricating a
 * merchant/category.
 */
@Singleton
class IvyTransactionWriter @Inject constructor(
    private val transactionRepository: TransactionRepository,
    private val classifier: TransactionClassifier,
    private val accountMatcher: AccountMatcher,
    private val dataObserver: DataObserver,
) {

    /**
     * Builds and persists the Ivy transaction for [parsed].
     *
     * @param categoryIdByName mapping from canonical category name → Ivy
     * CategoryId (supplied by the integration layer).
     * @return the created transaction id, or null when the transaction could
     * not be created because no account could be resolved (left pending).
     */
    suspend fun write(
        parsed: ParsedFinancialTransaction,
        categoryIdByName: Map<String, UUID>,
        smsReceivedAt: Instant,
    ): WriteResult {
        val classification = classifier.classify(parsed, categoryIdByName)
        val time = parsed.timestamp ?: smsReceivedAt
        val asset = AssetCode.unsafe(parsed.currency)

        return when (parsed.type) {
            FinancialTransactionType.EXPENSE,
            FinancialTransactionType.UNKNOWN_DEBIT -> {
                val account = accountMatcher.resolveAccount(parsed)
                    ?: return WriteResult.PendingNeedsAccount(classification)
                val amount = PositiveDouble.unsafe(parsed.amount.toDouble())
                val title = titleFor(parsed, classification, needsClassification = true)
                val tx = Expense(
                    id = TransactionId(UUID.randomUUID()),
                    title = NotBlankTrimmedString.unsafe(title),
                    description = descriptionFor(parsed),
                    category = classification.categoryId?.let { CategoryId(it) },
                    time = time,
                    settled = true,
                    metadata = emptyMetadata(),
                    tags = emptyList(),
                    value = PositiveValue(amount, asset),
                    account = AccountId(account),
                )
                persist(tx)
            }

            FinancialTransactionType.INCOME,
            FinancialTransactionType.UNKNOWN_CREDIT -> {
                val account = accountMatcher.resolveAccount(parsed)
                    ?: return WriteResult.PendingNeedsAccount(classification)
                val amount = PositiveDouble.unsafe(parsed.amount.toDouble())
                val title = titleFor(parsed, classification, needsClassification = true)
                val tx = Income(
                    id = TransactionId(UUID.randomUUID()),
                    title = NotBlankTrimmedString.unsafe(title),
                    description = descriptionFor(parsed),
                    category = classification.categoryId?.let { CategoryId(it) },
                    time = time,
                    settled = true,
                    metadata = emptyMetadata(),
                    tags = emptyList(),
                    value = PositiveValue(amount, asset),
                    account = AccountId(account),
                )
                persist(tx)
            }

            FinancialTransactionType.TRANSFER,
            FinancialTransactionType.CASH_WITHDRAWAL -> {
                val accounts = accountMatcher.resolveTransferAccounts(parsed)
                val from = accounts.fromAccountId
                val to = accounts.toAccountId
                if (from == null || to == null) {
                    // Only one end is known — store as a single-leg pending tx.
                    val account = from ?: to
                        ?: return WriteResult.PendingNeedsAccount(classification)
                    val amount = PositiveDouble.unsafe(parsed.amount.toDouble())
                    val title = "Pending transfer (needs account match)"
                    val tx = Expense(
                        id = TransactionId(UUID.randomUUID()),
                        title = NotBlankTrimmedString.unsafe(title),
                        description = descriptionFor(parsed),
                        category = null,
                        time = time,
                        settled = true,
                        metadata = emptyMetadata(),
                        tags = emptyList(),
                        value = PositiveValue(amount, asset),
                        account = AccountId(account),
                    )
                    persist(tx, pendingMatch = true)
                } else {
                    val amount = PositiveDouble.unsafe(parsed.amount.toDouble())
                    val tx = Transfer(
                        id = TransactionId(UUID.randomUUID()),
                        title = NotBlankTrimmedString.unsafe(
                            parsed.counterpartyName ?: "Transfer"
                        ),
                        description = descriptionFor(parsed),
                        category = null,
                        time = time,
                        settled = true,
                        metadata = emptyMetadata(),
                        tags = emptyList(),
                        fromAccount = AccountId(from),
                        fromValue = PositiveValue(amount, asset),
                        toAccount = AccountId(to),
                        toValue = PositiveValue(amount, asset),
                    )
                    persist(tx)
                }
            }
        }
    }

    private suspend fun persist(
        tx: Transaction,
        pendingMatch: Boolean = false,
    ): WriteResult {
        transactionRepository.save(tx)
        // Notify observers so the UI updates reactively when the app is open.
        runCatching { dataObserver.post(DataWriteEvent.AllDataChange) }
        return if (pendingMatch) WriteResult.PendingMatch(tx.id.value)
        else WriteResult.Imported(tx.id.value)
    }

    private fun titleFor(
        parsed: ParsedFinancialTransaction,
        classification: ClassificationResult,
        needsClassification: Boolean,
    ): String {
        val unknown = parsed.type == FinancialTransactionType.UNKNOWN_DEBIT ||
            parsed.type == FinancialTransactionType.UNKNOWN_CREDIT ||
            classification.categoryId == null
        val base = parsed.merchantName
            ?: parsed.description
            ?: parsed.counterpartyName
            ?: parsed.provider.name
        return if (unknown && parsed.type == FinancialTransactionType.UNKNOWN_DEBIT) {
            "Needs classification: $base"
        } else {
            base
        }
    }

    private fun descriptionFor(parsed: ParsedFinancialTransaction): NotBlankTrimmedString? {
        val parts = listOfNotNull(
            parsed.description,
            parsed.merchantName,
            parsed.counterpartyName,
            "Imported from ${parsed.provider.name} SMS",
            parsed.transactionId?.let { "ref: $it" }
        ).joinToString(" · ")
        return runCatching { NotBlankTrimmedString.unsafe(parts) }.getOrNull()
    }

    private fun emptyMetadata() = TransactionMetadata(
        recurringRuleId = null,
        paidForDateTime = null,
        loanId = null,
        loanRecordId = null,
    )

    /** Result of writing a parsed transaction. */
    sealed interface WriteResult {
        /** Transaction created and fully imported. */
        data class Imported(val transactionId: UUID) : WriteResult
        /** Single-leg transfer stored pending counterpart match. */
        data class PendingMatch(val transactionId: UUID) : WriteResult
        /** No Ivy account could be resolved — needs user mapping. */
        data class PendingNeedsAccount(val classification: ClassificationResult) : WriteResult
    }
}

@Suppress("unused")
private fun confidenceValue(c: ParseConfidence) = c.name
