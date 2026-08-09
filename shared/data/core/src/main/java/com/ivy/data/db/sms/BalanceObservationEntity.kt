package com.ivy.data.db.sms

import androidx.annotation.Keep
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.time.Instant
import java.util.UUID

/**
 * A balance observation extracted from a financial SMS ("Your current balance
 * is ETB X"). Each SMS may carry one observation; many observations over time
 * form an audit trail for an account.
 *
 * Only the normalized 4-digit [accountSuffix] is stored — never a full account
 * or phone number (privacy requirement).
 *
 * The observed balance is **authoritative evidence** of the account's balance
 * at [observedAt]; it is stronger than reconstructing from an incomplete SMS
 * history (see docs/financial-baseline-setup.md §2).
 */
@Keep
@Entity(
    tableName = "balance_observations",
    indices = [
        Index(value = ["provider", "accountSuffix", "observedAt"]),
        Index(value = ["sourceImportRecordId"])
    ]
)
data class BalanceObservationEntity(
    val provider: String,
    val accountSuffix: String,
    val balance: Double,
    val currency: String,
    val observedAt: Instant,
    val sourceImportRecordId: UUID?,
    val confidence: String,
    @PrimaryKey
    val id: UUID = UUID.randomUUID(),
)
