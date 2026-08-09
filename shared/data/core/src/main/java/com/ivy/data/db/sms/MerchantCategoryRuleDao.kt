package com.ivy.data.db.sms

import androidx.room.Dao
import androidx.room.Query
import java.util.UUID

@Dao
interface MerchantCategoryRuleDao {
    @Query("SELECT * FROM merchant_category_rules ORDER BY userOverride DESC, learned DESC")
    suspend fun findAll(): List<MerchantCategoryRuleEntity>

    @Query("SELECT * FROM merchant_category_rules WHERE userOverride = 1 ORDER BY merchantPattern")
    suspend fun findAllUserOverrides(): List<MerchantCategoryRuleEntity>

    @Query("SELECT * FROM merchant_category_rules WHERE merchantPattern = :pattern LIMIT 1")
    suspend fun findByExactPattern(pattern: String): MerchantCategoryRuleEntity?

    @Query("SELECT * FROM merchant_category_rules WHERE id = :id")
    suspend fun findById(id: UUID): MerchantCategoryRuleEntity?
}
