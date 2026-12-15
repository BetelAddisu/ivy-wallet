package com.ivy.sms

import com.ivy.data.db.sms.SmsImportRecordDao
import com.ivy.data.db.sms.SmsImportRecordEntity
import com.ivy.data.db.sms.WriteSmsImportRecordDao
import com.ivy.data.model.AccountId
import com.ivy.data.model.Expense
import com.ivy.data.model.Income
import com.ivy.data.model.PositiveValue
import com.ivy.data.model.Transaction
import com.ivy.data.model.TransactionId
import com.ivy.data.model.Transfer
import com.ivy.data.model.primitive.NotBlankTrimmedString
import com.ivy.data.repository.TransactionRepository
import com.ivy.sms.model.FinancialProvider
import java.time.Duration
import java.util.UUID
import kotlin.math.abs

/**
 * Money moved between two of the user's own accounts (CBE → telebirr, …)
 * arrives as two SMS: a debit in one account and a credit in another. When
 * the same amount leaves one account and arrives in a different one within
 * [WINDOW], the two become a single Ivy transfer: not spending, not income,
 * and never a cash withdrawal.
 *
 * The debit may include the bank's fee: the credit then matches the debit's
 * principal (fees are kept on the "from" side, so balances still match).
 * Money in and out of the SAME account is left alone (paying on a
 * contractor's money is normal).
 */
internal class OwnTransfers(
    private val recordDao: SmsImportRecordDao,
    private val writeRecordDao: WriteSmsImportRecordDao,
    private val transactionRepository: TransactionRepository,
) {

    /** The pair that was just merged into [transfer]. */
    data class Paired(val transfer: Transfer, val info: SmsImporter.OwnTransfer)

    private enum class Side { DEBIT, CREDIT }

    /**
     * Looks for the other half of [record] (just saved as [trn]).
     * @return the merged transfer, or null when there is no other half.
     */
    suspend fun pair(record: SmsImportRecordEntity, trn: Transaction, cash: AccountId?): Paired? {
        val side = sideOf(record, trn, cash)
        val match = side?.let { candidates(record, it, cash).minByOrNull { (other, _) -> apart(other, record) } }
        return when {
            side == null || match == null -> null
            side == Side.DEBIT -> merge(record, trn, match.first, match.second)
            else -> merge(match.first, match.second, record, trn)
        }
    }

    /** Opposite side, another provider, within the window, same amount. */
    private suspend fun candidates(
        record: SmsImportRecordEntity,
        side: Side,
        cash: AccountId?,
    ): List<Pair<SmsImportRecordEntity, Transaction>> = recordDao.findAll()
        .filter { it.id != record.id && it.provider != record.provider && apart(it, record) <= WINDOW }
        .filter { if (side == Side.DEBIT) matches(record, it) else matches(it, record) }
        .mapNotNull { other ->
            other.importedTransactionId?.let { transactionRepository.findById(TransactionId(it)) }
                ?.let { other to it }
        }
        .filter { (other, otherTrn) -> sideOf(other, otherTrn, cash).let { it != null && it != side } }

    /**
     * "Not a transfer": the transfer becomes the debit and the credit again,
     * both waiting for a category. @return the two record ids, or empty.
     */
    suspend fun split(recordId: UUID, accountOf: suspend (String) -> AccountId): List<UUID> {
        val (transfer, debit, credit) = findMerged(recordId, accountOf) ?: return emptyList()
        transactionRepository.save(
            Expense(
                id = transfer.id, title = text(SmsTitles.PAYMENT), description = transfer.description,
                category = null, time = transfer.time, settled = true, metadata = transfer.metadata,
                tags = transfer.tags, value = transfer.fromValue, account = transfer.fromAccount,
            )
        )
        val income = Income(
            id = TransactionId(UUID.randomUUID()), title = text(SmsTitles.RECEIVED), description = null,
            category = null, time = credit.smsReceivedAt, settled = true, metadata = transfer.metadata,
            tags = emptyList(), value = transfer.toValue, account = transfer.toAccount,
        )
        transactionRepository.save(income)
        writeRecordDao.updateStatus(debit.id, SmsImporter.STATUS_NEEDS_CATEGORY)
        writeRecordDao.updateTransactionAndStatus(credit.id, income.id.value, SmsImporter.STATUS_NEEDS_CATEGORY)
        return listOf(debit.id, credit.id)
    }

    private data class Merged(
        val transfer: Transfer,
        val debit: SmsImportRecordEntity,
        val credit: SmsImportRecordEntity,
    )

    private suspend fun findMerged(recordId: UUID, accountOf: suspend (String) -> AccountId): Merged? {
        val transfer = recordDao.findById(recordId)?.importedTransactionId
            ?.let { transactionRepository.findById(TransactionId(it)) as? Transfer }
        val pair = transfer?.let { t -> recordDao.findAll().filter { it.importedTransactionId == t.id.value } }
            .orEmpty()
        val credit = pair.firstOrNull { accountOf(it.provider) == transfer?.toAccount }
        val debit = pair.firstOrNull { it.id != credit?.id }.takeIf { pair.size == 2 }
        return if (transfer != null && credit != null && debit != null) Merged(transfer, debit, credit) else null
    }

    private suspend fun merge(
        debit: SmsImportRecordEntity,
        debitTrn: Transaction,
        credit: SmsImportRecordEntity,
        creditTrn: Transaction,
    ): Paired? {
        val income = creditTrn as? Income
        val from = debitSideOf(debitTrn)
        if (income == null || from == null) return null
        val (fromAccount, fromValue) = from
        val to = providerName(credit.provider)
        val transfer = Transfer(
            id = debitTrn.id,
            title = text("To $to"),
            description = debitTrn.description ?: income.description,
            category = null,
            time = minOf(debitTrn.time, income.time),
            settled = true,
            metadata = debitTrn.metadata,
            tags = debitTrn.tags,
            fromAccount = fromAccount,
            fromValue = fromValue,
            toAccount = income.account,
            toValue = income.value,
        )
        transactionRepository.save(transfer)
        transactionRepository.deleteById(income.id)
        writeRecordDao.updateStatus(debit.id, SmsImporter.STATUS_IMPORTED)
        writeRecordDao.updateTransactionAndStatus(credit.id, transfer.id.value, SmsImporter.STATUS_IMPORTED)
        return Paired(
            transfer,
            SmsImporter.OwnTransfer(
                from = providerName(debit.provider),
                to = to,
                debitRecordId = debit.id,
                creditRecordId = credit.id,
            ),
        )
    }

    private fun debitSideOf(trn: Transaction): Pair<AccountId, PositiveValue>? = when (trn) {
        is Expense -> trn.account to trn.value
        is Transfer -> trn.fromAccount to trn.fromValue
        is Income -> null
    }

    /**
     * Debit: an expense that isn't a shop payment, or a guessed cash withdrawal.
     * Credit: any income. An already merged transfer is neither.
     */
    private fun sideOf(record: SmsImportRecordEntity, trn: Transaction, cash: AccountId?): Side? = when (trn) {
        is Income -> Side.CREDIT
        is Expense -> Side.DEBIT.takeUnless { record.merchantName != null && record.counterpartyName == null }
        is Transfer -> Side.DEBIT.takeIf { cash != null && trn.toAccount == cash }
    }

    private fun matches(debit: SmsImportRecordEntity, credit: SmsImportRecordEntity): Boolean =
        same(credit.amount, debit.amount) || same(credit.amount, debit.totalAmount ?: debit.amount)

    private fun same(a: Double, b: Double): Boolean = abs(a - b) < CENT

    private fun apart(a: SmsImportRecordEntity, b: SmsImportRecordEntity): Duration =
        Duration.between(a.smsReceivedAt, b.smsReceivedAt).abs()

    private fun providerName(name: String): String =
        FinancialProvider.entries.firstOrNull { it.name == name }?.displayName ?: name

    private fun text(value: String): NotBlankTrimmedString? = NotBlankTrimmedString.from(value).getOrNull()

    companion object {
        /** The owner's rule: same amount, out of one account and into another, within 10 minutes. */
        val WINDOW: Duration = Duration.ofMinutes(10)
        private const val CENT = 0.005
    }
}
