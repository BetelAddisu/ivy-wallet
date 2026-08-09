package com.ivy.data.db.sms

import androidx.room.Dao
import androidx.room.Upsert

@Dao
interface WriteBalanceObservationDao {
    @Upsert
    suspend fun save(value: BalanceObservationEntity)

    @Upsert
    suspend fun saveMany(values: List<BalanceObservationEntity>)

    @androidx.room.Query("DELETE FROM balance_observations WHERE sourceImportRecordId = :recordId")
    suspend fun deleteBySourceRecord(recordId: java.util.UUID)

    @androidx.room.Query("DELETE FROM balance_observations")
    suspend fun deleteAll()
}
