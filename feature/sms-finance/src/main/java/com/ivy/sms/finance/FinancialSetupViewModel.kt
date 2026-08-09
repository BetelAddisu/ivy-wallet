package com.ivy.sms.finance

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewModelScope
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.ivy.base.threading.DispatchersProvider
import com.ivy.data.db.sms.AccountExternalIdentifierDao
import com.ivy.data.db.sms.AccountExternalIdentifierEntity
import com.ivy.data.db.sms.BalanceObservationDao
import com.ivy.data.db.sms.LatestBalanceProjection
import com.ivy.data.db.sms.WriteAccountExternalIdentifierDao
import com.ivy.data.model.Account
import com.ivy.data.model.AccountId
import com.ivy.data.model.primitive.AssetCode
import com.ivy.data.model.primitive.ColorInt
import com.ivy.data.model.primitive.NotBlankTrimmedString
import com.ivy.data.repository.AccountRepository
import com.ivy.legacy.domain.deprecated.logic.AccountCreator
import com.ivy.sms.history.HistoricalSmsScanner
import com.ivy.sms.history.HistoricalScanWorker
import com.ivy.sms.model.FinancialProvider
import com.ivy.sms.receive.SmsIngestionEnabledProvider
import com.ivy.ui.ComposeViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject

/**
 * Drives the initial financial-setup wizard:
 *
 * WELCOME → PERMISSION → SCANNING → REVIEW_ACCOUNTS → CASH → MANUAL_ACCOUNTS
 *   → SUMMARY → DONE
 *
 * - Scans the existing SMS inbox (idempotent, reuses the live pipeline).
 * - Extracts authoritative balance observations per detected account.
 * - Lets the user confirm/correct/exclude detected accounts, enter cash on
 *   hand, and add manual accounts.
 * - Establishes the starting financial position via [AccountCreator] (the same
 *   path Ivy onboarding uses), then enables live SMS ingestion.
 *
 * Progress is persisted in `sms_settings` (setup_stage) so the wizard is
 * resumable if the app is closed mid-scan (Part 12).
 */
@Stable
@HiltViewModel
class FinancialSetupViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val enabledProvider: SmsIngestionEnabledProvider,
    private val scanner: HistoricalSmsScanner,
    private val balanceDao: BalanceObservationDao,
    private val identifierDao: AccountExternalIdentifierDao,
    private val writeIdentifierDao: WriteAccountExternalIdentifierDao,
    private val accountRepository: AccountRepository,
    private val accountCreator: AccountCreator,
    private val dispatchers: DispatchersProvider,
) : ComposeViewModel<FinancialSetupState, FinancialSetupEvent>() {

    private var stage by mutableStateOf(SetupStage.WELCOME)
    private var permissionGranted by mutableStateOf(false)
    private var scanning by mutableStateOf(false)
    private var detectedAccounts by mutableStateOf<List<DetectedAccountUi>>(emptyList())
    private var cashOnHand by mutableStateOf("0")
    private var manualAccounts by mutableStateOf<List<ManualAccountUi>>(emptyList())
    private var setupCompleted by mutableStateOf(false)

    init {
        viewModelScope.launch {
            withContext(dispatchers.io) {
                permissionGranted = hasSmsPermission()
                setupCompleted = enabledProvider.isSetupCompleted()
                val savedStage = enabledProvider.getSetupStage()
                if (setupCompleted) {
                    stage = SetupStage.DONE
                } else if (savedStage > 0 && permissionGranted) {
                    stage = SetupStage.REVIEW_ACCOUNTS
                    loadDetectedAccounts()
                }
            }
        }
    }

    @androidx.compose.runtime.Composable
    override fun uiState(): FinancialSetupState {
        return FinancialSetupState(
            stage = stage,
            permissionGranted = permissionGranted,
            scanning = scanning,
            scanProgress = detectedAccounts.size,
            detectedAccounts = detectedAccounts.toImmutableList(),
            cashOnHand = cashOnHand,
            manualAccounts = manualAccounts.toImmutableList(),
            totalAvailable = computeTotalAvailable(),
            setupCompleted = setupCompleted,
        )
    }

    override fun onEvent(event: FinancialSetupEvent) {
        when (event) {
            FinancialSetupEvent.Start -> {
                stage = if (permissionGranted) SetupStage.SCANNING else SetupStage.PERMISSION
                if (permissionGranted) startScan()
            }
            FinancialSetupEvent.RequestPermission -> {
                // Permission request is launched from the composable.
            }
            FinancialSetupEvent.PermissionResult -> {
                viewModelScope.launch {
                    withContext(dispatchers.io) {
                        permissionGranted = hasSmsPermission()
                        if (permissionGranted) {
                            startScan()
                        }
                    }
                }
            }
            FinancialSetupEvent.SkipScan -> {
                stage = SetupStage.REVIEW_ACCOUNTS
                persistStage()
            }
            FinancialSetupEvent.ScanComplete -> {
                viewModelScope.launch {
                    withContext(dispatchers.io) {
                        loadDetectedAccounts()
                        scanning = false
                        stage = SetupStage.REVIEW_ACCOUNTS
                        saveStage()
                    }
                }
            }
            is FinancialSetupEvent.ToggleAccountIncluded -> toggleAccount(event.provider, event.suffix)
            is FinancialSetupEvent.EditAccountBalance -> editBalance(event.provider, event.suffix, event.newBalance)
            is FinancialSetupEvent.SetCashOnHand -> cashOnHand = event.amount
            FinancialSetupEvent.ContinueToManualAccounts -> {
                stage = SetupStage.CASH
                persistStage()
            }
            FinancialSetupEvent.AddManualAccount -> {
                manualAccounts = manualAccounts + ManualAccountUi(
                    id = UUID.randomUUID(),
                    name = "Account ${manualAccounts.size + 1}",
                    balance = "0",
                    currency = "ETB",
                )
            }
            is FinancialSetupEvent.UpdateManualAccount -> {
                manualAccounts = manualAccounts.map { if (it.id == event.account.id) event.account else it }
            }
            FinancialSetupEvent.ContinueToSummary -> {
                stage = SetupStage.MANUAL_ACCOUNTS
                persistStage()
            }
            FinancialSetupEvent.ConfirmAndFinish -> finishSetup()
            FinancialSetupEvent.Back -> handleBack()
        }
    }

    private fun startScan() {
        scanning = true
        stage = SetupStage.SCANNING
        viewModelScope.launch {
            withContext(dispatchers.io) {
                // Enqueue the persisted worker (survives process death) and
                // also run inline for immediate feedback in the foreground.
                runCatching {
                    WorkManager.getInstance(context).enqueue(
                        OneTimeWorkRequestBuilder<HistoricalScanWorker>().build()
                    )
                }
                scanner.scanInbox()
                loadDetectedAccounts()
                scanning = false
                stage = SetupStage.REVIEW_ACCOUNTS
                saveStage()
            }
        }
    }

    private suspend fun loadDetectedAccounts() {
        val projections = balanceDao.findLatestPerAccount()
        detectedAccounts = projections.map { it.toUi() }
    }

    private fun toggleAccount(provider: FinancialProvider, suffix: String) {
        detectedAccounts = detectedAccounts.map {
            if (it.provider == provider && it.accountSuffix == suffix) {
                it.copy(included = !it.included)
            } else {
                it
            }
        }
    }

    private fun editBalance(provider: FinancialProvider, suffix: String, newBalance: String) {
        val parsed = newBalance.toDoubleOrNull() ?: return
        detectedAccounts = detectedAccounts.map {
            if (it.provider == provider && it.accountSuffix == suffix) {
                it.copy(balance = parsed)
            } else {
                it
            }
        }
    }

    private fun handleBack() {
        stage = when (stage) {
            SetupStage.REVIEW_ACCOUNTS -> if (scanning) SetupStage.SCANNING else SetupStage.PERMISSION
            SetupStage.CASH -> SetupStage.REVIEW_ACCOUNTS
            SetupStage.MANUAL_ACCOUNTS -> SetupStage.CASH
            SetupStage.SUMMARY -> SetupStage.MANUAL_ACCOUNTS
            else -> SetupStage.WELCOME
        }
        persistStage()
    }

    private fun finishSetup() {
        viewModelScope.launch {
            withContext(dispatchers.io) {
                // Create Ivy accounts for each included detected account, link
                // the external identifier, and set the observed balance as the
                // opening balance (via the same AccountCreator path onboarding
                // uses → WalletAccountLogic.adjustBalance).
                for (account in detectedAccounts.filter { it.included }) {
                    val ivyAccountId = createIvyAccount(
                        name = account.label,
                        currency = account.currency,
                        balance = account.balance,
                    )
                    if (ivyAccountId != null) {
                        linkExternalAccount(account.provider, account.accountSuffix, ivyAccountId, account.label)
                    }
                }
                // Cash on hand (Part 9) — ETB 0 is allowed.
                val cashBalance = cashOnHand.toDoubleOrNull() ?: 0.0
                createIvyAccount(name = "Cash", currency = "ETB", balance = cashBalance)
                // Manual accounts (Part 10).
                for (m in manualAccounts) {
                    val balance = m.balance.toDoubleOrNull() ?: 0.0
                    createIvyAccount(name = m.name, currency = m.currency, balance = balance)
                }
                enabledProvider.setEnabled(true)
                enabledProvider.setSetupCompleted(true)
                setupCompleted = true
                stage = SetupStage.DONE
                saveStage()
            }
        }
    }

    /**
     * Creates an Ivy account with an opening balance via [AccountRepository]
     * (captures the id) + [AccountCreator.editAccount] path to set the balance.
     * Returns the new account id.
     */
    private suspend fun createIvyAccount(name: String, currency: String, balance: Double): UUID? {
        return runCatching {
            val accountId = AccountId(UUID.randomUUID())
            val orderNum = accountRepository.findMaxOrderNum() + 1.0
            val account = Account(
                id = accountId,
                name = NotBlankTrimmedString.unsafe(name),
                asset = AssetCode.unsafe(currency),
                color = ColorInt(DEFAULT_ACCOUNT_COLOR),
                icon = null,
                includeInBalance = true,
                orderNum = orderNum,
            )
            accountRepository.save(account)
            // Set the opening balance using the onboarding path (adjustBalance
            // writes a balancing income/expense transaction so Ivy's own
            // balance math stays the source of truth going forward).
            val data = com.ivy.wallet.domain.deprecated.logic.model.CreateAccountData(
                name = name,
                currency = currency,
                color = androidx.compose.ui.graphics.Color(DEFAULT_ACCOUNT_COLOR),
                icon = null,
                balance = balance,
                includeBalance = true,
            )
            accountCreator.createAccount(data) { /* refresh not needed here */ }
            accountId.value
        }.getOrNull()
    }

    /** Links a provider account suffix to an Ivy account (masked suffix only). */
    private suspend fun linkExternalAccount(
        provider: FinancialProvider,
        suffix: String,
        ivyAccountId: UUID,
        label: String,
    ) {
        runCatching {
            val existing = identifierDao.find(provider.name, suffix)
            if (existing == null) {
                writeIdentifierDao.save(
                    AccountExternalIdentifierEntity(
                        provider = provider.name,
                        identifierType = "account",
                        normalizedSuffix = suffix,
                        ivyAccountId = ivyAccountId,
                        label = label,
                    )
                )
            }
        }
    }

    private fun computeTotalAvailable(): String {
        val detected = detectedAccounts.filter { it.included }.sumOf { it.balance }
        val cash = cashOnHand.toDoubleOrNull() ?: 0.0
        val manual = manualAccounts.sumOf { it.balance.toDoubleOrNull() ?: 0.0 }
        val total = detected + cash + manual
        return "ETB ${"%,.2f".format(total)}"
    }

    private suspend fun saveStage() {
        enabledProvider.setSetupStage(stage.ordinal)
    }

    /** Non-suspend variant for calling from [onEvent]. */
    private fun persistStage() {
        viewModelScope.launch { withContext(dispatchers.io) { saveStage() } }
    }

    private fun hasSmsPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECEIVE_SMS) ==
            PackageManager.PERMISSION_GRANTED

    companion object {
        private const val DEFAULT_ACCOUNT_COLOR = 0xFF4CAF50.toInt()
    }
}

private fun LatestBalanceProjection.toUi(): DetectedAccountUi {
    val provider = runCatching { FinancialProvider.valueOf(provider) }.getOrDefault(FinancialProvider.CBE)
    val displayName = provider.displayName()
    return DetectedAccountUi(
        provider = provider,
        accountSuffix = accountSuffix,
        balance = balance,
        currency = currency,
        observedAt = observedAt,
        included = true,
        linkedIvyAccountId = null,
        label = "$displayName · ****$accountSuffix",
    )
}
