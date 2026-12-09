package com.ivy.sms.finance

import android.Manifest
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ivy.design.l0_system.UI
import com.ivy.design.l0_system.style
import com.ivy.design.l1_buildingBlocks.ColumnRoot
import com.ivy.navigation.CategorizeScreen
import com.ivy.navigation.navigation
import com.ivy.wallet.ui.theme.components.IvyBorderButton
import com.ivy.wallet.ui.theme.components.IvyButton
import com.ivy.wallet.ui.theme.components.IvyToolbar
import java.util.Locale

@Composable
fun BoxWithConstraintsScope.SmsSetupScreen(modifier: Modifier = Modifier) {
    val vm: SmsSetupViewModel = viewModel()
    val nav = navigation()
    val permissions = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { vm.onPermissionResult() }

    BackHandler(enabled = vm.step != SetupStep.SAVING) {
        if (!vm.back()) nav.back()
    }

    SmsSetupContent(
        state = vm,
        onBack = { if (!vm.back()) nav.back() },
        onAllow = { permissions.launch(smsPermissions()) },
        onCategorize = {
            nav.back()
            nav.navigateTo(CategorizeScreen)
        },
        onFinish = { nav.back() },
        modifier = modifier,
    )
}

/** Stateless: also rendered by the screenshot tests. */
@Composable
fun SmsSetupContent(
    state: SmsSetupState,
    onBack: () -> Unit,
    onAllow: () -> Unit,
    onCategorize: () -> Unit,
    onFinish: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ColumnRoot(modifier) {
        IvyToolbar(onBack = onBack) {
            Spacer(Modifier.width(8.dp))
            Text(text = "Set up from SMS", style = UI.typo.h2.style(fontWeight = FontWeight.Bold))
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
        ) {
            when (state.step) {
                SetupStep.INTRO -> Intro(onAllow = onAllow, onSkip = state::skipSms)
                SetupStep.SCANNING -> Loading("Reading your bank SMS…")
                SetupStep.ACCOUNTS -> Accounts(state)
                SetupStep.CASH -> Cash(state)
                SetupStep.NET_WORTH -> NetWorth(state)
                SetupStep.SAVING -> Loading("Importing your transactions…")
                SetupStep.DONE -> Done(state = state, onCategorize = onCategorize, onFinish = onFinish)
            }
        }
    }
}

private fun smsPermissions(): Array<String> = buildList {
    add(Manifest.permission.READ_SMS)
    add(Manifest.permission.RECEIVE_SMS)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
}.toTypedArray()

@Composable
private fun Intro(onAllow: () -> Unit, onSkip: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier) {
        Title("Let Ivy read your bank SMS")
        Body(
            "Ivy finds your CBE, Dashen, telebirr and M-PESA messages, creates your accounts " +
                "with their current balance and records every new transaction automatically.\n\n" +
                "Everything stays on your phone. Nothing is uploaded."
        )
        Spacer(Modifier.height(32.dp))
        PrimaryButton("Read my SMS", onAllow)
        Spacer(Modifier.height(12.dp))
        SecondaryButton("Skip, I'll add things manually", onSkip)
    }
}

@Composable
private fun Accounts(state: SmsSetupState, modifier: Modifier = Modifier) {
    Column(modifier) {
        Title("We found ${state.accounts.size} account${if (state.accounts.size == 1) "" else "s"}")
        Body("Check the balances. Fix any that look wrong, or untick accounts you don't want.")
        Spacer(Modifier.height(16.dp))
        state.accounts.forEach { account ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 6.dp)
                    .background(UI.colors.medium, UI.shapes.r4)
                    .clickable { state.toggle(account.provider) }
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = account.included, onCheckedChange = { state.toggle(account.provider) })
                Column(Modifier.weight(1f)) {
                    Text(account.provider.displayName, style = UI.typo.b1.style(fontWeight = FontWeight.Bold))
                    Text("${account.messages} SMS", style = UI.typo.c.style(color = UI.colors.gray))
                }
                OutlinedTextField(
                    modifier = Modifier.width(140.dp),
                    value = account.balanceText,
                    onValueChange = { state.setBalance(account.provider, it) },
                    enabled = account.included,
                    singleLine = true,
                    placeholder = { Text("Balance") },
                    suffix = { Text("ETB") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
            }
        }
        Spacer(Modifier.height(24.dp))
        PrimaryButton("Next", state::next)
    }
}

@Composable
private fun Cash(state: SmsSetupState, modifier: Modifier = Modifier) {
    Column(modifier) {
        Title("How much cash do you have?")
        Body("Money in your wallet or at home. You can change it later.")
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(
            modifier = Modifier.fillMaxWidth(),
            value = state.cashText,
            onValueChange = state::setCash,
            singleLine = true,
            placeholder = { Text("0") },
            suffix = { Text("ETB") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        )
        Spacer(Modifier.height(24.dp))
        PrimaryButton("Next", state::next)
    }
}

@Composable
private fun NetWorth(state: SmsSetupState, modifier: Modifier = Modifier) {
    Column(modifier) {
        Body("Your net worth")
        Text(
            text = "ETB ${state.netWorth.money()}",
            style = UI.typo.h1.style(fontWeight = FontWeight.ExtraBold),
        )
        Spacer(Modifier.height(16.dp))
        state.accounts.filter { it.included }.forEach {
            Line(it.provider.displayName, it.balance?.money() ?: "—")
        }
        Line("Cash", (state.cashText.toAmountOrNull() ?: 0.0).money())
        Spacer(Modifier.height(32.dp))
        PrimaryButton("Looks right, start", state::finish)
    }
}

@Composable
private fun Done(
    state: SmsSetupState,
    onCategorize: () -> Unit,
    onFinish: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        Title("You're all set")
        Body(
            buildString {
                append("Net worth: ETB ${state.netWorth.money()}\n")
                if (state.imported > 0) append("${state.imported} transactions imported from SMS.\n")
                append("New bank SMS will be recorded automatically.")
            }
        )
        Spacer(Modifier.height(32.dp))
        if (state.needCategory > 0) {
            PrimaryButton("Categorize ${state.needCategory} transactions", onCategorize)
            Spacer(Modifier.height(12.dp))
            SecondaryButton("Later", onFinish)
        } else {
            PrimaryButton("Go to Ivy", onFinish)
        }
    }
}

@Composable
private fun Loading(text: String, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(48.dp))
        CircularProgressIndicator()
        Spacer(Modifier.height(16.dp))
        Text(text, style = UI.typo.b2.style())
    }
}

@Composable
private fun Title(text: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Spacer(Modifier.height(16.dp))
        Text(text, style = UI.typo.h2.style(fontWeight = FontWeight.ExtraBold))
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun Body(text: String) {
    Text(text, style = UI.typo.b2.style(color = UI.colors.gray))
}

@Composable
private fun Line(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(label, modifier = Modifier.weight(1f), style = UI.typo.b2.style())
        Text(value, style = UI.typo.b2.style(fontWeight = FontWeight.Bold))
    }
}

@Composable
private fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    IvyButton(modifier = modifier.fillMaxWidth(), text = text, wrapContentMode = false, onClick = onClick)
}

@Composable
private fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    IvyBorderButton(modifier = modifier.fillMaxWidth(), text = text, wrapContentMode = false, onClick = onClick)
}

internal fun Double.money(): String = String.format(Locale.US, "%,.2f", this)
