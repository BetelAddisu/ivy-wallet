package com.ivy.data.db.sms

import androidx.room.Dao
import androidx.room.Query
import java.util.UUID

@Dao
interface BalanceObservationDao {

    @Query("SELECT * FROM balance_observations ORDER BY observedAt DESC")
    suspend fun findAll(): List<BalanceObservationEntity>

    @Query(
        "SELECT * FROM balance_observations WHERE provider = :provider " +
            "AND accountSuffix = :suffix ORDER BY observedAt DESC LIMIT 1"
    )
    suspend fun findLatestForAccount(provider: String, suffix: String): BalanceObservationEntity?

    @Query(
        "SELECT * FROM balance_observations WHERE provider = :provider " +
            "AND accountSuffix = :suffix ORDER BY observedAt ASC"
    )
    suspend fun findAllForAccount(provider: String, suffix: String): List<BalanceObservationEntity>

    @Query("SELECT * FROM balance_observations WHERE sourceImportRecordId = :recordId LIMIT 1")
    suspend fun findBySourceRecord(recordId: UUID): BalanceObservationEntity?

    @Query(
        "SELECT provider, accountSuffix, balance, currency, observedAt, " +
            "MAX(observedAt) as maxObservedAt FROM balance_observations " +
            "GROUP BY provider, accountSuffix ORDER BY maxObservedAt DESC"
    )
    suspend fun findLatestPerAccount(): List<LatestBalanceProjection>

    @Query("SELECT COUNT(*) FROM balance_observations")
    suspend fun count(): Long
}

/**
 * Projected row: the most recent observation for each (provider, suffix).
 * Used by the initial-setup screen to list detected accounts + balances.
 */
data class LatestBalanceProjection(
    val provider: String,
    val accountSuffix: String,
    val balance: Double,
    val currency: String,
    val observedAt: java.time.Instant,
    val maxObservedAt: java.time.Instant,
)
