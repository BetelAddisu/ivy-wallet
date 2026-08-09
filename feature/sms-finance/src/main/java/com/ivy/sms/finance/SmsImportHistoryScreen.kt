package com.ivy.sms.finance

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ivy.data.model.Category
import com.ivy.design.l0_system.Gray
import com.ivy.design.l0_system.Green
import com.ivy.design.l0_system.Orange
import com.ivy.design.l0_system.Red
import com.ivy.design.l0_system.UI
import com.ivy.design.l0_system.style
import com.ivy.design.l1_buildingBlocks.ColumnRoot
import com.ivy.design.l1_buildingBlocks.SpacerVer
import com.ivy.legacy.IvyWalletPreview
import com.ivy.navigation.navigation
import com.ivy.sms.ingest.ImportStatus
import com.ivy.ui.R
import com.ivy.wallet.ui.theme.Gradient
import com.ivy.wallet.ui.theme.White
import com.ivy.wallet.ui.theme.components.IvyButton
import com.ivy.wallet.ui.theme.components.IvyToolbar
import com.ivy.wallet.ui.theme.modal.IvyModal
import com.ivy.wallet.ui.theme.modal.ModalTitle
import kotlinx.collections.immutable.ImmutableList
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

@Composable
fun BoxWithConstraintsScope.SmsImportHistoryScreen() {
    val viewModel: SmsImportHistoryViewModel = viewModel()
    val state = viewModel.uiState()
    val nav = navigation()

    Box(modifier = Modifier.fillMaxSize()) {
        SmsImportHistoryUi(
            state = state,
            onBack = { nav.back() },
            onEvent = viewModel::onEvent,
        )

        state.reviewTarget?.let { target ->
            ReviewModal(
                target = target,
                categories = state.categories,
                categoryPickerVisible = state.categoryPickerVisible,
                onDismiss = { viewModel.onEvent(SmsImportHistoryEvent.DismissReview) },
                onShowCategoryPicker = { viewModel.onEvent(SmsImportHistoryEvent.ShowCategoryPicker) },
                onHideCategoryPicker = { viewModel.onEvent(SmsImportHistoryEvent.HideCategoryPicker) },
                onChangeCategory = { viewModel.onEvent(SmsImportHistoryEvent.ChangeCategory(it)) },
                onChangeCategoryAndLearn = {
                    viewModel.onEvent(SmsImportHistoryEvent.ChangeCategoryAndLearn(it))
                },
                onReject = { viewModel.onEvent(SmsImportHistoryEvent.RejectImport) }
            )
        }
    }
}

@Composable
private fun SmsImportHistoryUi(
    state: SmsImportHistoryState,
    onBack: () -> Unit,
    onEvent: (SmsImportHistoryEvent) -> Unit,
) {
    ColumnRoot {
        IvyToolbar(onBack = onBack) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.sms_finance_import_history),
                style = UI.typo.h2.style(fontWeight = FontWeight.Bold)
            )
        }

        val list = when (state.filter) {
            HistoryFilter.PENDING -> state.pendingItems
            HistoryFilter.ALL -> state.historyItems
            HistoryFilter.IMPORTED -> state.historyItems.filter {
                it.status == ImportStatus.IMPORTED || it.status == ImportStatus.RECONCILED
            }
        }

        FilterRow(filter = state.filter, onFilter = { onEvent(SmsImportHistoryEvent.SetFilter(it)) })

        if (list.isEmpty()) {
            EmptyHistory(state.filter)
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 160.dp)
            ) {
                items(items = list) { item ->
                    ImportRecordCard(item = item, onClick = { onEvent(SmsImportHistoryEvent.OpenReview(item)) })
                }
            }
        }
    }
}

@Composable
private fun FilterRow(filter: HistoryFilter, onFilter: (HistoryFilter) -> Unit) {
    LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp, horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(items = HistoryFilter.entries.toList()) { f ->
            val label = when (f) {
                HistoryFilter.PENDING -> stringResource(R.string.sms_finance_filter_pending)
                HistoryFilter.ALL -> stringResource(R.string.sms_finance_filter_all)
                HistoryFilter.IMPORTED -> stringResource(R.string.sms_finance_filter_imported)
            }
            FilterChip(
                text = label,
                selected = f == filter,
                onClick = { onFilter(f) }
            )
        }
    }
}

@Composable
private fun FilterChip(text: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(UI.shapes.rFull)
            .background(if (selected) Green else UI.colors.medium)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Text(
            text = text,
            style = UI.typo.b2.style(
                color = if (selected) White else UI.colors.pureInverse,
                fontWeight = FontWeight.Bold
            )
        )
    }
}

@Composable
private fun ImportRecordCard(item: ImportRecordUi, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(UI.shapes.r4)
            .background(UI.colors.medium)
            .clickable(onClick = onClick)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        StatusDot(item.status)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.importedTransactionTitle.ifBlank { item.provider.displayName() },
                style = UI.typo.b2.style(fontWeight = FontWeight.Bold),
                maxLines = 1
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = buildSubtitle(item),
                style = UI.typo.nB2.style(color = Gray),
                maxLines = 2
            )
            if (item.importedTransactionCategoryName.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = item.importedTransactionCategoryName,
                    style = UI.typo.nC.style(color = Green, fontWeight = FontWeight.Bold)
                )
            }
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = formatAmount(item.amount, item.currency),
                style = UI.typo.b2.style(
                    color = if (item.status == ImportStatus.PENDING_CLASSIFICATION ||
                        item.status == ImportStatus.PENDING_MATCH
                    ) {
                        Orange
                    } else {
                        UI.colors.pureInverse
                    },
                    fontWeight = FontWeight.Bold
                )
            )
            if (item.fee != null && item.fee > 0.0) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "fee ${formatAmount(item.fee, item.currency)}",
                    style = UI.typo.nC.style(color = Gray)
                )
            }
        }
    }
}

@Composable
private fun StatusDot(status: ImportStatus) {
    val color = when (status) {
        ImportStatus.IMPORTED, ImportStatus.RECONCILED -> Green
        ImportStatus.PENDING_CLASSIFICATION, ImportStatus.PENDING_MATCH -> Orange
        ImportStatus.SKIPPED_DUPLICATE, ImportStatus.SKIPPED_UNPARSEABLE -> Gray
    }
    Box(
        modifier = Modifier
            .size(10.dp)
            .clip(CircleShape)
            .background(color)
    )
}

private const val ReferencePreviewLength = 8

private fun buildSubtitle(item: ImportRecordUi): String {
    val parts = mutableListOf<String>()
    parts.add(item.provider.displayName())
    item.transactionReference?.let { parts.add("#${it.take(ReferencePreviewLength)}") }
    parts.add(formatDate(item.smsReceivedAt))
    return parts.joinToString(" · ")
}

private fun formatDate(instant: Instant): String {
    val dt = instant.atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("MMM d, HH:mm"))
    return dt
}

@Composable
private fun EmptyHistory(filter: HistoryFilter) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_vue_messages_msg),
            contentDescription = null,
            tint = Gray,
            modifier = Modifier.size(48.dp)
        )
        SpacerVer(height = 16.dp)
        Text(
            text = if (filter == HistoryFilter.PENDING) {
                stringResource(R.string.sms_finance_no_pending_review)
            } else {
                stringResource(R.string.sms_finance_empty_history)
            },
            style = UI.typo.b2.style(color = Gray, fontWeight = FontWeight.Bold)
        )
    }
}

@Composable
private fun BoxScope.ReviewModal(
    target: ImportRecordUi,
    categories: ImmutableList<Category>,
    categoryPickerVisible: Boolean,
    onDismiss: () -> Unit,
    onShowCategoryPicker: () -> Unit,
    onHideCategoryPicker: () -> Unit,
    onChangeCategory: (UUID) -> Unit,
    onChangeCategoryAndLearn: (UUID) -> Unit,
    onReject: () -> Unit,
) {
    var learnMode by remember { mutableStateOf(false) }
    IvyModal(
        id = target.recordId,
        visible = true,
        dismiss = onDismiss,
        PrimaryAction = {
            IvyButton(
                text = stringResource(R.string.sms_finance_done),
                backgroundGradient = Gradient(Green, Green),
                iconStart = R.drawable.ic_check,
                wrapContentMode = false,
                modifier = Modifier.fillMaxWidth(),
                onClick = onDismiss
            )
        }
    ) {
        ModalTitle(text = stringResource(R.string.sms_finance_review_transaction))

        SpacerVer(height = 16.dp)

        ReviewSummary(target = target)

        SpacerVer(height = 24.dp)

        ReviewCategorySection(
            target = target,
            categoryPickerVisible = categoryPickerVisible,
            categories = categories,
            learnMode = learnMode,
            onShowCategoryPicker = {
                learnMode = false
                onShowCategoryPicker()
            },
            onShowCategoryPickerLearn = {
                learnMode = true
                onShowCategoryPicker()
            },
            onHideCategoryPicker = {
                learnMode = false
                onHideCategoryPicker()
            },
            onChangeCategory = { catId ->
                if (learnMode) {
                    onChangeCategoryAndLearn(catId)
                    learnMode = false
                } else {
                    onChangeCategory(catId)
                }
            }
        )

        SpacerVer(height = 24.dp)

        IvyButton(
            text = stringResource(R.string.sms_finance_reject_import),
            backgroundGradient = Gradient(Red, Red),
            iconStart = R.drawable.ic_delete,
            wrapContentMode = false,
            modifier = Modifier.fillMaxWidth(),
            onClick = onReject
        )
        SpacerVer(height = 32.dp)
    }
}

@Composable
private fun ReviewSummary(target: ImportRecordUi) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(UI.shapes.r4)
            .background(UI.colors.medium)
            .padding(16.dp)
    ) {
        Text(
            text = target.importedTransactionTitle.ifBlank { target.provider.displayName() },
            style = UI.typo.b1.style(fontWeight = FontWeight.Bold)
        )
        SpacerVer(height = 8.dp)
        Text(
            text = formatAmount(target.amount, target.currency),
            style = UI.typo.h2.style(
                color = if (target.status == ImportStatus.PENDING_CLASSIFICATION) {
                    Orange
                } else {
                    UI.colors.pureInverse
                },
                fontWeight = FontWeight.Bold
            )
        )
        if (target.fee != null && target.fee > 0.0) {
            SpacerVer(height = 8.dp)
            Row {
                Text(
                    "Fee: ${formatAmount(target.fee, target.currency)}",
                    style = UI.typo.nB2.style(color = Gray)
                )
                target.vat?.let {
                    Spacer(Modifier.width(12.dp))
                    Text(
                        "VAT: ${formatAmount(it, target.currency)}",
                        style = UI.typo.nB2.style(color = Gray)
                    )
                }
                target.drrf?.let {
                    Spacer(Modifier.width(12.dp))
                    Text(
                        "DRRF: ${formatAmount(it, target.currency)}",
                        style = UI.typo.nB2.style(color = Gray)
                    )
                }
            }
        }
        SpacerVer(height = 8.dp)
        Text(
            text = "Imported from ${target.provider.displayName()} SMS",
            style = UI.typo.nC.style(color = Green)
        )
        target.transactionReference?.let {
            SpacerVer(height = 2.dp)
            Text(
                "#$it",
                style = UI.typo.nC.style(color = Gray)
            )
        }
    }
}

@Composable
private fun ReviewCategorySection(
    target: ImportRecordUi,
    categoryPickerVisible: Boolean,
    categories: ImmutableList<Category>,
    learnMode: Boolean,
    onShowCategoryPicker: () -> Unit,
    onShowCategoryPickerLearn: () -> Unit,
    onHideCategoryPicker: () -> Unit,
    onChangeCategory: (UUID) -> Unit,
) {
    Text(
        text = stringResource(R.string.sms_finance_current_category).uppercase(),
        style = UI.typo.nC.style(color = Gray, fontWeight = FontWeight.Bold)
    )
    SpacerVer(height = 8.dp)
    Text(
        text = target.importedTransactionCategoryName.ifBlank {
            stringResource(R.string.sms_finance_unclassified)
        },
        style = UI.typo.b2.style(
            color = if (target.importedTransactionCategoryName.isBlank()) Orange else UI.colors.pureInverse,
            fontWeight = FontWeight.Bold
        )
    )
    SpacerVer(height = 12.dp)

    if (categoryPickerVisible) {
        IvyButton(
            text = stringResource(R.string.sms_finance_hide_categories),
            backgroundGradient = Gradient(UI.colors.medium, UI.colors.medium),
            iconStart = R.drawable.ic_expand_less,
            textStyle = UI.typo.b2.style(
                color = UI.colors.pureInverse,
                fontWeight = FontWeight.Bold
            ),
            wrapContentMode = false,
            modifier = Modifier.fillMaxWidth(),
            onClick = onHideCategoryPicker
        )
        SpacerVer(height = 12.dp)
        categories.forEach { cat ->
            CategoryRow(
                category = cat,
                onClick = { onChangeCategory(cat.id.value) }
            )
            SpacerVer(height = 8.dp)
        }
    } else {
        IvyButton(
            text = stringResource(R.string.sms_finance_change_category),
            backgroundGradient = Gradient(Orange, Orange),
            iconStart = R.drawable.ic_expand_more,
            wrapContentMode = false,
            modifier = Modifier.fillMaxWidth(),
            onClick = onShowCategoryPicker
        )
        SpacerVer(height = 8.dp)
        IvyButton(
            text = stringResource(R.string.sms_finance_change_and_remember),
            backgroundGradient = Gradient(Green, Green),
            iconStart = R.drawable.ic_vue_security_shield,
            wrapContentMode = false,
            modifier = Modifier.fillMaxWidth(),
            onClick = onShowCategoryPickerLearn
        )
        Text(
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
            text = stringResource(R.string.sms_finance_remember_hint),
            style = UI.typo.nC.style(color = Gray)
        )
    }
}

@Composable
private fun CategoryRow(category: Category, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(UI.shapes.r4)
            .background(UI.colors.medium)
            .clickable(onClick = onClick)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(24.dp)
                .clip(CircleShape)
                .background(Green.copy(alpha = 0.3f))
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = category.name.value,
            style = UI.typo.b2.style(fontWeight = FontWeight.Bold),
            modifier = Modifier.weight(1f)
        )
        Icon(
            painter = painterResource(R.drawable.ic_arrow_right),
            contentDescription = null,
            tint = Gray,
            modifier = Modifier.size(16.dp)
        )
    }
}

@Preview
@Composable
private fun Preview() {
    IvyWalletPreview {
        SmsImportHistoryUi(
            state = SmsImportHistoryState(
                pendingItems = kotlinx.collections.immutable.persistentListOf(),
                historyItems = kotlinx.collections.immutable.persistentListOf(),
                categories = kotlinx.collections.immutable.persistentListOf(),
                reviewTarget = null,
                categoryPickerVisible = false,
                filter = HistoryFilter.PENDING,
            ),
            onBack = {},
            onEvent = {}
        )
    }
}
