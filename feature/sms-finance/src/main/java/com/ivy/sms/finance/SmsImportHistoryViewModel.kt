package com.ivy.sms.finance

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.ivy.base.threading.DispatchersProvider
import com.ivy.data.db.sms.SmsImportRecordDao
import com.ivy.data.db.sms.SmsImportRecordEntity
import com.ivy.data.db.sms.WriteSmsImportRecordDao
import com.ivy.data.model.Category
import com.ivy.data.model.Expense
import com.ivy.data.model.Income
import com.ivy.data.model.Transaction
import com.ivy.data.model.Transfer
import com.ivy.data.repository.CategoryRepository
import com.ivy.data.repository.TransactionRepository
import com.ivy.sms.classify.TransactionClassifier
import com.ivy.sms.ingest.ImportStatus
import com.ivy.sms.model.FinancialProvider
import com.ivy.ui.ComposeViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject

@Stable
@HiltViewModel
class SmsImportHistoryViewModel @Inject constructor(
    private val importRecordDao: SmsImportRecordDao,
    private val writeImportRecordDao: WriteSmsImportRecordDao,
    private val transactionRepository: TransactionRepository,
    private val categoryRepository: CategoryRepository,
    private val classifier: TransactionClassifier,
    private val dispatchers: DispatchersProvider,
) : ComposeViewModel<SmsImportHistoryState, SmsImportHistoryEvent>() {

    private var pendingItems by mutableStateOf<List<ImportRecordUi>>(emptyList())
    private var historyItems by mutableStateOf<List<ImportRecordUi>>(emptyList())
    private var categories by mutableStateOf<List<Category>>(emptyList())
    private var reviewTarget by mutableStateOf<ImportRecordUi?>(null)
    private var categoryPickerVisible by mutableStateOf(false)
    private var filter by mutableStateOf(HistoryFilter.PENDING)

    init { refresh() }

    fun refresh() {
        viewModelScope.launch {
            withContext(dispatchers.io) {
                categories = categoryRepository.findAll()
                val all = importRecordDao.findAll()
                val txs = transactionRepository.findByIds(
                    all.mapNotNull { it.importedTransactionId }
                        .distinct()
                        .map { com.ivy.data.model.TransactionId(it) }
                ).associateBy { it.id.value }
                val ui = all.map { mapToUi(it, txs) }
                pendingItems = ui.filter { isPending(it.status) }
                historyItems = ui
            }
        }
    }

    private fun isPending(status: ImportStatus): Boolean =
        status == ImportStatus.PENDING_CLASSIFICATION || status == ImportStatus.PENDING_MATCH

    private fun mapToUi(
        e: SmsImportRecordEntity,
        txs: Map<UUID, Transaction>,
    ): ImportRecordUi {
        val provider = runCatching { FinancialProvider.valueOf(e.provider) }
            .getOrDefault(FinancialProvider.CBE)
        val status = runCatching { ImportStatus.valueOf(e.status) }
            .getOrDefault(ImportStatus.IMPORTED)
        val tx = e.importedTransactionId?.let { txs[it] }
        val catName = tx?.category?.let { cid -> categories.firstOrNull { it.id == cid }?.name?.value }
            ?: ""
        val title = tx?.title?.value ?: e.merchantName ?: e.description ?: e.counterpartyName ?: ""
        return ImportRecordUi(
            recordId = e.id,
            provider = provider,
            transactionReference = e.transactionReference,
            smsReceivedAt = e.smsReceivedAt,
            status = status,
            amount = e.amount,
            currency = e.currency,
            fee = e.fee,
            vat = e.vat,
            drrf = e.drrf,
            totalAmount = e.totalAmount,
            merchantName = e.merchantName,
            description = e.description,
            importedTransactionId = e.importedTransactionId,
            importedTransaction = tx,
            importedTransactionTitle = title,
            importedTransactionCategoryName = catName,
        )
    }

    @Composable
    override fun uiState(): SmsImportHistoryState = SmsImportHistoryState(
        pendingItems = pendingItems.toImmutableList(),
        historyItems = historyItems.toImmutableList(),
        categories = categories.toImmutableList(),
        reviewTarget = reviewTarget,
        categoryPickerVisible = categoryPickerVisible,
        filter = filter,
    )

    override fun onEvent(event: SmsImportHistoryEvent) {
        viewModelScope.launch {
            when (event) {
                SmsImportHistoryEvent.Back -> {}
                is SmsImportHistoryEvent.SetFilter -> filter = event.filter
                is SmsImportHistoryEvent.OpenReview -> {
                    reviewTarget = event.item
                    categoryPickerVisible = false
                }
                SmsImportHistoryEvent.DismissReview -> {
                    reviewTarget = null
                    categoryPickerVisible = false
                }
                SmsImportHistoryEvent.ShowCategoryPicker -> categoryPickerVisible = true
                SmsImportHistoryEvent.HideCategoryPicker -> categoryPickerVisible = false
                is SmsImportHistoryEvent.ChangeCategory -> {
                    updateCategory(event.categoryId, learn = false)
                }
                is SmsImportHistoryEvent.ChangeCategoryAndLearn -> {
                    updateCategory(event.categoryId, learn = true)
                }
                SmsImportHistoryEvent.RejectImport -> rejectImport()
            }
        }
    }

    private suspend fun updateCategory(categoryId: UUID, learn: Boolean) {
        val target = reviewTarget ?: return
        val tx = target.importedTransaction ?: return
        withContext(dispatchers.io) {
            val updated = tx.withCategory(categoryId)
            transactionRepository.save(updated)
            if (learn) {
                val merchant = target.merchantName ?: target.description
                if (!merchant.isNullOrBlank()) {
                    classifier.learnFromCorrection(
                        provider = target.provider,
                        merchant = merchant,
                        categoryId = categoryId,
                        fromTransactionId = tx.id.value,
                    )
                }
            }
            refresh()
            reviewTarget = target.copy(
                importedTransaction = updated,
                importedTransactionCategoryName = categories
                    .firstOrNull { it.id.value == categoryId }?.name?.value ?: ""
            )
            categoryPickerVisible = false
        }
    }

    private suspend fun rejectImport() {
        val target = reviewTarget ?: return
        withContext(dispatchers.io) {
            target.importedTransaction?.let {
                runCatching { transactionRepository.deleteById(it.id) }
            }
            writeImportRecordDao.deleteById(target.recordId)
            refresh()
            reviewTarget = null
            categoryPickerVisible = false
        }
    }

    /** Returns a copy of the transaction with the category replaced. */
    private fun Transaction.withCategory(categoryId: UUID): Transaction {
        val cid = com.ivy.data.model.CategoryId(categoryId)
        return when (this) {
            is Expense -> copy(category = cid)
            is Income -> copy(category = cid)
            is Transfer -> copy(category = cid)
        }
    }
}

/** Formats the amount for display in the import list. */
internal fun formatAmount(amount: Double, currency: String): String {
    val formatted = String.format(java.util.Locale.US, "%,.2f", amount)
    return "$currency $formatted"
}
