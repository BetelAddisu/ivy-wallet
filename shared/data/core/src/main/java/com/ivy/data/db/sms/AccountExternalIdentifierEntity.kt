package com.ivy.data.db.sms

import androidx.annotation.Keep
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.time.Instant
import java.util.UUID

/**
 * Links an Ivy account to an external bank/mobile-money identifier.
 *
 * Only the normalized 4-digit [normalizedSuffix] is ever stored — never a full
 * account number or phone number (see security/privacy requirements).
 */
@Keep
@Entity(
    tableName = "account_external_identifiers",
    indices = [
        Index(value = ["provider", "normalizedSuffix"], unique = true),
        Index(value = ["ivyAccountId"])
    ]
)
data class AccountExternalIdentifierEntity(
    val provider: String,
    val identifierType: String,
    val normalizedSuffix: String,
    val ivyAccountId: UUID,
    val label: String?,
    @PrimaryKey
    val id: UUID = UUID.randomUUID(),
)
