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
import java.math.RoundingMode
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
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
 * ATM / cash withdrawals become a transfer to the "Cash" account (money
 * changes pocket, it isn't spent). A note found in the SMS ("Reason: rent")
 * becomes the transaction's description; the user can add one later from
 * the notification or the categorize screen.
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

        @Suppress("DataClassTypedIDs")
        data class Imported(
            val transaction: Transaction,
            val parsed: ParsedFinancialTransaction,
            val needsCategory: Boolean,
            val recordId: UUID,
            val categoryName: String?,
            /** Set when this SMS was the other half of a move between the user's own accounts. */
            val ownTransfer: OwnTransfer?,
        ) : Result

        /** A bank SMS that looks like money moved, in a wording Ivy doesn't know yet. */
        data class Unreadable(val provider: FinancialProvider) : Result
    }

    /** Money moved between two of the user's accounts: "CBE" → "telebirr". */
    @Suppress("DataClassTypedIDs")
    data class OwnTransfer(
        val from: String,
        val to: String,
        val debitRecordId: UUID,
        val creditRecordId: UUID,
    )

    private val ownTransfers = OwnTransfers(recordDao, writeRecordDao, transactionRepository)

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
        val note: String?,
        /** Who it was ("Shoa Supermarket", "Etenesh Asefa"), if Ivy can remember answers for them. */
        val who: String?,
        /** A person (transfer) rather than a shop: one person gets money for many things. */
        val isPerson: Boolean,
        /** Other transactions from [who] that are waiting too. */
        val similar: Int,
    )

    /** Bank fees and taxes of one month, already included in the transactions' amounts. */
    data class MonthFees(
        val month: YearMonth,
        val serviceCharges: Double,
        val vat: Double,
        val disasterRecovery: Double,
        val other: Double,
        val transactions: Int,
    ) {
        val total: Double get() = serviceCharges + vat + disasterRecovery + other
    }

    /** Parses and validates; null for non-financial or unsafe messages. */
    fun parse(message: SmsMessage): ParsedFinancialTransaction? =
        registry.parse(message)?.let { validate(it, message.body) }

    suspend fun import(message: SmsMessage, ignored: Set<FinancialProvider>): Result {
        val raw = registry.parse(message)
        val parsed = raw?.let { validate(it, message.body) }?.takeIf { it.provider !in ignored }
        return when {
            raw == null -> unreadable(message, ignored)
            parsed == null -> Result.Skipped
            else -> importParsed(parsed, message)
        }
    }

    private suspend fun importParsed(parsed: ParsedFinancialTransaction, message: SmsMessage): Result {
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
        val note = noteOf(message.body)
        val withdrawal = parsed.type == FinancialTransactionType.CASH_WITHDRAWAL
        val category = when {
            withdrawal -> null
            else -> learnedCategory(merchantKey)
                ?: (Categorizer.guess(parsed) ?: note?.let { Categorizer.guess(it, parsed.type) })
                    ?.let { categoryFor(it) }
        }
        val transaction = buildTransaction(parsed, message, accountId, category, note)
        transactionRepository.save(transaction)

        val needsCategory = category == null && transaction !is Transfer
        val record = record(parsed, message, dedupKey, merchantKey, transaction.id.value, needsCategory)
            .copy(id = existingRecordId ?: UUID.randomUUID())
        writeRecordDao.save(record)
        val paired = ownTransfers.pair(record, transaction, existingCashAccount())
        dataObserver.post(DataWriteEvent.AllDataChange)
        if (paired != null) {
            return Result.Imported(paired.transfer, parsed, false, record.id, null, paired.info)
        }
        val categoryName = category?.let { categoryRepository.findById(it)?.name?.value }
        return Result.Imported(transaction, parsed, needsCategory, record.id, categoryName, null)
    }

    private fun unreadable(message: SmsMessage, ignored: Set<FinancialProvider>): Result {
        val provider = registry.providerFor(message)?.takeIf { it !in ignored && looksLikeMoney(message.body) }
        return provider?.let { Result.Unreadable(it) } ?: Result.Skipped
    }

    /**
     * "Not a transfer": a move between the user's own accounts was a coincidence.
     * The debit and the credit come back, both waiting for a category.
     */
    suspend fun splitOwnTransfer(recordId: UUID): List<Pending> {
        val ids = ownTransfers.split(recordId) { provider ->
            accountFor(FinancialProvider.entries.first { it.name == provider })
        }
        if (ids.isEmpty()) return emptyList()
        dataObserver.post(DataWriteEvent.AllDataChange)
        return pending().filter { it.recordId in ids }
    }

    private suspend fun existingCashAccount(): AccountId? =
        accountRepository.findAll().firstOrNull { it.name.value.equals(CASH, ignoreCase = true) }?.id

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

    suspend fun pending(): List<Pending> {
        val records = recordDao.findAllByStatus(STATUS_NEEDS_CATEGORY)
        val waiting = records.mapNotNull { it.merchantName }.groupingBy { it }.eachCount()
        return records.mapNotNull { r ->
            val trnId = r.importedTransactionId ?: return@mapNotNull null
            val trn = transactionRepository.findById(TransactionId(trnId))
            if (trn == null || trn.category != null) {
                // Deleted, or categorized manually in the edit screen.
                writeRecordDao.updateStatus(r.id, STATUS_IMPORTED)
                return@mapNotNull null
            }
            val title = trn.title?.value ?: r.provider
            val transfer = PersonPrefix.find(title)
            Pending(
                recordId = r.id,
                transactionId = trnId,
                title = title,
                amount = r.totalAmount ?: r.amount,
                currency = r.currency,
                isIncome = trn is Income,
                time = trn.time,
                provider = FinancialProvider.entries.firstOrNull { it.name == r.provider }?.displayName ?: r.provider,
                note = trn.description?.value,
                who = r.merchantName?.let { title.removePrefix(transfer?.value.orEmpty()) },
                isPerson = r.counterpartyName != null || transfer != null,
                similar = r.merchantName?.let { (waiting[it] ?: 1) - 1 } ?: 0,
            )
        }
    }

    suspend fun countPending(): Long = recordDao.countByStatus(STATUS_NEEDS_CATEGORY)

    /**
     * Applies the user's answer to this transaction only. With [remember], Ivy
     * also learns it for the merchant or person (future SMS are categorized
     * without asking) and applies it to the other waiting transactions from them.
     * @return how many transactions were categorized.
     */
    suspend fun categorize(
        recordId: UUID,
        categoryId: CategoryId,
        note: String? = null,
        remember: Boolean = false,
    ): Int {
        if (!note.isNullOrBlank()) addNote(recordId, note)
        val record = recordDao.findById(recordId) ?: return 0
        val key = record.merchantName?.takeIf { remember }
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

    /**
     * The user says this debit was cash they took out: it becomes a transfer
     * from the bank to Cash (the fee stays spent). @return false if it can't be.
     */
    suspend fun markCashWithdrawal(recordId: UUID): Boolean {
        val record = recordDao.findById(recordId)
        val trn = record?.importedTransactionId?.let { transactionRepository.findById(TransactionId(it)) } as? Expense
            ?: return false
        val cash = PositiveValue(PositiveDouble.unsafe(record.amount), trn.value.asset)
        transactionRepository.save(
            Transfer(
                id = trn.id, title = text(WITHDRAWAL_TITLE), description = trn.description, category = null,
                time = trn.time, settled = true, metadata = trn.metadata, tags = trn.tags,
                fromAccount = trn.account, fromValue = trn.value, toAccount = cashAccount(), toValue = cash,
            )
        )
        writeRecordDao.updateStatus(recordId, STATUS_IMPORTED)
        dataObserver.post(DataWriteEvent.AllDataChange)
        return true
    }

    /**
     * The user says a detected withdrawal wasn't cash: it becomes an expense again
     * and waits for a category. @return it as a pending question, or null.
     */
    suspend fun undoCashWithdrawal(recordId: UUID): Pending? {
        val record = recordDao.findById(recordId)
        val cash = existingCashAccount()
        val trn = record?.importedTransactionId
            ?.let { transactionRepository.findById(TransactionId(it)) as? Transfer }
            ?.takeIf { it.toAccount == cash }
            ?: return null
        transactionRepository.save(
            Expense(
                id = trn.id, title = text(SmsTitles.PAYMENT),
                description = trn.description, category = null, time = trn.time, settled = true,
                metadata = trn.metadata, tags = trn.tags, value = trn.fromValue, account = trn.fromAccount,
            )
        )
        writeRecordDao.updateStatus(recordId, STATUS_NEEDS_CATEGORY)
        dataObserver.post(DataWriteEvent.AllDataChange)
        return pending().firstOrNull { it.recordId == recordId }
    }

    /**
     * Service charges, VAT and disaster-recovery fees per month, newest first.
     * They are already inside each transaction's amount; this is a separate view,
     * never counted again.
     */
    suspend fun feesByMonth(zone: ZoneId = ADDIS): List<MonthFees> = recordDao.findAll()
        .filter { r -> r.importedTransactionId?.let { transactionRepository.findById(TransactionId(it)) } != null }
        .filter { feesOf(it) > 0.0 }
        .groupBy { YearMonth.from(it.smsReceivedAt.atZone(zone)) }
        .map { (month, records) ->
            MonthFees(
                month = month,
                serviceCharges = records.sumOf { it.fee ?: 0.0 },
                vat = records.sumOf { it.vat ?: 0.0 },
                disasterRecovery = records.sumOf { it.drrf ?: 0.0 },
                other = records.sumOf { otherFeesOf(it) },
                transactions = records.size,
            )
        }
        .sortedByDescending { it.month }

    suspend fun skip(recordId: UUID) {
        writeRecordDao.updateStatus(recordId, STATUS_IMPORTED)
    }

    /**
     * Puts the user's [note] first in the transaction's description (replacing an
     * earlier note, keeping the fee). If Ivy still needs a category and the note
     * names one ("lunch", "taxi"), the transaction is categorized from it; that
     * is not remembered for the merchant, since one person gets paid for many things.
     * @return the category name picked from the note, if any.
     */
    suspend fun addNote(recordId: UUID, note: String): String? {
        val clean = note.trim().replace(Regex("\\s+"), " ").take(MAX_NOTE)
        val record = recordDao.findById(recordId)
        val trnId = record?.importedTransactionId
        val trn = trnId?.let { transactionRepository.findById(TransactionId(it)) }
        if (clean.isEmpty() || record == null || trn == null) return null

        val rest = trn.description?.value?.let { d ->
            val previous = record.description
            if (previous == null) d else d.removePrefix(previous).removePrefix(SEPARATOR)
        }?.takeIf { it.isNotBlank() }
        val description = text(listOfNotNull(clean, rest).joinToString(SEPARATOR))
        var updated = trn.withDescription(description)

        val guess = if (record.status == STATUS_NEEDS_CATEGORY && trn.category == null) {
            val type = if (trn is Income) FinancialTransactionType.INCOME else FinancialTransactionType.EXPENSE
            Categorizer.guess(clean, type)
        } else {
            null
        }
        if (guess != null) updated = updated.withCategory(categoryFor(guess))
        transactionRepository.save(updated)
        writeRecordDao.save(
            record.copy(
                description = clean,
                status = if (guess != null) STATUS_IMPORTED else record.status,
            )
        )
        dataObserver.post(DataWriteEvent.AllDataChange)
        return guess?.displayName
    }
    // endregion

    // region Mapping
    private suspend fun buildTransaction(
        parsed: ParsedFinancialTransaction,
        message: SmsMessage,
        account: AccountId,
        category: CategoryId?,
        note: String?,
    ): Transaction {
        val id = TransactionId(UUID.randomUUID())
        val time = timeOf(parsed, message)
        val asset = AssetCode.from(parsed.currency).getOrNull() ?: ETB
        val value = PositiveValue(PositiveDouble.unsafe(totalOf(parsed).toDouble()), asset)
        val title = text(titleOf(parsed))
        val description = text(descriptionOf(parsed, note))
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
                // The fee leaves the bank account but never reaches the pocket.
                fromAccount = account, fromValue = value, toAccount = cashAccount(),
                toValue = PositiveValue(PositiveDouble.unsafe(parsed.amount.toDouble()), asset),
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
        // Same normalized key, also here when it is a person: their answers are not remembered by default.
        counterpartyName = merchantKey?.takeIf { parsed.merchantName == null },
        merchantName = merchantKey,
        merchantId = null,
        description = null,
        parseConfidence = parsed.confidence.name,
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
        private const val SEPARATOR = " · "
        private const val MAX_NOTE = 120

        private val WITHDRAWAL = Regex(
            "\\bATM\\b(?!\\s*card)|\\bwithdr[ae]wn?\\b|\\bwithdrawal\\b|\\bcash[\\s-]?out\\b|\\bcashed out\\b|አውጥተዋል",
            RegexOption.IGNORE_CASE,
        )

        /** "Reason: rent", "Remark - lunch with Abel" … up to the end of the sentence. */
        private val NOTE = Regex(
            "\\b(?:reason|remarks?|narration|narrative|comment|purpose)\\s*[:=-]\\s*([^\\n.;|]{2,80})",
            RegexOption.IGNORE_CASE,
        )

        /**
         * Rejects unsafe amounts and airtime gifts; turns a debit that is an
         * ATM / cash withdrawal into [FinancialTransactionType.CASH_WITHDRAWAL].
         */
        /**
         * A bank SMS Ivy can't read but that moves money ("debited", "paid",
         * "ETB 1,000"), not a code, a promotion or a notice.
         */
        fun looksLikeMoney(body: String): Boolean =
            MoneyAmount.containsMatchIn(body) && MoneyVerb.containsMatchIn(body) && !NotMoney.containsMatchIn(body)

        private val MoneyAmount = Regex(
            "(?:ETB|Birr|ብር)\\s*[0-9]|[0-9][0-9,.]*\\s*(?:ETB|Birr|ብር)",
            RegexOption.IGNORE_CASE
        )
        private val MoneyVerb = Regex(
            "\\b(?:debited|credited|paid|transferr?ed|received|withdrawn|withdrew|deposited|sent|purchased|" +
                "bought|charged|cashed)\\b|ከፍለዋል|ተቀብለዋል|ልከዋል|ተቀንሷል|ገቢ ተደርጓል",
            RegexOption.IGNORE_CASE
        )
        private val NotMoney = Regex(
            "\\b(?:OTP|one[- ]time|verification|password|PIN|code is|promo(?:tion)?|offer|win|lottery|" +
                "discount)\\b",
            RegexOption.IGNORE_CASE
        )

        fun validate(parsed: ParsedFinancialTransaction, body: String): ParsedFinancialTransaction? {
            val amount = parsed.amount
            val safe = amount.signum() > 0 && amount <= MAX_AMOUNT
            // "You have received ETB 5 airtime" is phone credit, not money.
            val airtimeGift = parsed.type == FinancialTransactionType.INCOME &&
                parsed.description.orEmpty().contains("airtime", ignoreCase = true)
            val debit = parsed.type == FinancialTransactionType.EXPENSE ||
                parsed.type == FinancialTransactionType.TRANSFER ||
                parsed.type == FinancialTransactionType.UNKNOWN_DEBIT
            val withdrawal = debit && (WITHDRAWAL.containsMatchIn(body) || looksLikeCashWithdrawal(parsed))
            return when {
                !safe || airtimeGift -> null
                withdrawal -> parsed.copy(type = FinancialTransactionType.CASH_WITHDRAWAL)
                else -> parsed
            }
        }

        /**
         * CBE sends ATM and branch withdrawals as a bare "debited with ETB 4016.8
         * including Service charge …": nobody on the other side, a fee, and a
         * round amount (ETB 4,000). A wrong guess can be undone from the notification.
         */
        private fun looksLikeCashWithdrawal(parsed: ParsedFinancialTransaction): Boolean {
            val nobody = parsed.merchantName == null && parsed.counterpartyName == null
            val charged = listOfNotNull(parsed.fee, parsed.vat, parsed.disasterRecoveryFee).any { it.signum() > 0 }
            val round = parsed.amount.remainder(ROUND_CASH).signum() == 0
            return parsed.type == FinancialTransactionType.UNKNOWN_DEBIT && nobody && charged && round
        }

        private val ROUND_CASH = BigDecimal(100)
        private val ADDIS: ZoneId = ZoneId.of("Africa/Addis_Ababa")
        const val WITHDRAWAL_TITLE = SmsTitles.WITHDRAWAL
        private val PersonPrefix = Regex("^(?:To|From) ")

        private fun feesOf(r: SmsImportRecordEntity): Double =
            (r.fee ?: 0.0) + (r.vat ?: 0.0) + (r.drrf ?: 0.0) + otherFeesOf(r)

        /** Fees the SMS didn't itemize: total − amount − the itemized ones. */
        private fun otherFeesOf(r: SmsImportRecordEntity): Double {
            val itemized = (r.fee ?: 0.0) + (r.vat ?: 0.0) + (r.drrf ?: 0.0)
            val rest = (r.totalAmount ?: r.amount) - r.amount - itemized
            return if (rest > MIN_DIFF) rest else 0.0
        }

        /** The note the sender typed, when the SMS carries one. */
        fun noteOf(body: String): String? =
            NOTE.find(body)?.groupValues?.get(1)?.trim()?.trimEnd(',', ':')?.takeIf { it.length >= 2 }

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

        fun titleOf(parsed: ParsedFinancialTransaction): String = SmsTitles.of(parsed)

        /** Shown under the title in Ivy's lists: the note, then fees and VAT. */
        fun descriptionOf(parsed: ParsedFinancialTransaction, note: String?): String {
            val allFees = totalOf(parsed) - parsed.amount
            val vat = parsed.vat?.takeIf { it.signum() > 0 && allFees.signum() > 0 && it <= allFees }
            val fees = allFees - (vat ?: BigDecimal.ZERO)
            fun etb(v: BigDecimal): String = "${parsed.currency} ${v.setScale(2, RoundingMode.HALF_UP).toPlainString()}"
            return listOfNotNull(
                note,
                parsed.description?.takeIf { note == null && !it.startsWith("telebirr account") },
                fees.takeIf { it.signum() > 0 }?.let { "fees ${etb(it)}" },
                vat?.let { "VAT ${etb(it)}" },
            ).joinToString(SEPARATOR)
        }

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

        private fun Transaction.withDescription(description: NotBlankTrimmedString?): Transaction = when (this) {
            is Income -> copy(description = description)
            is Expense -> copy(description = description)
            is Transfer -> copy(description = description)
        }
    }
}
