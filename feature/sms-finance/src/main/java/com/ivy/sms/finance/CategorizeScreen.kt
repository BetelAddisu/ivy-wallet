package com.ivy.sms.finance

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ivy.data.model.Category
import com.ivy.design.l0_system.Green
import com.ivy.design.l0_system.Red
import com.ivy.design.l0_system.UI
import com.ivy.design.l0_system.style
import com.ivy.design.l1_buildingBlocks.ColumnRoot
import com.ivy.navigation.navigation
import com.ivy.sms.SmsImporter
import com.ivy.wallet.ui.theme.components.IvyToolbar
import kotlinx.collections.immutable.ImmutableList
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun BoxWithConstraintsScope.CategorizeScreen(modifier: Modifier = Modifier) {
    val vm: CategorizeViewModel = viewModel()
    val nav = navigation()

    CategorizeContent(
        loading = vm.loading,
        pending = vm.items,
        categories = vm.categories,
        onBack = { nav.back() },
        onPick = vm::pick,
        onCash = vm::cashWithdrawal,
        onSkip = vm::skip,
        modifier = modifier,
    )
}

/** Stateless: also rendered by the screenshot tests. */
@Suppress("LongParameterList")
@Composable
fun CategorizeContent(
    loading: Boolean,
    pending: ImmutableList<SmsImporter.Pending>,
    categories: ImmutableList<Category>,
    onBack: () -> Unit,
    onPick: (SmsImporter.Pending, Category, Answer) -> Unit,
    onCash: (SmsImporter.Pending) -> Unit,
    onSkip: (SmsImporter.Pending) -> Unit,
    modifier: Modifier = Modifier,
) {
    ColumnRoot(modifier) {
        IvyToolbar(onBack = onBack) {
            Spacer(Modifier.width(8.dp))
            Text(text = "What was this?", style = UI.typo.h2.style(fontWeight = FontWeight.Bold))
        }
        when {
            loading -> Unit
            pending.isEmpty() -> Text(
                modifier = Modifier.padding(24.dp),
                text = "All caught up. Ivy will ask again when it isn't sure about a new SMS.",
                style = UI.typo.b2.style(color = UI.colors.gray),
            )
            else -> LazyColumn(Modifier.weight(1f)) {
                item {
                    Text(
                        modifier = Modifier.padding(horizontal = 24.dp),
                        text = "A category applies to that one transaction. Tick \"Always use this\" and " +
                            "Ivy remembers it for that shop or person. Skip leaves it without a category.",
                        style = UI.typo.c.style(color = UI.colors.gray),
                    )
                }
                items(pending, key = { it.recordId }) { item ->
                    PendingCard(
                        item = item,
                        categories = categories,
                        onPick = { category, answer -> onPick(item, category, answer) },
                        onCash = { onCash(item) },
                        onSkip = { onSkip(item) },
                    )
                }
                item { Spacer(Modifier.height(48.dp)) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PendingCard(
    item: SmsImporter.Pending,
    categories: ImmutableList<Category>,
    onPick: (Category, Answer) -> Unit,
    onCash: () -> Unit,
    onSkip: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var note by rememberSaveable(item.recordId) { mutableStateOf(item.note.orEmpty()) }
    // Shops: remember by default. People get money for many things, so only if asked.
    var remember by rememberSaveable(item.recordId) { mutableStateOf(!item.isPerson) }
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .background(UI.colors.medium, UI.shapes.r3)
            .padding(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(item.title, style = UI.typo.b1.style(fontWeight = FontWeight.Bold))
                Text(
                    "${item.provider} · ${DateFormat.format(item.time.atZone(ZoneId.systemDefault()))}",
                    style = UI.typo.c.style(color = UI.colors.gray),
                )
            }
            Text(
                text = "${if (item.isIncome) "+" else "-"}${item.currency} ${item.amount.money()}",
                style = UI.typo.b1.style(
                    color = if (item.isIncome) Green else Red,
                    fontWeight = FontWeight.ExtraBold
                ),
            )
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            modifier = Modifier.fillMaxWidth(),
            value = note,
            onValueChange = { note = it.take(MaxNote) },
            placeholder = { Text("Note (optional), e.g. rent for May") },
            singleLine = true,
            textStyle = UI.typo.b2.style(),
        )
        if (item.who != null) {
            RememberRow(item, checked = remember, onToggle = { remember = !remember })
        }
        Spacer(Modifier.height(12.dp))
        FlowRow {
            categories.forEach { category ->
                Chip(
                    category.name.value,
                    Color(category.color.value),
                    onClick = { onPick(category, Answer(note, remember = remember && item.who != null)) },
                )
            }
            // Took cash out (ATM, branch): money moves to the Cash account, not spent.
            if (!item.isIncome) Chip("Cash withdrawal", Green, onClick = onCash)
            Chip("Skip", UI.colors.gray, onClick = onSkip)
        }
    }
}

@Composable
private fun RememberRow(
    item: SmsImporter.Pending,
    checked: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .clickable(onClick = onToggle),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = { onToggle() })
        val more = if (item.similar > 0) " (and the ${item.similar} more waiting)" else ""
        Text("Always use this for ${item.who}$more", style = UI.typo.c.style(color = UI.colors.gray))
    }
}

@Composable
private fun Chip(text: String, color: Color, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .padding(end = 8.dp, bottom = 8.dp)
            .background(UI.colors.pure, UI.shapes.rFull)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(10.dp).background(color, CircleShape))
        Spacer(Modifier.width(6.dp))
        Text(text, style = UI.typo.c.style(fontWeight = FontWeight.SemiBold))
    }
}

/** What the user typed and ticked along with the category. */
data class Answer(val note: String, val remember: Boolean)

private val DateFormat = DateTimeFormatter.ofPattern("d MMM, HH:mm")
private const val MaxNote = 120
