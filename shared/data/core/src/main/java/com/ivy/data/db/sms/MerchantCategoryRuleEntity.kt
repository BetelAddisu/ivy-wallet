package com.ivy.data.db.sms

import androidx.annotation.Keep
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.UUID

/**
 * User-editable rule mapping a merchant (or keyword) to an Ivy category.
 *
 * [userOverride] rules take priority over learned rules; [learned] rules are
 * created automatically when the user corrects an auto-categorized transaction.
 */
@Keep
@Entity(
    tableName = "merchant_category_rules",
    indices = [
        Index(value = ["merchantPattern"]),
        Index(value = ["categoryId"])
    ]
)
data class MerchantCategoryRuleEntity(
    val merchantPattern: String,
    val categoryId: UUID,
    val provider: String?,
    val userOverride: Boolean,
    val learned: Boolean,
    val learnedFromTransactionId: UUID?,
    @PrimaryKey
    val id: UUID = UUID.randomUUID(),
)
