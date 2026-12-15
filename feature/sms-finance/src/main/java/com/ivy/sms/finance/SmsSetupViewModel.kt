package com.ivy.sms.finance

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ivy.sms.SmsImporter
import com.ivy.sms.SmsInbox
import com.ivy.sms.SmsSettings
import com.ivy.sms.model.FinancialProvider
import com.ivy.sms.receive.SmsWeeklyWorker
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.time.Duration
import java.time.Instant
import javax.inject.Inject

enum class SetupStep { INTRO, SCANNING, ACCOUNTS, CASH, NET_WORTH, SAVING, DONE }

data class FoundAccount(
    val provider: FinancialProvider,
    val messages: Int,
    val balanceText: String,
    val included: Boolean,
) {
    val balance: Double? get() = balanceText.toAmountOrNull()
}

/** What the setup screen shows and can do; [SmsSetupViewModel] in the app, a fake in screenshots. */
@Stable
interface SmsSetupState {
    val step: SetupStep
    val accounts: List<FoundAccount>
    val cashText: String
    val netWorth: Double
    fun skipSms()
    fun toggle(provider: FinancialProvider)
    fun setBalance(provider: FinancialProvider, text: String)
    fun setCash(text: String)
    fun next()
    fun finish()
}

/**
 * First-run setup: read bank SMS → show detected accounts with their latest
 * balance → ask for cash → show net worth → save those balances.
 *
 * Past SMS are only used to find the accounts and their current balance; they
 * are not imported as transactions (without the full history they'd add up
 * wrong and flood the user with "What was this?" questions). Tracking starts
 * with the next bank SMS.
 */
@HiltViewModel
class SmsSetupViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val importer: SmsImporter,
    private val inbox: SmsInbox,
    private val settings: SmsSettings,
) : ViewModel(), SmsSetupState {

    override var step by mutableStateOf(SetupStep.INTRO)
        private set
    override var accounts by mutableStateOf<List<FoundAccount>>(emptyList())
        private set
    override var cashText by mutableStateOf("")
        private set

    override val netWorth: Double
        get() = accounts.filter { it.included }.sumOf { it.balance ?: 0.0 } + (cashText.toAmountOrNull() ?: 0.0)

    fun onPermissionResult() {
        if (hasPermission(Manifest.permission.READ_SMS)) scan() else step = SetupStep.CASH
    }

    override fun skipSms() {
        step = SetupStep.CASH
    }

    override fun toggle(provider: FinancialProvider) {
        update(provider) { it.copy(included = !it.included) }
    }

    override fun setBalance(provider: FinancialProvider, text: String) {
        update(provider) { it.copy(balanceText = text) }
    }

    override fun setCash(text: String) {
        cashText = text
    }

    override fun next() {
        step = when (step) {
            SetupStep.ACCOUNTS -> SetupStep.CASH
            SetupStep.CASH -> SetupStep.NET_WORTH
            else -> step
        }
    }

    fun back(): Boolean {
        step = when (step) {
            SetupStep.CASH -> if (accounts.isEmpty()) SetupStep.INTRO else SetupStep.ACCOUNTS
            SetupStep.NET_WORTH -> SetupStep.CASH
            SetupStep.ACCOUNTS -> SetupStep.INTRO
            else -> return false
        }
        return true
    }

    private fun scan() {
        step = SetupStep.SCANNING
        viewModelScope.launch {
            val found = withContext(Dispatchers.IO) {
                val messages = inbox.read(since = Instant.now().minus(SCAN_WINDOW))
                val parsed = messages.mapNotNull { importer.parse(it) }
                parsed.groupBy { it.provider }.map { (provider, list) ->
                    val balance = SmsImporter.currentBalanceOf(list)
                    FoundAccount(
                        provider = provider,
                        messages = list.size,
                        balanceText = balance?.toPlainString().orEmpty(),
                        included = true,
                    )
                }.sortedByDescending { it.messages }
            }
            accounts = found
            step = if (found.isEmpty()) SetupStep.CASH else SetupStep.ACCOUNTS
        }
    }

    override fun finish() {
        step = SetupStep.SAVING
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { save() } }
                .onFailure { Timber.e(it, "SMS setup failed") }
            step = SetupStep.DONE
        }
    }

    private suspend fun save() {
        importer.ensureCategories()
        val ignored = accounts.filterNot { it.included }.map { it.provider }.toSet()
        settings.ignoredProviders = ignored

        val now = Instant.now()
        accounts.filter { it.included }.forEach { found ->
            val account = importer.accountFor(found.provider)
            found.balance?.let { importer.setBalance(account, it, now, "Opening balance") }
        }
        cashText.toAmountOrNull()?.let { cash ->
            importer.setBalance(importer.cashAccount(), cash, now, "Cash on hand")
        }
        settings.enabled = hasPermission(Manifest.permission.RECEIVE_SMS)
        if (settings.enabled) SmsWeeklyWorker.schedule(context)
    }

    private fun update(provider: FinancialProvider, f: (FoundAccount) -> FoundAccount) {
        accounts = accounts.map { if (it.provider == provider) f(it) else it }
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private companion object {
        val SCAN_WINDOW: Duration = Duration.ofDays(180)
    }
}

internal fun String.toAmountOrNull(): Double? = replace(",", "").trim().toDoubleOrNull()
