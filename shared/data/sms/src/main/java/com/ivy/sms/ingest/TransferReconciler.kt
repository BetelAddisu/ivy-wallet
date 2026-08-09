package com.ivy.sms.ingest

import com.ivy.data.db.sms.SmsImportRecordDao
import com.ivy.data.db.sms.SmsImportRecordEntity
import com.ivy.data.db.sms.TransactionMatchDao
import com.ivy.data.db.sms.WriteSmsImportRecordDao
import com.ivy.data.db.sms.WriteTransactionMatchDao
import com.ivy.data.db.sms.TransactionMatchEntity
import com.ivy.sms.model.FinancialProvider
import com.ivy.sms.model.ParseConfidence
import java.time.Duration
import java.time.Instant
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Reconciles two single-leg SMS import records (a debit on one account + a
 * credit on another) into a single inter-account transfer.
 *
 * Matching is **confidence-based** — amount equality alone never merges two
 * transactions. Required signals (weighted into a score):
 *  - amount equality (within 0.01 ETB)
 *  - timestamp proximity (≤ 10 min by default)
 *  - complementary types (debit ↔ credit)
 *  - cross-provider counterparty hint ("from CBE", "to telebirr")
 *  - destination identifier belongs to a configured user account (via
 *    [AccountMatcher])
 */
@Singleton
class TransferReconciler @Inject constructor(
    private val recordDao: SmsImportRecordDao,
    private val writeRecordDao: WriteSmsImportRecordDao,
    private val matchDao: TransactionMatchDao,
    private val writeMatchDao: WriteTransactionMatchDao,
    private val accountMatcher: AccountMatcher,
) {

    data class ReconciliationResult(
        val matched: Boolean,
        val counterpartRecordId: UUID?,
        val confidence: ParseConfidence,
        val reason: String,
    )

    /**
     * Looks for a counterpart for [record] among recent import records.
     * Returns the counterpart record id + confidence when a high-confidence
     * match is found; null otherwise.
     */
    suspend fun findCounterpart(record: SmsImportRecordEntity): ReconciliationResult {
        val amount = record.amount
        val receivedAt = record.smsReceivedAt
        val windowStart = receivedAt.minus(Duration.ofMinutes(MATCH_WINDOW_MINUTES))
        val windowEnd = receivedAt.plus(Duration.ofMinutes(MATCH_WINDOW_MINUTES))
        val tolerance = 0.01

        val candidates = recordDao.findReconciliationCandidates(
            minAmount = amount - tolerance,
            maxAmount = amount + tolerance,
            startTime = windowStart,
            endTime = windowEnd,
        ).filter { it.id != record.id && it.status != "RECONCILED" }

        if (candidates.isEmpty()) {
            return ReconciliationResult(false, null, ParseConfidence.LOW, "no amount match")
        }

        // Score each candidate.
        var best: Pair<SmsImportRecordEntity, Int>? = null
        for (c in candidates) {
            val score = scoreMatch(record, c)
            if (best == null || score > best.second) {
                best = c to score
            }
        }

        val (counterpart, score) = best ?: return ReconciliationResult(
            false, null, ParseConfidence.LOW, "no candidate"
        )
        val confidence = when {
            score >= HIGH_MATCH_THRESHOLD -> ParseConfidence.HIGH
            score >= MEDIUM_MATCH_THRESHOLD -> ParseConfidence.MEDIUM
            else -> ParseConfidence.LOW
        }
        val reason = "score=$score counterpart=${counterpart.provider}"
        return if (confidence == ParseConfidence.HIGH) {
            ReconciliationResult(true, counterpart.id, confidence, reason)
        } else {
            ReconciliationResult(false, counterpart.id, confidence, reason)
        }
    }

    /**
     * Records a match linking [a] and [b] to [transferTransactionId].
     */
    suspend fun recordMatch(
        a: SmsImportRecordEntity,
        b: SmsImportRecordEntity,
        transferTransactionId: UUID,
        confidence: ParseConfidence,
    ) {
        writeMatchDao.save(
            TransactionMatchEntity(
                importRecordAId = a.id,
                importRecordBId = b.id,
                transferTransactionId = transferTransactionId,
                confidence = confidence.name,
            )
        )
        writeRecordDao.updateStatus(a.id, ImportStatus.RECONCILED.name)
        writeRecordDao.updateStatus(b.id, ImportStatus.RECONCILED.name)
    }

    private suspend fun scoreMatch(
        a: SmsImportRecordEntity,
        b: SmsImportRecordEntity,
    ): Int {
        if (a.id == b.id) return 0
        var score = 0
        // Amount equality (already filtered, but reward exactness).
        if (kotlin.math.abs(a.amount - b.amount) < 0.001) score += AMOUNT_POINTS

        // Timestamp proximity.
        val delta = Duration.between(a.smsReceivedAt, b.smsReceivedAt).abs().toMinutes()
        score += when {
            delta <= 2 -> TIME_POINTS
            delta <= 10 -> TIME_POINTS / 2
            else -> 0
        }

        // Complementary types: one debit-ish, one credit-ish.
        val aDebit = isDebitish(a)
        val bCredit = isCreditish(b)
        val aCredit = isCreditish(a)
        val bDebit = isDebitish(b)
        if ((aDebit && bCredit) || (aCredit && bDebit)) score += TYPE_POINTS

        // Different providers (inter-bank move) — a strong signal here.
        if (a.provider != b.provider) score += CROSS_PROVIDER_POINTS

        // Counterparty hints: one record's counterparty mentions the other's provider.
        val cpA = (a.counterpartyName ?: "").uppercase()
        val cpB = (b.counterpartyName ?: "").uppercase()
        if (cpA.contains(b.provider) || cpB.contains(a.provider)) {
            score += COUNTERPARTY_HINT_POINTS
        }

        // Destination account is a configured user account.
        val destSuffix = a.destinationAccountSuffix ?: b.destinationAccountSuffix
        if (destSuffix != null) {
            val provider = FinancialProvider.valueOf(a.provider)
            if (accountMatcher.isUserAccount(provider, destSuffix)) {
                score += OWNED_DEST_POINTS
            }
        }

        return score
    }

    private fun isDebitish(r: SmsImportRecordEntity): Boolean =
        r.status == "PENDING_MATCH" && r.importedTransactionId != null &&
            (r.amount > 0) // debit legs are stored as positive amounts leaving an account

    private fun isCreditish(r: SmsImportRecordEntity): Boolean =
        r.status == "PENDING_MATCH" && r.importedTransactionId != null

    companion object {
        const val MATCH_WINDOW_MINUTES = 10L
        const val AMOUNT_POINTS = 30
        const val TIME_POINTS = 25
        const val TYPE_POINTS = 20
        const val CROSS_PROVIDER_POINTS = 15
        const val COUNTERPARTY_HINT_POINTS = 10
        const val OWNED_DEST_POINTS = 10
        const val HIGH_MATCH_THRESHOLD = 75
        const val MEDIUM_MATCH_THRESHOLD = 50
    }
}
