package com.ivy.data.db.sms

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import java.util.UUID

@Dao
interface WriteAccountExternalIdentifierDao {
    @Upsert
    suspend fun save(value: AccountExternalIdentifierEntity)

    @Upsert
    suspend fun saveMany(values: List<AccountExternalIdentifierEntity>)

    @Query("DELETE FROM account_external_identifiers WHERE id = :id")
    suspend fun deleteById(id: UUID)

    @Query("DELETE FROM account_external_identifiers WHERE ivyAccountId = :accountId")
    suspend fun deleteAllByAccount(accountId: UUID)

    @Query("DELETE FROM account_external_identifiers")
    suspend fun deleteAll()
}
