package com.ivy.sms.finance

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ivy.design.l0_system.UI
import com.ivy.design.l0_system.style
import com.ivy.design.l1_buildingBlocks.ColumnRoot
import com.ivy.navigation.navigation
import com.ivy.sms.SmsImporter
import com.ivy.wallet.ui.theme.components.IvyToolbar
import kotlinx.collections.immutable.ImmutableList
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun BoxWithConstraintsScope.SmsFeesScreen(modifier: Modifier = Modifier) {
    val vm: SmsFeesViewModel = viewModel()
    val nav = navigation()
    SmsFeesContent(loading = vm.loading, months = vm.months, onBack = { nav.back() }, modifier = modifier)
}

/** Stateless: also rendered by the screenshot tests. */
@Composable
fun SmsFeesContent(
    loading: Boolean,
    months: ImmutableList<SmsImporter.MonthFees>,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ColumnRoot(modifier) {
        IvyToolbar(onBack = onBack) {
            Spacer(Modifier.width(8.dp))
            Text(text = "Bank fees & taxes", style = UI.typo.h2.style(fontWeight = FontWeight.Bold))
        }
        LazyColumn(Modifier.weight(1f)) {
            item {
                Text(
                    modifier = Modifier.padding(horizontal = 24.dp),
                    text = "What your banks charged on top, from their SMS. These are already part of " +
                        "each transaction's amount and your balances: shown here separately, not counted twice.",
                    style = UI.typo.c.style(color = UI.colors.gray),
                )
            }
            if (!loading && months.isEmpty()) {
                item {
                    Text(
                        modifier = Modifier.padding(24.dp),
                        text = "No fees yet. They appear here as bank SMS with charges arrive.",
                        style = UI.typo.b2.style(color = UI.colors.gray),
                    )
                }
            }
            items(months, key = { it.month.toString() }) { MonthCard(it) }
            item { Spacer(Modifier.height(48.dp)) }
        }
    }
}

@Composable
private fun MonthCard(month: SmsImporter.MonthFees, modifier: Modifier = Modifier) {
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .background(UI.colors.medium, UI.shapes.r3)
            .padding(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(MonthFormat.format(month.month), style = UI.typo.b1.style(fontWeight = FontWeight.Bold))
                Text(
                    "${month.transactions} transactions with fees",
                    style = UI.typo.c.style(color = UI.colors.gray),
                )
            }
            Text("ETB ${month.total.money()}", style = UI.typo.b1.style(fontWeight = FontWeight.ExtraBold))
        }
        Spacer(Modifier.height(8.dp))
        FeeLine("Service charges", month.serviceCharges)
        FeeLine("VAT (15%)", month.vat)
        FeeLine("Disaster recovery (5%)", month.disasterRecovery)
        FeeLine("Other fees", month.other)
    }
}

@Composable
private fun FeeLine(label: String, value: Double, modifier: Modifier = Modifier) {
    if (value <= 0.0) return
    Row(modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(label, modifier = Modifier.weight(1f), style = UI.typo.b2.style(color = UI.colors.gray))
        Text(value.money(), style = UI.typo.b2.style(fontWeight = FontWeight.SemiBold))
    }
}

private val MonthFormat = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.US)
