package com.ivy.data.db.sms

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import java.util.UUID

@Dao
interface WriteMerchantCategoryRuleDao {
    @Upsert
    suspend fun save(value: MerchantCategoryRuleEntity)

    @Query("DELETE FROM merchant_category_rules WHERE id = :id")
    suspend fun deleteById(id: UUID)

    @Query("DELETE FROM merchant_category_rules WHERE categoryId = :categoryId")
    suspend fun deleteAllByCategory(categoryId: UUID)

    @Query("DELETE FROM merchant_category_rules")
    suspend fun deleteAll()
}
