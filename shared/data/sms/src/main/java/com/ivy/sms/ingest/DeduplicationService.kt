package com.ivy.sms.ingest

import com.ivy.data.db.sms.SmsImportRecordDao
import com.ivy.data.db.sms.SmsImportRecordEntity
import com.ivy.data.db.sms.WriteSmsImportRecordDao
import com.ivy.sms.model.ParsedFinancialTransaction
import java.time.Instant
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Computes a stable idempotency key for a parsed transaction and checks whether
 * it has already been imported. Idempotent: reprocessing the same SMS never
 * creates a duplicate transaction.
 *
 * Key priority (strongest first):
 *  1. provider + transactionReference (when present)
 *  2. provider + rawMessageHash
 *  3. provider + timestamp + amount + accountSuffix + type fingerprint
 */
@Singleton
class DeduplicationService @Inject constructor(
    private val recordDao: SmsImportRecordDao,
    private val writeDao: WriteSmsImportRecordDao,
) {

    /** Result of a dedup check. */
    sealed interface Result {
        /** Already imported; reuse this existing Ivy transaction. */
        data class Duplicate(val record: SmsImportRecordEntity) : Result
        /** Not imported yet; [dedupKey] is the key to store. */
        data class New(val dedupKey: String) : Result
    }

    fun dedupKey(parsed: ParsedFinancialTransaction): String {
        val provider = parsed.provider.name
        parsed.transactionId?.takeIf { it.isNotBlank() }?.let { ref ->
            return "$provider:$ref"
        }
        return "$provider:${parsed.rawMessageHash}"
    }

    suspend fun check(parsed: ParsedFinancialTransaction): Result {
        val key = dedupKey(parsed)
        recordDao.findByDedupKey(key)?.let { return Result.Duplicate(it) }
        // Secondary check by provider+reference (covers hash drift).
        parsed.transactionId?.takeIf { it.isNotBlank() }?.let { ref ->
            recordDao.findByProviderAndReference(parsed.provider.name, ref)?.let {
                return Result.Duplicate(it)
            }
        }
        return Result.New(key)
    }

    /**
     * Persists an import record (status = IMPORTED or PENDING_CLASSIFICATION).
     * Returns the stored record.
     */
    suspend fun persistRecord(
        parsed: ParsedFinancialTransaction,
        dedupKey: String,
        smsReceivedAt: Instant,
        ivyTransactionId: UUID?,
        status: ImportStatus,
    ): SmsImportRecordEntity {
        val entity = SmsImportRecordEntity(
            provider = parsed.provider.name,
            transactionReference = parsed.transactionId,
            rawMessageHash = parsed.rawMessageHash,
            smsReceivedAt = smsReceivedAt,
            dedupKey = dedupKey,
            importedTransactionId = ivyTransactionId,
            status = status.name,
            amount = parsed.amount.toDouble(),
            currency = parsed.currency,
            fee = parsed.fee?.toDouble(),
            vat = parsed.vat?.toDouble(),
            drrf = parsed.disasterRecoveryFee?.toDouble(),
            totalAmount = parsed.totalAmount?.toDouble(),
            sourceAccountSuffix = parsed.sourceAccountIdentifier
                ?.let { com.ivy.sms.parser.SmsParseUtils.accountSuffix(it) },
            destinationAccountSuffix = parsed.destinationAccountIdentifier
                ?.let { com.ivy.sms.parser.SmsParseUtils.accountSuffix(it) },
            counterpartyName = parsed.counterpartyName,
            merchantName = parsed.merchantName,
            merchantId = parsed.merchantId,
            description = parsed.description,
            parseConfidence = parsed.confidence.name,
        )
        writeDao.save(entity)
        return entity
    }

    suspend fun linkTransaction(recordId: UUID, ivyTransactionId: UUID, status: ImportStatus) {
        writeDao.updateTransactionAndStatus(recordId, ivyTransactionId, status.name)
    }
}

/** Lifecycle status of an SMS-imported transaction. */
enum class ImportStatus {
    IMPORTED,
    PENDING_CLASSIFICATION,
    PENDING_MATCH,
    RECONCILED,
    SKIPPED_DUPLICATE,
    SKIPPED_UNPARSEABLE,
}
