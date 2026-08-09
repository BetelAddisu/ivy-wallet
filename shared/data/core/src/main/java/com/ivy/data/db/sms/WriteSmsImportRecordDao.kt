package com.ivy.data.db.sms

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import java.util.UUID

@Dao
interface WriteSmsImportRecordDao {
    @Upsert
    suspend fun save(value: SmsImportRecordEntity)

    @Query("UPDATE sms_import_records SET importedTransactionId = :transactionId, status = :status WHERE id = :id")
    suspend fun updateTransactionAndStatus(id: UUID, transactionId: UUID, status: String)

    @Query("UPDATE sms_import_records SET status = :status WHERE id = :id")
    suspend fun updateStatus(id: UUID, status: String)

    @Query("DELETE FROM sms_import_records WHERE id = :id")
    suspend fun deleteById(id: UUID)

    @Query("DELETE FROM sms_import_records")
    suspend fun deleteAll()
}
