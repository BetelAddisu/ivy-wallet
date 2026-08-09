package com.ivy.sms.finance

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ivy.design.l0_system.UI
import com.ivy.design.l0_system.style
import com.ivy.design.l1_buildingBlocks.ColumnRoot
import com.ivy.design.l1_buildingBlocks.SpacerVer
import com.ivy.navigation.navigation
import com.ivy.ui.R
import com.ivy.wallet.ui.theme.components.IvyButton
import com.ivy.wallet.ui.theme.components.IvyToolbar

/**
 * Initial financial-setup wizard. Preserves Ivy's design language (ColumnRoot,
 * IvyToolbar, IvyButton) while walking the user through:
 *
 * Welcome → Permission → Scanning → Review detected accounts → Cash on hand
 *   → Manual accounts → Summary → Done.
 */
@Composable
fun BoxWithConstraintsScope.FinancialSetupScreen() {
    val viewModel: FinancialSetupViewModel = viewModel()
    val state = viewModel.uiState()
    val nav = navigation()

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        viewModel.onEvent(FinancialSetupEvent.PermissionResult)
    }

    FinancialSetupUi(
        state = state,
        onStart = { viewModel.onEvent(FinancialSetupEvent.Start) },
        onRequestPermission = {
            permissionLauncher.launch(arrayOf(Manifest.permission.RECEIVE_SMS))
        },
        onSkipScan = { viewModel.onEvent(FinancialSetupEvent.SkipScan) },
        onToggleAccount = { p, s ->
            viewModel.onEvent(FinancialSetupEvent.ToggleAccountIncluded(p, s))
        },
        onEditBalance = { p, s, b ->
            viewModel.onEvent(FinancialSetupEvent.EditAccountBalance(p, s, b))
        },
        onSetCash = { viewModel.onEvent(FinancialSetupEvent.SetCashOnHand(it)) },
        onContinueToManual = {
            viewModel.onEvent(FinancialSetupEvent.ContinueToManualAccounts)
        },
        onAddManualAccount = { viewModel.onEvent(FinancialSetupEvent.AddManualAccount) },
        onUpdateManualAccount = {
            viewModel.onEvent(FinancialSetupEvent.UpdateManualAccount(it))
        },
        onContinueToSummary = {
            viewModel.onEvent(FinancialSetupEvent.ContinueToSummary)
        },
        onConfirm = {
            viewModel.onEvent(FinancialSetupEvent.ConfirmAndFinish)
            nav.back()
        },
        onBack = { nav.back() },
    )
}

@Suppress("LongParameterList")
@Composable
private fun FinancialSetupUi(
    state: FinancialSetupState,
    onStart: () -> Unit,
    onRequestPermission: () -> Unit,
    onSkipScan: () -> Unit,
    onToggleAccount: (com.ivy.sms.model.FinancialProvider, String) -> Unit,
    onEditBalance: (com.ivy.sms.model.FinancialProvider, String, String) -> Unit,
    onSetCash: (String) -> Unit,
    onContinueToManual: () -> Unit,
    onAddManualAccount: () -> Unit,
    onUpdateManualAccount: (ManualAccountUi) -> Unit,
    onContinueToSummary: () -> Unit,
    onConfirm: () -> Unit,
    onBack: () -> Unit,
) {
    ColumnRoot {
        IvyToolbar(onBack = onBack) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.sms_finance),
                style = UI.typo.h2.style(fontWeight = FontWeight.Bold)
            )
        }
        when (state.stage) {
            SetupStage.WELCOME -> WelcomeStage(onStart)
            SetupStage.PERMISSION -> PermissionStage(onRequestPermission, onSkipScan)
            SetupStage.SCANNING -> ScanningStage(state, onSkipScan)
            SetupStage.REVIEW_ACCOUNTS -> ReviewAccountsStage(
                state,
                onToggleAccount,
                onEditBalance,
                onContinueToManual,
            )
            SetupStage.CASH -> CashStage(state, onSetCash, onContinueToManual)
            SetupStage.MANUAL_ACCOUNTS -> ManualAccountsStage(
                state,
                onAddManualAccount,
                onUpdateManualAccount,
                onContinueToSummary,
            )
            SetupStage.SUMMARY -> SummaryStage(state, onConfirm)
            SetupStage.DONE -> SummaryStage(state, onConfirm)
        }
    }
}

@Composable
private fun WelcomeStage(onStart: () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().padding(24.dp)) {
        Text(
            text = "Set up your financial position",
            style = UI.typo.h2.style(fontWeight = FontWeight.Bold)
        )
        SpacerVer(16.dp)
        Text(
            text = "Ivy Wallet can scan your existing financial SMS to detect your " +
                "CBE, Dashen, Telebirr and M-PESA accounts and balances automatically. " +
                "You will review everything before any transaction is created.",
            style = UI.typo.b2.style()
        )
        SpacerVer(24.dp)
        IvyButton(text = "Start setup", onClick = onStart)
    }
}

@Composable
private fun PermissionStage(
    onRequestPermission: () -> Unit,
    onSkipScan: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(24.dp)) {
        Text(
            text = "Grant SMS permission",
            style = UI.typo.h2.style(fontWeight = FontWeight.Bold)
        )
        SpacerVer(16.dp)
        Text(
            text = "SMS permission is required to scan your existing financial SMS. " +
                "All processing happens on your device. No SMS content is uploaded " +
                "to any server. Only masked account suffixes are stored.",
            style = UI.typo.b2.style()
        )
        SpacerVer(24.dp)
        IvyButton(text = "Grant SMS permission", onClick = onRequestPermission)
        SpacerVer(8.dp)
        IvyButton(text = "Skip scan", onClick = onSkipScan)
    }
}

@Composable
private fun ScanningStage(state: FinancialSetupState, onSkipScan: () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().padding(24.dp)) {
        Text(
            text = "Scanning financial SMS…",
            style = UI.typo.h2.style(fontWeight = FontWeight.Bold)
        )
        SpacerVer(16.dp)
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        SpacerVer(16.dp)
        Text(
            text = "Found ${state.scanProgress} potential accounts. This runs once " +
                "and is safe to interrupt — already-imported transactions are never " +
                "duplicated.",
            style = UI.typo.b2.style()
        )
        SpacerVer(24.dp)
        IvyButton(text = "Continue", onClick = onSkipScan)
    }
}

@Composable
private fun ReviewAccountsStage(
    state: FinancialSetupState,
    onToggleAccount: (com.ivy.sms.model.FinancialProvider, String) -> Unit,
    onEditBalance: (com.ivy.sms.model.FinancialProvider, String, String) -> Unit,
    onContinue: () -> Unit,
) {
    LazyColumn(modifier = Modifier.fillMaxWidth().padding(24.dp)) {
        item {
            Text(
                text = "Detected accounts",
                style = UI.typo.h2.style(fontWeight = FontWeight.Bold)
            )
            SpacerVer(8.dp)
            Text(
                text = "Review the accounts detected from your SMS. You can edit the " +
                    "balance, exclude an account, or continue.",
                style = UI.typo.b2.style()
            )
            SpacerVer(16.dp)
        }
        if (state.detectedAccounts.isEmpty()) {
            item {
                Text(
                    text = "No financial accounts detected. You can add accounts " +
                        "manually in the next steps.",
                    style = UI.typo.b2.style()
                )
            }
        }
        items(state.detectedAccounts) { account ->
            DetectedAccountItem(account, onToggleAccount, onEditBalance)
            SpacerVer(12.dp)
        }
        item {
            SpacerVer(16.dp)
            IvyButton(text = "Continue", onClick = onContinue)
        }
    }
}

@Composable
private fun DetectedAccountItem(
    account: DetectedAccountUi,
    onToggle: (com.ivy.sms.model.FinancialProvider, String) -> Unit,
    onEditBalance: (com.ivy.sms.model.FinancialProvider, String, String) -> Unit,
) {
    var editing by remember { mutableStateOf(false) }
    var balanceText by remember(account.balance) {
        mutableStateOf("%.2f".format(account.balance))
    }
    Column(
        modifier = Modifier.fillMaxWidth().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = account.label, style = UI.typo.b1.style(fontWeight = FontWeight.Bold))
                Text(
                    text = "Balance: ${account.currency} ${"%,.2f".format(account.balance)}",
                    style = UI.typo.b2.style()
                )
            }
            IvyButton(
                text = if (account.included) "Exclude" else "Include",
                onClick = { onToggle(account.provider, account.accountSuffix) }
            )
        }
        if (editing) {
            OutlinedTextField(
                value = balanceText,
                onValueChange = { balanceText = it },
                label = { Text("Balance") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true
            )
            IvyButton(
                text = "Save balance",
                onClick = {
                    onEditBalance(account.provider, account.accountSuffix, balanceText)
                    editing = false
                }
            )
        } else {
            IvyButton(text = "Edit balance", onClick = { editing = true })
        }
    }
}

@Composable
private fun CashStage(
    state: FinancialSetupState,
    onSetCash: (String) -> Unit,
    onContinue: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(24.dp)) {
        Text(
            text = "Cash on hand",
            style = UI.typo.h2.style(fontWeight = FontWeight.Bold)
        )
        SpacerVer(16.dp)
        Text(
            text = "How much physical cash do you currently have? " +
                "Enter ETB 0 if you have no physical cash.",
            style = UI.typo.b2.style()
        )
        SpacerVer(16.dp)
        OutlinedTextField(
            value = state.cashOnHand,
            onValueChange = onSetCash,
            label = { Text("Cash (ETB)") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        SpacerVer(24.dp)
        IvyButton(text = "Continue", onClick = onContinue)
    }
}

@Composable
private fun ManualAccountsStage(
    state: FinancialSetupState,
    onAdd: () -> Unit,
    onUpdate: (ManualAccountUi) -> Unit,
    onContinue: () -> Unit,
) {
    LazyColumn(modifier = Modifier.fillMaxWidth().padding(24.dp)) {
        item {
            Text(
                text = "Other accounts",
                style = UI.typo.h2.style(fontWeight = FontWeight.Bold)
            )
            SpacerVer(8.dp)
            Text(
                text = "Add any accounts that could not be detected from SMS " +
                    "(savings, other banks, mobile wallets, foreign currency).",
                style = UI.typo.b2.style()
            )
            SpacerVer(16.dp)
            IvyButton(text = "+ Add account", onClick = onAdd)
            SpacerVer(16.dp)
        }
        items(state.manualAccounts) { account ->
            ManualAccountItem(account, onUpdate)
            SpacerVer(12.dp)
        }
        item {
            SpacerVer(16.dp)
            IvyButton(text = "Continue to summary", onClick = onContinue)
        }
    }
}

@Composable
private fun ManualAccountItem(
    account: ManualAccountUi,
    onUpdate: (ManualAccountUi) -> Unit,
) {
    var name by remember(account.id) { mutableStateOf(account.name) }
    var balance by remember(account.id) { mutableStateOf(account.balance) }
    var currency by remember(account.id) { mutableStateOf(account.currency) }
    Column(
        modifier = Modifier.fillMaxWidth().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        OutlinedTextField(
            value = name,
            onValueChange = {
                name = it
                onUpdate(account.copy(name = it))
            },
            label = { Text("Account name") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = balance,
                onValueChange = {
                    balance = it
                    onUpdate(account.copy(balance = it))
                },
                label = { Text("Balance") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = currency,
                onValueChange = {
                    currency = it
                    onUpdate(account.copy(currency = it))
                },
                label = { Text("Currency") },
                singleLine = true,
                modifier = Modifier.width(100.dp)
            )
        }
    }
}

@Composable
private fun SummaryStage(state: FinancialSetupState, onConfirm: () -> Unit) {
    LazyColumn(modifier = Modifier.fillMaxWidth().padding(24.dp)) {
        item {
            Text(
                text = "Starting financial position",
                style = UI.typo.h2.style(fontWeight = FontWeight.Bold)
            )
            SpacerVer(16.dp)
            Text(
                text = "Total available",
                style = UI.typo.b1.style(fontWeight = FontWeight.Bold)
            )
            Text(
                text = state.totalAvailable,
                style = UI.typo.h2.style(fontWeight = FontWeight.Bold)
            )
            SpacerVer(24.dp)
            Text(
                text = "Detected accounts (${state.detectedAccounts.size})",
                style = UI.typo.b1.style(fontWeight = FontWeight.Bold)
            )
            SpacerVer(8.dp)
        }
        items(state.detectedAccounts.filter { it.included }) { account ->
            Text(
                text = "${account.label}: ${account.currency} ${"%,.2f".format(account.balance)}",
                style = UI.typo.b2.style()
            )
        }
        item {
            SpacerVer(16.dp)
            Text(
                text = "Cash on hand: ETB ${state.cashOnHand}",
                style = UI.typo.b2.style()
            )
            SpacerVer(8.dp)
            Text(
                text = "Manual accounts: ${state.manualAccounts.size}",
                style = UI.typo.b2.style()
            )
            SpacerVer(24.dp)
            IvyButton(text = "Confirm and start tracking", onClick = onConfirm)
        }
    }
}
