package com.ivy.sms.finance

import com.ivy.sms.model.FinancialProvider
import kotlinx.collections.immutable.ImmutableList

/**
 * State for the initial financial-setup flow.
 *
 * Drives a multi-stage wizard:
 *   WELCOME → PERMISSION → SCANNING → REVIEW_ACCOUNTS → CASH → MANUAL_ACCOUNTS → SUMMARY → DONE
 */
data class FinancialSetupState(
    val stage: SetupStage,
    val permissionGranted: Boolean,
    val scanning: Boolean,
    val scanProgress: Int,
    val detectedAccounts: ImmutableList<DetectedAccountUi>,
    val cashOnHand: String,
    val manualAccounts: ImmutableList<ManualAccountUi>,
    val totalAvailable: String,
    val setupCompleted: Boolean,
)

enum class SetupStage {
    WELCOME,
    PERMISSION,
    SCANNING,
    REVIEW_ACCOUNTS,
    CASH,
    MANUAL_ACCOUNTS,
    SUMMARY,
    DONE
}

@Suppress("DataClassTypedIDs")
data class DetectedAccountUi(
    val provider: FinancialProvider,
    val accountSuffix: String,
    val balance: Double,
    val currency: String,
    val observedAt: java.time.Instant,
    val included: Boolean,
    val linkedIvyAccountId: java.util.UUID?,
    val label: String,
)

@Suppress("DataClassTypedIDs")
data class ManualAccountUi(
    val id: java.util.UUID,
    val name: String,
    val balance: String,
    val currency: String,
)

sealed interface FinancialSetupEvent {
    data object Start : FinancialSetupEvent
    data object RequestPermission : FinancialSetupEvent
    data object PermissionResult : FinancialSetupEvent
    data object SkipScan : FinancialSetupEvent
    data object ScanComplete : FinancialSetupEvent
    data class ToggleAccountIncluded(val provider: FinancialProvider, val suffix: String) : FinancialSetupEvent
    data class EditAccountBalance(
        val provider: FinancialProvider,
        val suffix: String,
        val newBalance: String,
    ) : FinancialSetupEvent
    data class SetCashOnHand(val amount: String) : FinancialSetupEvent
    data object ContinueToManualAccounts : FinancialSetupEvent
    data object AddManualAccount : FinancialSetupEvent
    data class UpdateManualAccount(val account: ManualAccountUi) : FinancialSetupEvent
    data object ContinueToSummary : FinancialSetupEvent
    data object ConfirmAndFinish : FinancialSetupEvent
    data object Back : FinancialSetupEvent
}
