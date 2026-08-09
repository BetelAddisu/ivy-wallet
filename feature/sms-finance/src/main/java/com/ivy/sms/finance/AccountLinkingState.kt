package com.ivy.sms.finance

import com.ivy.data.model.Account
import com.ivy.sms.model.FinancialProvider
import kotlinx.collections.immutable.ImmutableList
import java.util.UUID

data class AccountLinkingState(
    val links: ImmutableList<AccountLinkUi>,
    val ivyAccounts: ImmutableList<Account>,
    val addModalVisible: Boolean,
    val editingLink: AccountLinkUi?,
)

data class AccountLinkUi(
    val id: UUID,
    val provider: FinancialProvider,
    val suffix: String,
    val ivyAccountId: UUID,
    val ivyAccountName: String,
    val label: String?,
)

sealed interface AccountLinkingEvent {
    data object OpenAdd : AccountLinkingEvent
    data class OpenEdit(val link: AccountLinkUi) : AccountLinkingEvent
    data class Delete(val link: AccountLinkUi) : AccountLinkingEvent
    data object DismissModal : AccountLinkingEvent
    data class Save(
        val provider: FinancialProvider,
        val suffix: String,
        val ivyAccountId: UUID,
        val label: String?,
    ) : AccountLinkingEvent
    data object Back : AccountLinkingEvent
}
