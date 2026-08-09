package com.ivy.sms.finance

import com.ivy.data.model.Category
import com.ivy.data.model.Transaction
import com.ivy.sms.ingest.ImportStatus
import com.ivy.sms.model.FinancialProvider
import kotlinx.collections.immutable.ImmutableList
import java.time.Instant
import java.util.UUID

data class SmsImportHistoryState(
    val pendingItems: ImmutableList<ImportRecordUi>,
    val historyItems: ImmutableList<ImportRecordUi>,
    val categories: ImmutableList<Category>,
    val reviewTarget: ImportRecordUi?,
    val categoryPickerVisible: Boolean,
    val filter: HistoryFilter,
)

enum class HistoryFilter { ALL, PENDING, IMPORTED }

data class ImportRecordUi(
    val recordId: UUID,
    val provider: FinancialProvider,
    val transactionReference: String?,
    val smsReceivedAt: Instant,
    val status: ImportStatus,
    val amount: Double,
    val currency: String,
    val fee: Double?,
    val vat: Double?,
    val drrf: Double?,
    val totalAmount: Double?,
    val merchantName: String?,
    val description: String?,
    val importedTransactionId: UUID?,
    val importedTransaction: Transaction?,
    val importedTransactionTitle: String,
    val importedTransactionCategoryName: String,
)

sealed interface SmsImportHistoryEvent {
    data object Back : SmsImportHistoryEvent
    data class SetFilter(val filter: HistoryFilter) : SmsImportHistoryEvent
    data class OpenReview(val item: ImportRecordUi) : SmsImportHistoryEvent
    data object DismissReview : SmsImportHistoryEvent
    data object ShowCategoryPicker : SmsImportHistoryEvent
    data object HideCategoryPicker : SmsImportHistoryEvent
    data class ChangeCategory(val categoryId: UUID) : SmsImportHistoryEvent
    data class ChangeCategoryAndLearn(val categoryId: UUID) : SmsImportHistoryEvent
    data object RejectImport : SmsImportHistoryEvent
}
