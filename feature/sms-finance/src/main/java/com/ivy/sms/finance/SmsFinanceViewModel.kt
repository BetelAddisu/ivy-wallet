package com.ivy.sms.finance

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewModelScope
import com.ivy.base.threading.DispatchersProvider
import com.ivy.data.db.sms.AccountExternalIdentifierDao
import com.ivy.data.db.sms.SmsImportRecordDao
import com.ivy.sms.ingest.ImportStatus
import com.ivy.sms.model.FinancialProvider
import com.ivy.sms.receive.SmsIngestionEnabledProvider
import com.ivy.ui.ComposeViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@Stable
@HiltViewModel
class SmsFinanceViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val enabledProvider: SmsIngestionEnabledProvider,
    private val identifierDao: AccountExternalIdentifierDao,
    private val importRecordDao: SmsImportRecordDao,
    private val scanner: com.ivy.sms.history.HistoricalSmsScanner,
    private val dispatchers: DispatchersProvider,
) : ComposeViewModel<SmsFinanceState, SmsFinanceEvent>() {

    private var ingestionEnabled by mutableStateOf(false)
    private var permissionGranted by mutableStateOf(false)
    private var permissionPermanentlyDenied by mutableStateOf(false)
    private var linkedAccountsCount by mutableIntStateOf(0)
    private var pendingReviewCount by mutableIntStateOf(0)
    private var totalImportsCount by mutableLongStateOf(0L)
    private var providerAccountCounts by mutableStateOf<Map<FinancialProvider, Int>>(emptyMap())

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            withContext(dispatchers.io) {
                ingestionEnabled = enabledProvider.isEnabledAsync()
                permissionGranted = hasSmsPermission()
                val links = identifierDao.findAll()
                linkedAccountsCount = links.size
                providerAccountCounts = links.groupBy {
                    runCatching { FinancialProvider.valueOf(it.provider) }.getOrDefault(FinancialProvider.CBE)
                }
                    .mapValues { it.value.size }
                val all = importRecordDao.findAll()
                totalImportsCount = all.size.toLong()
                pendingReviewCount = all.count {
                    it.status == ImportStatus.PENDING_CLASSIFICATION.name ||
                        it.status == ImportStatus.PENDING_MATCH.name
                }
            }
        }
    }

    @Composable
    override fun uiState(): SmsFinanceState {
        LaunchedEffect(Unit) { refresh() }
        return SmsFinanceState(
            ingestionEnabled = ingestionEnabled,
            permissionGranted = permissionGranted,
            permissionPermanentlyDenied = permissionPermanentlyDenied,
            linkedAccountsCount = linkedAccountsCount,
            pendingReviewCount = pendingReviewCount,
            totalImportsCount = totalImportsCount,
            supportedProviders = providerList(),
            firstTimeSetup = linkedAccountsCount == 0 && totalImportsCount == 0L,
        )
    }

    private fun providerList(): ImmutableList<ProviderUi> = FinancialProvider.entries.map { p ->
        ProviderUi(
            provider = p,
            displayName = p.displayName(),
            accountsConnected = providerAccountCounts[p] ?: 0,
        )
    }.toImmutableList()

    override fun onEvent(event: SmsFinanceEvent) {
        when (event) {
            SmsFinanceEvent.RefreshPermission -> refresh()
            is SmsFinanceEvent.SetIngestionEnabled -> viewModelScope.launch {
                withContext(dispatchers.io) { enabledProvider.setEnabled(event.enabled) }
                ingestionEnabled = event.enabled
            }
            SmsFinanceEvent.RequestPermission,
            SmsFinanceEvent.OpenAppSettings,
            SmsFinanceEvent.OpenAccountLinking,
            SmsFinanceEvent.OpenReviewQueue,
            SmsFinanceEvent.OpenImportHistory,
            SmsFinanceEvent.OpenMerchantRules,
            SmsFinanceEvent.OpenFinancialSetup,
            SmsFinanceEvent.Back -> {
                // Navigation is handled in the composable.
            }
            SmsFinanceEvent.RescanSms -> viewModelScope.launch {
                // Idempotent re-scan of the inbox; duplicates are prevented by
                // the existing dedup key. Runs on IO.
                withContext(dispatchers.io) {
                    runCatching { scanner.scanInbox() }
                    refresh()
                }
            }
        }
    }

    /** Called by the screen after a permission request completes. */
    fun onPermissionResult(granted: Boolean, permanentlyDenied: Boolean) {
        permissionGranted = granted
        permissionPermanentlyDenied = permanentlyDenied
        if (granted) refresh()
    }

    private fun hasSmsPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECEIVE_SMS) ==
            PackageManager.PERMISSION_GRANTED
}

/** Human-readable provider name for UI. */
fun FinancialProvider.displayName(): String = when (this) {
    FinancialProvider.CBE -> "CBE"
    FinancialProvider.DASHEN -> "Dashen Bank"
    FinancialProvider.TELEBIRR -> "Telebirr"
    FinancialProvider.MPESA -> "M-PESA"
}
