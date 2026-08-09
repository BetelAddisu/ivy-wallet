package com.ivy.data.db.sms

import androidx.annotation.Keep
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.UUID

/**
 * Links two [SmsImportRecordEntity]s that were reconciled into a single Ivy
 * Transfer (e.g. a Dashen debit SMS + a Telebirr credit SMS for the same
 * real-world inter-bank transfer).
 */
@Keep
@Entity(
    tableName = "transaction_matches",
    indices = [
        Index(value = ["importRecordAId"]),
        Index(value = ["importRecordBId"]),
        Index(value = ["transferTransactionId"])
    ]
)
data class TransactionMatchEntity(
    val importRecordAId: UUID,
    val importRecordBId: UUID,
    val transferTransactionId: UUID,
    val confidence: String,
    @PrimaryKey
    val id: UUID = UUID.randomUUID(),
)
