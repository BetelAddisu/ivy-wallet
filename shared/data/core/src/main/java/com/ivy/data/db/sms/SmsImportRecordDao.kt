package com.ivy.data.db.sms

import androidx.room.Dao
import androidx.room.Query
import java.util.UUID

@Dao
interface SmsImportRecordDao {
    @Query("SELECT * FROM sms_import_records WHERE dedupKey = :key LIMIT 1")
    suspend fun findByDedupKey(key: String): SmsImportRecordEntity?

    @Query("SELECT * FROM sms_import_records WHERE provider = :provider AND transactionReference = :ref LIMIT 1")
    suspend fun findByProviderAndReference(provider: String, ref: String): SmsImportRecordEntity?

    @Query("SELECT * FROM sms_import_records WHERE id = :id")
    suspend fun findById(id: UUID): SmsImportRecordEntity?

    @Query("SELECT * FROM sms_import_records WHERE importedTransactionId = :transactionId LIMIT 1")
    suspend fun findByTransactionId(transactionId: UUID): SmsImportRecordEntity?

    @Query("SELECT * FROM sms_import_records WHERE status = :status ORDER BY smsReceivedAt DESC")
    suspend fun findAllByStatus(status: String): List<SmsImportRecordEntity>

    @Query("SELECT * FROM sms_import_records ORDER BY smsReceivedAt DESC")
    suspend fun findAll(): List<SmsImportRecordEntity>

    @Query(
        "SELECT * FROM sms_import_records WHERE status = 'PENDING_CLASSIFICATION' " +
            "OR status = 'PENDING_MATCH' ORDER BY smsReceivedAt DESC LIMIT :limit"
    )
    suspend fun findPendingForReconciliation(limit: Int = 50): List<SmsImportRecordEntity>

    @Query(
        "SELECT * FROM sms_import_records WHERE status != 'RECONCILED' " +
            "AND amount BETWEEN :minAmount AND :maxAmount " +
            "AND smsReceivedAt BETWEEN :startTime AND :endTime " +
            "ORDER BY smsReceivedAt ASC"
    )
    suspend fun findReconciliationCandidates(
        minAmount: Double,
        maxAmount: Double,
        startTime: java.time.Instant,
        endTime: java.time.Instant
    ): List<SmsImportRecordEntity>

    @Query("SELECT COUNT(*) FROM sms_import_records")
    suspend fun count(): Long

    @Query("SELECT COUNT(*) FROM sms_import_records WHERE status = :status")
    suspend fun countByStatus(status: String): Long

    @Query("SELECT * FROM sms_import_records WHERE provider = :provider ORDER BY smsReceivedAt DESC LIMIT 1")
    suspend fun findLatestByProvider(provider: String): SmsImportRecordEntity?
}
