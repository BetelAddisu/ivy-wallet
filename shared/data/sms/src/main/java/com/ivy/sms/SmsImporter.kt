package com.ivy.sms

import com.ivy.data.DataObserver
import com.ivy.data.DataWriteEvent
import com.ivy.data.db.sms.AccountExternalIdentifierDao
import com.ivy.data.db.sms.AccountExternalIdentifierEntity
import com.ivy.data.db.sms.MerchantCategoryRuleDao
import com.ivy.data.db.sms.MerchantCategoryRuleEntity
import com.ivy.data.db.sms.SmsImportRecordDao
import com.ivy.data.db.sms.SmsImportRecordEntity
import com.ivy.data.db.sms.WriteAccountExternalIdentifierDao
import com.ivy.data.db.sms.WriteMerchantCategoryRuleDao
import com.ivy.data.db.sms.WriteSmsImportRecordDao
import com.ivy.data.model.Account
import com.ivy.data.model.AccountId
import com.ivy.data.model.Category
import com.ivy.data.model.CategoryId
import com.ivy.data.model.Expense
import com.ivy.data.model.Income
import com.ivy.data.model.PositiveValue
import com.ivy.data.model.Transaction
import com.ivy.data.model.TransactionId
import com.ivy.data.model.TransactionMetadata
import com.ivy.data.model.Transfer
import com.ivy.data.model.primitive.AssetCode
import com.ivy.data.model.primitive.ColorInt
import com.ivy.data.model.primitive.IconAsset
import com.ivy.data.model.primitive.NotBlankTrimmedString
import com.ivy.data.model.primitive.PositiveDouble
import com.ivy.data.repository.AccountRepository
import com.ivy.data.repository.CategoryRepository
import com.ivy.data.repository.TransactionRepository
import com.ivy.domain.usecase.account.AccountBalanceUseCase
import com.ivy.sms.model.FinancialProvider
import com.ivy.sms.model.FinancialTransactionType
import com.ivy.sms.model.ParsedFinancialTransaction
import com.ivy.sms.model.SmsMessage
import com.ivy.sms.parser.ProviderParserRegistry
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * The whole SMS pipeline in one place:
 *
 * parse → validate → skip duplicates → find/create the provider's account →
 * categorize (learned answer > keyword) → save the Ivy transaction.
 *
 * One Ivy account per provider (CBE, telebirr, …), created automatically:
 * no manual account linking.
 */
@Suppress("LongParameterList", "TooManyFunctions")
@Singleton
class SmsImporter @Inject constructor(
    private val registry: ProviderParserRegistry,
    private val recordDao: SmsImportRecordDao,
    private val writeRecordDao: WriteSmsImportRecordDao,
    private val identifierDao: AccountExternalIdentifierDao,
    private val writeIdentifierDao: WriteAccountExternalIdentifierDao,
    private val ruleDao: MerchantCategoryRuleDao,
    private val writeRuleDao: WriteMerchantCategoryRuleDao,
    private val accountRepository: AccountRepository,
    private val categoryRepository: CategoryRepository,
    private val transactionRepository: TransactionRepository,
    private val accountBalanceUseCase: AccountBalanceUseCase,
    private val dataObserver: DataObserver,
) {

    sealed interface Result {
        data object Skipped : Result
        data object Duplicate : Result
        data class Imported(
            val transaction: Transaction,
            val parsed: ParsedFinancialTransaction,
            val needsCategory: Boolean,
        ) : Result
    }

    /** A transaction Ivy wasn't sure how to categorize. */
    @Suppress("DataClassTypedIDs")
    data class Pending(
        val recordId: UUID,
        val transactionId: UUID,
        val title: String,
        val amount: Double,
        val currency: String,
        val isIncome: Boolean,
        val time: Instant,
        val provider: String,
    )

    /** Parses and validates; null for non-financial or unsafe messages. */
    fun parse(message: SmsMessage): ParsedFinancialTransaction? {
        val parsed = registry.parse(message) ?: return null
        val amount = parsed.amount
        val safe = amount.signum() > 0 && amount <= MAX_AMOUNT
        // "You have received ETB 5 airtime" is phone credit, not money.
        val airtimeGift = parsed.type == FinancialTransactionType.INCOME &&
            parsed.description.orEmpty().contains("airtime", ignoreCase = true)
        return parsed.takeIf { safe && !airtimeGift }
    }

    suspend fun import(message: SmsMessage, ignored: Set<FinancialProvider>): Result {
        val parsed = parse(message)?.takeIf { it.provider !in ignored } ?: return Result.Skipped
        val dedupKey = "${parsed.provider}:${parsed.transactionId ?: parsed.rawMessageHash}"
        val existing = recordDao.findByDedupKey(dedupKey)
        return if (existing?.importedTransactionId != null) {
            Result.Duplicate
        } else {
            save(parsed, message, dedupKey, existing?.id)
        }
    }

    private suspend fun save(
        parsed: ParsedFinancialTransaction,
        message: SmsMessage,
        dedupKey: String,
        existingRecordId: UUID?,
    ): Result.Imported {
        val accountId = accountFor(parsed.provider)
        val merchantKey = Categorizer.merchantKey(parsed)
        val category = learnedCategory(merchantKey) ?: Categorizer.guess(parsed)?.let { categoryFor(it) }
        val transaction = buildTransaction(parsed, message, accountId, category)
        transactionRepository.save(transaction)

        val needsCategory = category == null && transaction !is Transfer
        writeRecordDao.save(
            record(parsed, message, dedupKey, merchantKey, transaction.id.value, needsCategory, existingRecordId)
        )
        dataObserver.post(DataWriteEvent.AllDataChange)
        return Result.Imported(transaction, parsed, needsCategory)
    }

    /** True when no SMS newer than [time] was imported for [provider]. */
    suspend fun isLatest(provider: FinancialProvider, time: Instant): Boolean {
        val latest = recordDao.findLatestByProvider(provider.name) ?: return true
        return !latest.smsReceivedAt.isAfter(time)
    }

    // region Accounts & balances
    suspend fun accountFor(provider: FinancialProvider): AccountId {
        val linked = identifierDao.findAllByProvider(provider.name).firstOrNull()
        if (linked != null && accountRepository.findById(AccountId(linked.ivyAccountId)) != null) {
            return AccountId(linked.ivyAccountId)
        }
        val account = findOrCreateAccount(provider.displayName, provider.icon)
        writeIdentifierDao.save(
            AccountExternalIdentifierEntity(
                provider = provider.name,
                identifierType = "provider",
                normalizedSuffix = ANY_SUFFIX,
                ivyAccountId = account.value,
                label = provider.displayName,
                id = linked?.id ?: UUID.randomUUID(),
            )
        )
        return account
    }

    suspend fun cashAccount(): AccountId = findOrCreateAccount(CASH, "cash")

    /**
     * Adds a correcting income/expense so the account balance equals [target].
     * No-op when it already does.
     */
    suspend fun setBalance(account: AccountId, target: Double, time: Instant, title: String) {
        val asset = accountRepository.findById(account)?.asset ?: ETB
        val current = accountBalanceUseCase.calculate(account)[asset]?.value ?: 0.0
        val diff = target - current
        if (abs(diff) < MIN_DIFF) return
        val value = PositiveValue(PositiveDouble.unsafe(abs(diff)), asset)
        val adjustment = if (diff > 0) {
            Income(
                id = TransactionId(UUID.randomUUID()), title = text(title), description = null,
                category = null, time = time, settled = true, metadata = noMetadata(),
                tags = emptyList(), value = value, account = account,
            )
        } else {
            Expense(
                id = TransactionId(UUID.randomUUID()), title = text(title), description = null,
                category = null, time = time, settled = true, metadata = noMetadata(),
                tags = emptyList(), value = value, account = account,
            )
        }
        transactionRepository.save(adjustment)
        dataObserver.post(DataWriteEvent.AllDataChange)
    }

    private suspend fun findOrCreateAccount(name: String, icon: String): AccountId {
        accountRepository.findAll().firstOrNull { it.name.value.equals(name, ignoreCase = true) }
            ?.let { return it.id }
        val account = Account(
            id = AccountId(UUID.randomUUID()),
            name = NotBlankTrimmedString.unsafe(name),
            asset = ETB,
            color = ColorInt(ACCOUNT_COLOR.toInt()),
            icon = IconAsset.from(icon).getOrNull(),
            includeInBalance = true,
            orderNum = accountRepository.findMaxOrderNum() + 1.0,
        )
        accountRepository.save(account)
        return account.id
    }
    // endregion

    // region Categories
    /** Creates the auto-categories that don't exist yet (matched by name). */
    suspend fun ensureCategories() {
        SmsCategory.entries.forEach { categoryFor(it) }
    }

    private suspend fun categoryFor(smsCategory: SmsCategory): CategoryId {
        categoryRepository.findAll()
            .firstOrNull { it.name.value.equals(smsCategory.displayName, ignoreCase = true) }
            ?.let { return it.id }
        val category = Category(
            id = CategoryId(UUID.randomUUID()),
            name = NotBlankTrimmedString.unsafe(smsCategory.displayName),
            color = ColorInt(smsCategory.color.toInt()),
            icon = IconAsset.from(smsCategory.icon).getOrNull(),
            orderNum = categoryRepository.findMaxOrderNum() + 1.0,
        )
        categoryRepository.save(category)
        return category.id
    }

    private suspend fun learnedCategory(merchantKey: String?): CategoryId? =
        merchantKey?.let { ruleDao.findByExactPattern(it) }
            ?.let { CategoryId(it.categoryId) }
            ?.takeIf { categoryRepository.findById(it) != null }

    suspend fun pending(): List<Pending> = recordDao.findAllByStatus(STATUS_NEEDS_CATEGORY).mapNotNull { r ->
        val trnId = r.importedTransactionId ?: return@mapNotNull null
        val trn = transactionRepository.findById(TransactionId(trnId))
        if (trn == null || trn.category != null) {
            // Deleted, or categorized manually in the edit screen.
            writeRecordDao.updateStatus(r.id, STATUS_IMPORTED)
            return@mapNotNull null
        }
        Pending(
            recordId = r.id,
            transactionId = trnId,
            title = trn.title?.value ?: r.provider,
            amount = r.totalAmount ?: r.amount,
            currency = r.currency,
            isIncome = trn is Income,
            time = trn.time,
            provider = FinancialProvider.entries.firstOrNull { it.name == r.provider }?.displayName ?: r.provider,
        )
    }

    suspend fun countPending(): Long = recordDao.countByStatus(STATUS_NEEDS_CATEGORY)

    /**
     * Applies the user's answer, remembers it for the merchant and applies it to
     * every other pending transaction from the same merchant.
     * @return how many transactions were categorized.
     */
    suspend fun categorize(recordId: UUID, categoryId: CategoryId): Int {
        val record = recordDao.findById(recordId) ?: return 0
        val key = record.merchantName
        if (key != null) {
            val existing = ruleDao.findByExactPattern(key)
            writeRuleDao.save(
                MerchantCategoryRuleEntity(
                    merchantPattern = key,
                    categoryId = categoryId.value,
                    provider = null,
                    userOverride = true,
                    learned = true,
                    learnedFromTransactionId = record.importedTransactionId,
                    id = existing?.id ?: UUID.randomUUID(),
                )
            )
        }
        val targets = recordDao.findAllByStatus(STATUS_NEEDS_CATEGORY)
            .filter { it.id == recordId || (key != null && it.merchantName == key) }
        targets.forEach { r ->
            r.importedTransactionId?.let { id ->
                transactionRepository.findById(TransactionId(id))?.let { trn ->
                    transactionRepository.save(trn.withCategory(categoryId))
                }
            }
            writeRecordDao.updateStatus(r.id, STATUS_IMPORTED)
        }
        dataObserver.post(DataWriteEvent.AllDataChange)
        return targets.size
    }

    suspend fun skip(recordId: UUID) {
        writeRecordDao.updateStatus(recordId, STATUS_IMPORTED)
    }
    // endregion

    // region Mapping
    private suspend fun buildTransaction(
        parsed: ParsedFinancialTransaction,
        message: SmsMessage,
        account: AccountId,
        category: CategoryId?,
    ): Transaction {
        val id = TransactionId(UUID.randomUUID())
        val time = timeOf(parsed, message)
        val asset = AssetCode.from(parsed.currency).getOrNull() ?: ETB
        val value = PositiveValue(PositiveDouble.unsafe(totalOf(parsed).toDouble()), asset)
        val title = text(titleOf(parsed))
        val description = text(descriptionOf(parsed))
        return when (parsed.type) {
            FinancialTransactionType.INCOME,
            FinancialTransactionType.UNKNOWN_CREDIT -> Income(
                id = id, title = title, description = description, category = category,
                time = time, settled = true, metadata = noMetadata(), tags = emptyList(),
                value = value, account = account,
            )
            FinancialTransactionType.CASH_WITHDRAWAL -> Transfer(
                id = id, title = title, description = description, category = null,
                time = time, settled = true, metadata = noMetadata(), tags = emptyList(),
                fromAccount = account, fromValue = value, toAccount = cashAccount(), toValue = value,
            )
            FinancialTransactionType.EXPENSE,
            FinancialTransactionType.TRANSFER,
            FinancialTransactionType.UNKNOWN_DEBIT -> Expense(
                id = id, title = title, description = description, category = category,
                time = time, settled = true, metadata = noMetadata(), tags = emptyList(),
                value = value, account = account,
            )
        }
    }

    @Suppress("LongParameterList")
    private fun record(
        parsed: ParsedFinancialTransaction,
        message: SmsMessage,
        dedupKey: String,
        merchantKey: String?,
        transactionId: UUID,
        needsCategory: Boolean,
        existingId: UUID?,
    ): SmsImportRecordEntity = SmsImportRecordEntity(
        provider = parsed.provider.name,
        transactionReference = parsed.transactionId,
        rawMessageHash = parsed.rawMessageHash,
        smsReceivedAt = timeOf(parsed, message),
        dedupKey = dedupKey,
        importedTransactionId = transactionId,
        status = if (needsCategory) STATUS_NEEDS_CATEGORY else STATUS_IMPORTED,
        amount = parsed.amount.toDouble(),
        currency = parsed.currency,
        fee = parsed.fee?.toDouble(),
        vat = parsed.vat?.toDouble(),
        drrf = parsed.disasterRecoveryFee?.toDouble(),
        totalAmount = totalOf(parsed).toDouble(),
        sourceAccountSuffix = null,
        destinationAccountSuffix = null,
        counterpartyName = null,
        merchantName = merchantKey,
        merchantId = null,
        description = null,
        parseConfidence = parsed.confidence.name,
        id = existingId ?: UUID.randomUUID(),
    )
    // endregion

    companion object {
        const val STATUS_IMPORTED = "IMPORTED"
        const val STATUS_NEEDS_CATEGORY = "NEEDS_CATEGORY"
        const val CASH = "Cash"
        private const val ANY_SUFFIX = "*"
        private const val MIN_DIFF = 0.01
        private const val ACCOUNT_COLOR = 0xFF5C3DF5
        private val MAX_AMOUNT = BigDecimal.valueOf(1_000_000_000L)
        private val ETB = AssetCode.unsafe("ETB")

        /**
         * The time printed in the SMS, unless it's missing or later than the SMS
         * arrived (a misread date must never push money into the future, where
         * Ivy doesn't count it in the balance).
         */
        fun timeOf(parsed: ParsedFinancialTransaction, message: SmsMessage): Instant =
            parsed.timestamp?.takeIf { !it.isAfter(message.receivedAt.plus(CLOCK_SKEW)) }
                ?: message.receivedAt

        private val CLOCK_SKEW = java.time.Duration.ofMinutes(10)

        /** What actually left/entered the account: principal + fees. */
        fun totalOf(parsed: ParsedFinancialTransaction): BigDecimal {
            parsed.totalAmount?.takeIf { it >= parsed.amount }?.let { return it }
            val fees = listOfNotNull(parsed.fee, parsed.vat, parsed.disasterRecoveryFee)
                .fold(BigDecimal.ZERO, BigDecimal::add)
            val debit = parsed.type != FinancialTransactionType.INCOME &&
                parsed.type != FinancialTransactionType.UNKNOWN_CREDIT
            return if (debit) parsed.amount + fees else parsed.amount
        }

        /** [totalOf] signed by its effect on the account: + money in, − money out. */
        fun signedTotalOf(parsed: ParsedFinancialTransaction): BigDecimal {
            val credit = parsed.type == FinancialTransactionType.INCOME ||
                parsed.type == FinancialTransactionType.UNKNOWN_CREDIT
            return if (credit) totalOf(parsed) else totalOf(parsed).negate()
        }

        /**
         * The account balance now: the newest balance an SMS states plus every
         * later transaction (some SMS, e.g. telebirr airtime, state no balance).
         * [parsed] is oldest first. Null when no SMS states a balance.
         */
        fun currentBalanceOf(parsed: List<ParsedFinancialTransaction>): BigDecimal? {
            val last = parsed.indexOfLast { it.balanceAfter != null }
            val stated = parsed.getOrNull(last)?.balanceAfter ?: return null
            return parsed.drop(last + 1).fold(stated) { acc, p -> acc + signedTotalOf(p) }
        }

        fun titleOf(parsed: ParsedFinancialTransaction): String {
            val who = parsed.merchantName ?: parsed.counterpartyName
            return when {
                parsed.merchantName != null -> parsed.merchantName
                who != null && parsed.type == FinancialTransactionType.TRANSFER -> "To $who"
                who != null -> "From $who"
                parsed.description != null -> parsed.description
                parsed.type == FinancialTransactionType.INCOME ||
                    parsed.type == FinancialTransactionType.UNKNOWN_CREDIT -> "${parsed.provider.displayName} credit"
                else -> "${parsed.provider.displayName} debit"
            }.orEmpty().take(MAX_TITLE)
        }

        private fun descriptionOf(parsed: ParsedFinancialTransaction): String = listOfNotNull(
            parsed.description,
            "${parsed.provider.displayName} SMS",
            parsed.transactionId?.let { "ref $it" },
            (totalOf(parsed) - parsed.amount).takeIf { it.signum() > 0 }?.let { "fees ${it.toPlainString()}" },
        ).joinToString(" · ")

        private fun text(value: String): NotBlankTrimmedString? = NotBlankTrimmedString.from(value).getOrNull()

        private fun noMetadata(): TransactionMetadata = TransactionMetadata(
            recurringRuleId = null,
            paidForDateTime = null,
            loanId = null,
            loanRecordId = null,
        )

        private fun Transaction.withCategory(category: CategoryId): Transaction = when (this) {
            is Income -> copy(category = category)
            is Expense -> copy(category = category)
            is Transfer -> copy(category = category)
        }

        private const val MAX_TITLE = 60
    }
}
