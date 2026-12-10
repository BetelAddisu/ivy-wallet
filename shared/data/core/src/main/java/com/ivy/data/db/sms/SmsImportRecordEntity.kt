package com.ivy.data.db.sms

import androidx.annotation.Keep
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.time.Instant
import java.util.UUID

/**
 * Provenance + deduplication record for a transaction imported from SMS.
 *
 * The [dedupKey] is the idempotency key (see com.ivy.sms.SmsImporter). The
 * [importedTransactionId] points at the resulting Ivy transaction; null while
 * a transaction is pending classification.
 *
 * Fee breakdown (fee/vat/drrf/totalAmount) is stored here rather than on the
 * Ivy transaction table so the sealed Transaction model is left untouched and
 * spending statistics are not inflated by fees.
 */
@Keep
@Entity(
    tableName = "sms_import_records",
    indices = [
        Index(value = ["dedupKey"], unique = true),
        Index(value = ["importedTransactionId"]),
        Index(value = ["status"]),
        Index(value = ["provider", "transactionReference"])
    ]
)
data class SmsImportRecordEntity(
    val provider: String,
    val transactionReference: String?,
    val rawMessageHash: String,
    val smsReceivedAt: Instant,
    val dedupKey: String,
    val importedTransactionId: UUID?,
    val status: String,
    val amount: Double,
    val currency: String,
    val fee: Double?,
    val vat: Double?,
    val drrf: Double?,
    val totalAmount: Double?,
    val sourceAccountSuffix: String?,
    val destinationAccountSuffix: String?,
    val counterpartyName: String?,
    val merchantName: String?,
    val merchantId: String?,
    val description: String?,
    val parseConfidence: String,
    @PrimaryKey
    val id: UUID = UUID.randomUUID(),
)
