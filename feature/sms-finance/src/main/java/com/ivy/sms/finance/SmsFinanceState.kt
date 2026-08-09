package com.ivy.sms.finance

import com.ivy.sms.model.FinancialProvider
import kotlinx.collections.immutable.ImmutableList

/**
 * State for the main Financial SMS settings screen.
 */
data class SmsFinanceState(
    val ingestionEnabled: Boolean,
    val permissionGranted: Boolean,
    val permissionPermanentlyDenied: Boolean,
    val linkedAccountsCount: Int,
    val pendingReviewCount: Int,
    val totalImportsCount: Long,
    val supportedProviders: ImmutableList<ProviderUi>,
    val firstTimeSetup: Boolean,
)

data class ProviderUi(
    val provider: FinancialProvider,
    val displayName: String,
    val accountsConnected: Int,
)

sealed interface SmsFinanceEvent {
    data object RefreshPermission : SmsFinanceEvent
    data object RequestPermission : SmsFinanceEvent
    data object OpenAppSettings : SmsFinanceEvent
    data class SetIngestionEnabled(val enabled: Boolean) : SmsFinanceEvent
    data object OpenAccountLinking : SmsFinanceEvent
    data object OpenReviewQueue : SmsFinanceEvent
    data object OpenImportHistory : SmsFinanceEvent
    data object OpenMerchantRules : SmsFinanceEvent
    data object OpenFinancialSetup : SmsFinanceEvent
    data object RescanSms : SmsFinanceEvent
    data object Back : SmsFinanceEvent
}
