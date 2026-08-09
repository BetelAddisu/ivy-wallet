package com.ivy.sms.classify

import com.ivy.data.db.sms.MerchantCategoryRuleDao
import com.ivy.data.db.sms.MerchantCategoryRuleEntity
import com.ivy.data.db.sms.WriteMerchantCategoryRuleDao
import com.ivy.sms.model.FinancialProvider
import com.ivy.sms.model.FinancialTransactionType
import com.ivy.sms.model.ParsedFinancialTransaction
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Result of categorization.
 *
 * @param categoryId Ivy category id, or null when no category could be
 * determined (transaction stays pending).
 * @param source which rule tier produced the result (for UI/debugging).
 */
data class ClassificationResult(
    val categoryId: UUID?,
    val source: ClassificationSource,
)

enum class ClassificationSource {
    USER_RULE,
    LEARNED_MERCHANT,
    PROVIDER_SEMANTICS,
    KEYWORD,
    DEFAULT,
    UNKNOWN,
}

/**
 * Offline, deterministic categorization engine. Rule hierarchy (highest
 * priority first):
 *
 * 1. Explicit user rule (userOverride)
 * 2. Learned merchant rule (from a user correction)
 * 3. Provider transaction semantics (airtime → Airtime, package → Internet,
 *    goods purchased → Shopping, transfer → Transfer)
 * 4. Keyword/category rule (English + Amharic)
 * 5. Default category (provider/type, user-configurable)
 * 6. Unknown / pending
 *
 * No LLM is required for core ingestion.
 *
 * [categoryIdByName] is supplied by the integration layer (a mapping from the
 * canonical category name → Ivy CategoryId). This keeps the classifier
 * decoupled from the category repository so it can be unit-tested in pure JVM.
 */
@Singleton
class TransactionClassifier @Inject constructor(
    private val ruleDao: MerchantCategoryRuleDao,
    private val writeRuleDao: WriteMerchantCategoryRuleDao,
) {

    /**
     * Canonical category names. The integration layer maps these to actual
     * Ivy [CategoryId]s via [categoryIdByName].
     */
    object Categories {
        const val AIRTIME = "Airtime"
        const val MOBILE_DATA = "Mobile Data / Internet"
        const val SHOPPING = "Shopping"
        const val TRANSFER = "Transfer"
        const val INCOME = "Income"
        const val FEES = "Bank Fees"
        const val UNKNOWN = "Unknown"
    }

    suspend fun classify(
        parsed: ParsedFinancialTransaction,
        categoryIdByName: Map<String, UUID>,
    ): ClassificationResult {
        // 1 + 2. Merchant rules (user override or learned).
        parsed.merchantName?.let { merchant ->
            val rule = findMerchantRule(parsed.provider, merchant)
            if (rule != null) {
                val source = if (rule.userOverride) ClassificationSource.USER_RULE
                else ClassificationSource.LEARNED_MERCHANT
                return ClassificationResult(rule.categoryId, source)
            }
        }

        // 3. Provider transaction semantics.
        semanticsCategory(parsed)?.let { name ->
            categoryIdByName[name]?.let { id ->
                return ClassificationResult(id, ClassificationSource.PROVIDER_SEMANTICS)
            }
        }

        // 4. Keyword rules (English + Amharic).
        keywordCategory(parsed, categoryIdByName)?.let { (id, name) ->
            if (id != null) {
                return ClassificationResult(id, ClassificationSource.KEYWORD)
            }
        }

        // 5. Default category.
        val defaultName = defaultCategoryName(parsed)
        categoryIdByName[defaultName]?.let { id ->
            return ClassificationResult(id, ClassificationSource.DEFAULT)
        }

        // 6. Unknown.
        return ClassificationResult(null, ClassificationSource.UNKNOWN)
    }

    private suspend fun findMerchantRule(
        provider: FinancialProvider,
        merchant: String,
    ): MerchantCategoryRuleEntity? {
        val exact = ruleDao.findByExactPattern(merchant.trim())
        if (exact != null) return exact
        // Substring/contains fallback across user rules.
        val all = ruleDao.findAll()
        return all.firstOrNull { rule ->
            val matches = merchant.contains(rule.merchantPattern, ignoreCase = true) ||
                rule.merchantPattern.contains(merchant, ignoreCase = true)
            matches && (rule.provider == null || rule.provider == provider.name)
        }
    }

    /**
     * Provider-semantic → canonical category name.
     */
    private fun semanticsCategory(parsed: ParsedFinancialTransaction): String? {
        val desc = (parsed.description ?: "").lowercase()
        val merchant = (parsed.merchantName ?: "").lowercase()
        val combined = "$desc $merchant"
        return when (parsed.type) {
            FinancialTransactionType.EXPENSE -> when {
                "airtime" in combined -> Categories.AIRTIME
                "internet" in combined || "data" in combined ||
                    "package" in combined || "telecom" in combined -> Categories.MOBILE_DATA
                "goods" in combined -> Categories.SHOPPING
                else -> null
            }
            FinancialTransactionType.INCOME -> Categories.INCOME
            FinancialTransactionType.TRANSFER -> Categories.TRANSFER
            FinancialTransactionType.CASH_WITHDRAWAL -> null
            FinancialTransactionType.UNKNOWN_DEBIT,
            FinancialTransactionType.UNKNOWN_CREDIT -> null
        }
    }

    /**
     * Keyword rules covering English + Amharic markers.
     */
    private fun keywordCategory(
        parsed: ParsedFinancialTransaction,
        categoryIdByName: Map<String, UUID>,
    ): Pair<UUID?, String>? {
        val text = listOfNotNull(parsed.description, parsed.merchantName, parsed.counterpartyName)
            .joinToString(" ")
            .lowercase()
        // Amharic keywords
        val amharic = parsed.description ?: "" + (parsed.merchantName ?: "")
        return when {
            text.contains("airtime") || text.contains("recharged") ||
                amharic.contains("የአየር ሰዓት") -> Categories.AIRTIME
            text.contains("package") || text.contains("internet") ||
                amharic.contains("ጥቅል") -> Categories.MOBILE_DATA
            text.contains("goods purchased") || text.contains("shopping") -> Categories.SHOPPING
            else -> null
        }?.let { name -> categoryIdByName[name]?.let { id -> id to name } }
    }

    private fun defaultCategoryName(parsed: ParsedFinancialTransaction): String = when (parsed.type) {
        FinancialTransactionType.EXPENSE -> Categories.SHOPPING
        FinancialTransactionType.INCOME -> Categories.INCOME
        FinancialTransactionType.TRANSFER -> Categories.TRANSFER
        FinancialTransactionType.CASH_WITHDRAWAL -> Categories.TRANSFER
        FinancialTransactionType.UNKNOWN_DEBIT,
        FinancialTransactionType.UNKNOWN_CREDIT -> Categories.UNKNOWN
    }

    /**
     * Learns a merchant→category rule from a user correction. Future
     * transactions from the same merchant use the learned category.
     */
    suspend fun learnFromCorrection(
        provider: FinancialProvider?,
        merchant: String,
        categoryId: UUID,
        fromTransactionId: UUID?,
        userOverride: Boolean = false,
    ) {
        val pattern = merchant.trim()
        if (pattern.isBlank()) return
        // Update existing learned rule for the same merchant if present.
        val existing = ruleDao.findByExactPattern(pattern)
        val entity = MerchantCategoryRuleEntity(
            merchantPattern = pattern,
            categoryId = categoryId,
            provider = provider?.name,
            userOverride = userOverride,
            learned = true,
            learnedFromTransactionId = fromTransactionId,
            id = existing?.id ?: UUID.randomUUID(),
        )
        writeRuleDao.save(entity)
    }

    /**
     * Saves an explicit user rule.
     */
    suspend fun saveUserRule(
        provider: FinancialProvider?,
        merchant: String,
        categoryId: UUID,
    ) {
        val pattern = merchant.trim()
        if (pattern.isBlank()) return
        val existing = ruleDao.findByExactPattern(pattern)
        val entity = MerchantCategoryRuleEntity(
            merchantPattern = pattern,
            categoryId = categoryId,
            provider = provider?.name,
            userOverride = true,
            learned = false,
            learnedFromTransactionId = null,
            id = existing?.id ?: UUID.randomUUID(),
        )
        writeRuleDao.save(entity)
    }
}
