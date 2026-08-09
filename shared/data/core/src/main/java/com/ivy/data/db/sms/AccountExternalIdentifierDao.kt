package com.ivy.data.db.sms

import androidx.room.Dao
import androidx.room.Query
import java.util.UUID

@Dao
interface AccountExternalIdentifierDao {
    @Query("SELECT * FROM account_external_identifiers ORDER BY provider, label")
    suspend fun findAll(): List<AccountExternalIdentifierEntity>

    @Query("SELECT * FROM account_external_identifiers WHERE provider = :provider AND normalizedSuffix = :suffix LIMIT 1")
    suspend fun find(provider: String, suffix: String): AccountExternalIdentifierEntity?

    @Query("SELECT * FROM account_external_identifiers WHERE ivyAccountId = :accountId")
    suspend fun findAllByAccount(accountId: UUID): List<AccountExternalIdentifierEntity>

    @Query("SELECT * FROM account_external_identifiers WHERE provider = :provider")
    suspend fun findAllByProvider(provider: String): List<AccountExternalIdentifierEntity>
}
