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
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ivy.data.model.Account
import com.ivy.design.l0_system.Gray
import com.ivy.design.l0_system.Green
import com.ivy.design.l0_system.Orange
import com.ivy.design.l0_system.Red
import com.ivy.design.l0_system.UI
import com.ivy.design.l0_system.style
import com.ivy.design.l1_buildingBlocks.ColumnRoot
import com.ivy.design.l1_buildingBlocks.SpacerVer
import com.ivy.legacy.IvyWalletPreview
import com.ivy.legacy.utils.selectEndTextFieldValue
import com.ivy.navigation.navigation
import com.ivy.sms.model.FinancialProvider
import com.ivy.ui.R
import com.ivy.wallet.ui.theme.Gradient
import com.ivy.wallet.ui.theme.components.IvyButton
import com.ivy.wallet.ui.theme.components.IvyTitleTextField
import com.ivy.wallet.ui.theme.components.IvyToolbar
import com.ivy.wallet.ui.theme.modal.IvyModal
import com.ivy.wallet.ui.theme.modal.ModalTitle
import java.util.UUID

@Composable
fun BoxWithConstraintsScope.SmsAccountLinkingScreen() {
    val viewModel: AccountLinkingViewModel = viewModel()
    val state = viewModel.uiState()
    val nav = navigation()

    Box(modifier = Modifier.fillMaxSize()) {
        AccountLinkingUi(
            state = state,
            onBack = { nav.back() },
            onEvent = viewModel::onEvent,
        )

        if (state.addModalVisible) {
            AddLinkModal(
                state = state,
                editing = state.editingLink,
                onDismiss = { viewModel.onEvent(AccountLinkingEvent.DismissModal) },
                onSave = { provider, suffix, accountId, label ->
                    viewModel.onEvent(
                        AccountLinkingEvent.Save(provider, suffix, accountId, label)
                    )
                }
            )
        }
    }
}

@Composable
private fun AccountLinkingUi(
    state: AccountLinkingState,
    onBack: () -> Unit,
    onEvent: (AccountLinkingEvent) -> Unit,
) {
    ColumnRoot {
        IvyToolbar(onBack = onBack) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.sms_finance_accounts_title),
                style = UI.typo.h2.style(fontWeight = FontWeight.Bold)
            )
        }

        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 160.dp)
        ) {
            item {
                SpacerVer(height = 16.dp)
                Text(
                    modifier = Modifier.padding(horizontal = 24.dp),
                    text = stringResource(R.string.sms_finance_automatic_tracking_desc),
                    style = UI.typo.nB2.style(color = Gray)
                )
                SpacerVer(height = 16.dp)
            }

            if (state.links.isEmpty()) {
                item {
                    EmptyState()
                }
            } else {
                items(items = state.links) { link ->
                    LinkRow(link = link, onEdit = { onEvent(AccountLinkingEvent.OpenEdit(link)) }) {
                        onEvent(AccountLinkingEvent.Delete(link))
                    }
                }
            }

            item {
                SpacerVer(height = 24.dp)
                IvyButton(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    text = stringResource(R.string.sms_finance_add_account),
                    backgroundGradient = Gradient(Green, Green),
                    iconStart = R.drawable.ic_vue_money_card_send,
                    wrapContentMode = false,
                    onClick = { onEvent(AccountLinkingEvent.OpenAdd) }
                )
            }
        }
    }
}

@Composable
private fun LinkRow(
    link: AccountLinkUi,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(UI.shapes.r4)
            .background(UI.colors.medium)
            .clickable(onClick = onEdit)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(Green.copy(alpha = 0.15f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_vue_money_wallet),
                contentDescription = null,
                tint = Green,
                modifier = Modifier.size(20.dp)
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = link.provider.displayName() + " · ****" + link.suffix,
                style = UI.typo.b2.style(fontWeight = FontWeight.Bold)
            )
            SpacerVer(height = 2.dp)
            Text(
                text = link.ivyAccountName + (link.label?.let { " · $it" } ?: ""),
                style = UI.typo.nB2.style(color = Gray)
            )
        }
        Icon(
            painter = painterResource(R.drawable.ic_edit),
            contentDescription = null,
            tint = Gray,
            modifier = Modifier
                .size(20.dp)
                .clickable(onClick = onEdit)
        )
        Spacer(Modifier.width(16.dp))
        Icon(
            painter = painterResource(R.drawable.ic_delete),
            contentDescription = null,
            tint = Red,
            modifier = Modifier
                .size(20.dp)
                .clickable(onClick = onDelete)
        )
    }
}

@Composable
private fun EmptyState() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 24.dp),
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
            text = stringResource(R.string.sms_finance_no_accounts_connected),
            style = UI.typo.b2.style(color = Gray, fontWeight = FontWeight.Bold)
        )
    }
}

@Composable
private fun BoxScope.AddLinkModal(
    state: AccountLinkingState,
    editing: AccountLinkUi?,
    onDismiss: () -> Unit,
    onSave: (FinancialProvider, String, UUID, String?) -> Unit,
) {
    var selectedProvider by remember { mutableStateOf(editing?.provider ?: FinancialProvider.CBE) }
    var suffix by remember {
        mutableStateOf(editing?.let { "****" + it.suffix } ?: "")
    }
    var selectedAccountId by remember {
        mutableStateOf(editing?.ivyAccountId ?: state.ivyAccounts.firstOrNull()?.id?.value)
    }
    var label by remember { mutableStateOf(editing?.label ?: "") }

    IvyModal(
        id = UUID.randomUUID(),
        visible = true,
        dismiss = onDismiss,
        PrimaryAction = {
            IvyButton(
                text = stringResource(R.string.sms_finance_save),
                backgroundGradient = Gradient(Green, Green),
                iconStart = R.drawable.ic_check,
                wrapContentMode = false,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    onSave(selectedProvider, suffix, selectedAccountId ?: return@IvyButton, label)
                }
            )
        }
    ) {
        ModalTitle(text = stringResource(R.string.sms_finance_add_account))

        SpacerVer(height = 16.dp)

        // Provider picker
        Text(
            text = stringResource(R.string.sms_finance_provider).uppercase(),
            style = UI.typo.nC.style(color = Gray, fontWeight = FontWeight.Bold)
        )
        SpacerVer(height = 8.dp)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(items = FinancialProvider.entries.toList()) { provider ->
                ProviderChip(
                    text = provider.displayName(),
                    selected = provider == selectedProvider,
                    onClick = { selectedProvider = provider }
                )
            }
        }

        SpacerVer(height = 24.dp)

        // Suffix input
        val suffixHint = if (selectedProvider == FinancialProvider.TELEBIRR ||
            selectedProvider == FinancialProvider.MPESA
        ) {
            stringResource(R.string.sms_finance_phone_suffix)
        } else {
            stringResource(R.string.sms_finance_account_suffix)
        }
        Text(
            text = suffixHint.uppercase(),
            style = UI.typo.nC.style(color = Gray, fontWeight = FontWeight.Bold)
        )
        SpacerVer(height = 8.dp)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(UI.shapes.r4)
                .background(UI.colors.medium)
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            IvyTitleTextField(
                value = selectEndTextFieldValue(suffix),
                hint = "****1234",
                textColor = UI.colors.pureInverse,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                onValueChanged = { suffix = it.text }
            )
        }
        SpacerVer(height = 8.dp)
        Text(
            text = "Only the last 4 digits are stored.",
            style = UI.typo.nC.style(color = Gray)
        )

        SpacerVer(height = 24.dp)

        // Ivy account picker
        Text(
            text = stringResource(R.string.sms_finance_select_ivy_account).uppercase(),
            style = UI.typo.nC.style(color = Gray, fontWeight = FontWeight.Bold)
        )
        SpacerVer(height = 8.dp)
        if (state.ivyAccounts.isEmpty()) {
            Text(
                text = stringResource(R.string.sms_finance_no_ivy_accounts),
                style = UI.typo.b2.style(color = Orange)
            )
        } else {
            state.ivyAccounts.forEach { account ->
                AccountPickerRow(
                    account = account,
                    selected = account.id.value == selectedAccountId,
                    onClick = { selectedAccountId = account.id.value }
                )
            }
        }

        SpacerVer(height = 24.dp)

        // Label
        Text(
            text = stringResource(R.string.sms_finance_label).uppercase(),
            style = UI.typo.nC.style(color = Gray, fontWeight = FontWeight.Bold)
        )
        SpacerVer(height = 8.dp)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(UI.shapes.r4)
                .background(UI.colors.medium)
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            IvyTitleTextField(
                value = selectEndTextFieldValue(label),
                hint = "CBE Main",
                textColor = UI.colors.pureInverse,
                onValueChanged = { label = it.text }
            )
        }

        SpacerVer(height = 32.dp)
    }
}

@Composable
private fun ProviderChip(text: String, selected: Boolean, onClick: () -> Unit) {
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
                color = if (selected) com.ivy.wallet.ui.theme.White else UI.colors.pureInverse,
                fontWeight = FontWeight.Bold
            )
        )
    }
}

@Composable
private fun AccountPickerRow(account: Account, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(UI.shapes.r4)
            .background(if (selected) Green.copy(alpha = 0.12f) else UI.colors.medium)
            .clickable(onClick = onClick)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(Green.copy(alpha = 0.2f))
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = account.name.value,
            style = UI.typo.b2.style(fontWeight = FontWeight.Bold),
            modifier = Modifier.weight(1f)
        )
        if (selected) {
            Icon(
                painter = painterResource(R.drawable.ic_check),
                contentDescription = null,
                tint = Green,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Preview
@Composable
private fun Preview() {
    IvyWalletPreview {
        AccountLinkingUi(
            state = AccountLinkingState(
                links = kotlinx.collections.immutable.persistentListOf(),
                ivyAccounts = kotlinx.collections.immutable.persistentListOf(),
                addModalVisible = false,
                editingLink = null,
            ),
            onBack = {},
            onEvent = {}
        )
    }
}
