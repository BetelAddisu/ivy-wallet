package com.ivy.sms.ingest

import com.ivy.data.repository.CategoryRepository
import com.ivy.data.db.sms.BalanceObservationEntity
import com.ivy.data.db.sms.WriteBalanceObservationDao
import com.ivy.sms.classify.TransactionClassifier
import com.ivy.sms.model.ParsedFinancialTransaction
import com.ivy.sms.model.SmsMessage
import com.ivy.sms.parser.ProviderParserRegistry
import timber.log.Timber
import java.time.Instant
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Orchestrates the full SMS ingestion pipeline:
 *
 * SMS_RECEIVED → identify provider → parse → validate → deduplicate →
 * resolve account → classify → match/reconcile transfers → persist to Room →
 * update UI reactively.
 *
 * All stages are suspend functions running on IO; nothing blocks the main
 * thread. Fully offline. Returns an [IngestionResult] describing what happened
 * (used by the WorkManager worker and for debug/redacted logging).
 */
@Singleton
class SmsIngestionCoordinator @Inject constructor(
    private val parserRegistry: ProviderParserRegistry,
    private val deduplicationService: DeduplicationService,
    private val writer: IvyTransactionWriter,
    private val reconciler: TransferReconciler,
    private val categoryRepository: CategoryRepository,
    private val balanceObservationDao: WriteBalanceObservationDao,
) {

    /**
     * Processes a single inbound SMS message.
     *
     * @param message the raw SMS
     * @return the ingestion result
     */
    suspend fun process(message: SmsMessage): IngestionResult {
        // 1. Identify provider + parse.
        val parsed = parserRegistry.parse(message)
            ?: return IngestionResult.Unsupported(
                sender = message.sender,
                reason = "No parser recognized the message"
            )

        // 1b. Validate the parsed amount before any persistence — a malformed
        // or manipulated SMS must never create a bogus transaction. Zero,
        // negative, non-finite or absurdly large amounts are rejected safely.
        if (!isAmountSafe(parsed)) {
            Timber.w(redact(parsed, "rejected unsafe amount"))
            return IngestionResult.Unsupported(
                sender = message.sender,
                reason = "amount failed sanity check"
            )
        }

        // 2. Deduplicate.
        when (val dup = deduplicationService.check(parsed)) {
            is DeduplicationService.Result.Duplicate -> {
                // Same SMS already imported — do nothing (idempotent).
                return IngestionResult.Duplicate(
                    dedupKey = dup.record.dedupKey,
                    existingTransactionId = dup.record.importedTransactionId
                )
            }
            is DeduplicationService.Result.New -> {
                // 3. Resolve category-name → CategoryId map (canonical names).
                val categoryIdByName = categoryRepository.findAll().associate {
                    it.name.value to it.id.value
                }

                // 4. Write the Ivy transaction (resolve account + classify).
                val writeResult = writer.write(parsed, categoryIdByName, message.receivedAt)

                // 5. Persist the SMS import record with provenance + dedup key.
                val status = when (writeResult) {
                    is IvyTransactionWriter.WriteResult.Imported -> ImportStatus.IMPORTED
                    is IvyTransactionWriter.WriteResult.PendingMatch -> ImportStatus.PENDING_MATCH
                    is IvyTransactionWriter.WriteResult.PendingNeedsAccount ->
                        ImportStatus.PENDING_CLASSIFICATION
                }
                val ivyTxId = when (writeResult) {
                    is IvyTransactionWriter.WriteResult.Imported -> writeResult.transactionId
                    is IvyTransactionWriter.WriteResult.PendingMatch -> writeResult.transactionId
                    is IvyTransactionWriter.WriteResult.PendingNeedsAccount -> null
                }
                val record = deduplicationService.persistRecord(
                    parsed = parsed,
                    dedupKey = dup.dedupKey,
                    smsReceivedAt = message.receivedAt,
                    ivyTransactionId = ivyTxId,
                    status = status,
                )

                // Persist a balance observation when the SMS carried one.
                persistBalanceObservation(parsed, message, record.id)

                // 6. Attempt transfer reconciliation (only for pending-match legs).
                if (writeResult is IvyTransactionWriter.WriteResult.PendingMatch) {
                    runCatching {
                        val counterpart = reconciler.findCounterpart(record)
                        if (counterpart.matched && counterpart.counterpartRecordId != null) {
                            // Match found — both legs are now reconciled by the
                            // reconciler; the resulting Transfer is left as the
                            // single-leg pending expense for now (a future pass
                            // can convert the pair into one Transfer). We mark
                            // statuses so the review queue knows.
                            Timber.d(redact(parsed, "matched counterpart"))
                        }
                    }.onFailure { Timber.w(it, "reconciliation failed") }
                }

                Timber.d(redact(parsed, "imported"))
                return IngestionResult.Imported(
                    dedupKey = record.dedupKey,
                    transactionId = ivyTxId,
                    provider = parsed.provider,
                    status = status,
                )
            }
        }
    }

    /**
     * Redacts sensitive values for logging (no full SMS body, no full account
     * numbers, no references beyond a 4-char prefix).
     */
    private fun redact(parsed: ParsedFinancialTransaction, tag: String): String {
        val refPrefix = parsed.transactionId?.take(4)?.let { "$it****" } ?: "noref"
        return "[SMS][$tag][provider=${parsed.provider}][amount=***][ref=$refPrefix]"
    }

    /**
     * Sanity check on the parsed amount before it reaches [IvyTransactionWriter].
     *
     * Rejects zero, negative, non-finite and absurdly large values. The upper
     * bound is intentionally generous (1e9 ETB — Ethiopia's GDP per capita is
     * ~$1k) so legitimate transactions never fail while a malformed/spoofed
     * SMS cannot inject a catastrophic amount. [BigDecimal] comparison is
     * used so precision is preserved.
     */
    private fun isAmountSafe(parsed: ParsedFinancialTransaction): Boolean {
        val amount = parsed.amount
        val max = java.math.BigDecimal.valueOf(MAX_AMOUNT_ETB)
        val d = amount.toDouble()
        return amount.signum() > 0 &&
            amount <= max &&
            d.isFinite() &&
            d > 0.0
    }

    /**
     * Stores an authoritative balance observation extracted from the SMS
     * ("Your current balance is ETB X"). Only the normalized 4-digit suffix
     * is stored — never a full account/phone number. Observations form an
     * audit trail over time; the setup flow uses the latest one per account.
     */
    private suspend fun persistBalanceObservation(
        parsed: ParsedFinancialTransaction,
        message: SmsMessage,
        importRecordId: java.util.UUID,
    ) {
        val balance = parsed.balanceAfter
        val rawAccount = parsed.sourceAccountIdentifier
            ?: parsed.destinationAccountIdentifier
        if (balance != null && rawAccount != null) {
            val suffix = com.ivy.sms.parser.SmsParseUtils.accountSuffix(rawAccount)
                ?: com.ivy.sms.parser.SmsParseUtils.phoneSuffix(rawAccount)
            if (suffix != null) {
                val observedAt = parsed.timestamp ?: message.receivedAt
                val entity = BalanceObservationEntity(
                    provider = parsed.provider.name,
                    accountSuffix = suffix,
                    balance = balance.toDouble(),
                    currency = parsed.currency,
                    observedAt = observedAt,
                    sourceImportRecordId = importRecordId,
                    confidence = parsed.confidence.name,
                )
                runCatching { balanceObservationDao.save(entity) }
                    .onFailure { Timber.w(it, "balance observation persist failed") }
            }
        }
    }

    /** Outcome of processing one SMS. */
    sealed interface IngestionResult {
        data class Imported(
            val dedupKey: String,
            val transactionId: UUID?,
            val provider: com.ivy.sms.model.FinancialProvider,
            val status: ImportStatus,
        ) : IngestionResult

        data class Duplicate(
            val dedupKey: String,
            val existingTransactionId: UUID?,
        ) : IngestionResult

        data class Unsupported(val sender: String, val reason: String) : IngestionResult
    }

    companion object {
        /**
         * Hard upper bound on a single transaction amount (1 billion ETB).
         * Any parsed amount above this is treated as a malformed/spoofed SMS
         * and rejected before persistence.
         */
        const val MAX_AMOUNT_ETB = 1_000_000_000.0
    }
}
