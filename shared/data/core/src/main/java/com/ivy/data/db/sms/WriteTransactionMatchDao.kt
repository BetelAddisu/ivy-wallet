package com.ivy.data.db.sms

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert

@Dao
interface WriteTransactionMatchDao {
    @Upsert
    suspend fun save(value: TransactionMatchEntity)

    @Query("DELETE FROM transaction_matches WHERE transferTransactionId = :transactionId")
    suspend fun deleteByTransferTransactionId(transactionId: java.util.UUID)

    @Query("DELETE FROM transaction_matches")
    suspend fun deleteAll()
}
