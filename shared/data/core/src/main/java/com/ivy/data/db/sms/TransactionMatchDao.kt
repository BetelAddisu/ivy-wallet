package com.ivy.data.db.sms

import androidx.room.Dao
import androidx.room.Query
import java.util.UUID

@Dao
interface TransactionMatchDao {
    @Query("SELECT * FROM transaction_matches WHERE importRecordAId = :id OR importRecordBId = :id LIMIT 1")
    suspend fun findByImportRecordId(id: UUID): TransactionMatchEntity?

    @Query("SELECT * FROM transaction_matches WHERE transferTransactionId = :transactionId LIMIT 1")
    suspend fun findByTransferTransactionId(transactionId: UUID): TransactionMatchEntity?

    @Query("SELECT * FROM transaction_matches")
    suspend fun findAll(): List<TransactionMatchEntity>
}
