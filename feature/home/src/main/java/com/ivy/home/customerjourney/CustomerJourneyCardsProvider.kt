package com.ivy.home.customerjourney

import com.ivy.base.legacy.SharedPrefs
import com.ivy.base.legacy.stringRes
import com.ivy.base.model.TransactionType
import com.ivy.data.db.dao.read.PlannedPaymentRuleDao
import com.ivy.data.repository.TransactionRepository
import com.ivy.design.l0_system.Gradient
import com.ivy.design.l0_system.GreenLight
import com.ivy.design.l0_system.Ivy
import com.ivy.design.l0_system.Orange
import com.ivy.design.l0_system.Red
import com.ivy.legacy.IvyWalletCtx
import com.ivy.navigation.EditPlannedScreen
import com.ivy.navigation.CategorizeScreen
import com.ivy.navigation.PieChartStatisticScreen
import com.ivy.navigation.SmsSetupScreen
import com.ivy.sms.SmsImporter
import com.ivy.sms.SmsSettings
import com.ivy.ui.R
import com.ivy.widget.transaction.AddTransactionWidgetCompact
import javax.inject.Inject

@Deprecated("Legacy code")
class CustomerJourneyCardsProvider @Inject constructor(
  private val transactionRepository: TransactionRepository,
  private val plannedPaymentRuleDao: PlannedPaymentRuleDao,
  private val sharedPrefs: SharedPrefs,
  private val ivyContext: IvyWalletCtx,
  private val smsImporter: SmsImporter,
  private val smsSettings: SmsSettings,
) {

  suspend fun loadCards(): List<CustomerJourneyCardModel> {
    val trnCount = transactionRepository.countHappenedTransactions().value
    val plannedPaymentsCount = plannedPaymentRuleDao.countPlannedPayments()
    val deps = CustomerJourneyDeps(
      smsEnabled = smsSettings.enabled,
      smsPendingCount = smsImporter.countPending(),
    )

    return ACTIVE_CARDS
      .filter {
        it.condition(
          trnCount,
          plannedPaymentsCount,
          ivyContext,
          deps
        ) && !isCardDismissed(it)
      }
      .map {
        if (it.id == SMS_CATEGORIZE_ID) {
          it.copy(title = "${deps.smsPendingCount} transactions need a category")
        } else {
          it
        }
      }
  }

  private fun isCardDismissed(cardData: CustomerJourneyCardModel): Boolean {
    return sharedPrefs.getBoolean(sharedPrefsKey(cardData), false)
  }

  fun dismissCard(cardData: CustomerJourneyCardModel) {
    sharedPrefs.putBoolean(sharedPrefsKey(cardData), true)
  }

  private fun sharedPrefsKey(cardData: CustomerJourneyCardModel): String {
    return "${cardData.id}${SharedPrefs._CARD_DISMISSED}"
  }

  companion object {
    private const val SMS_CATEGORIZE_ID = "sms_categorize"

    val ACTIVE_CARDS = listOf(
      smsCategorizeCard(),
      smsSetupCard(),
      addPlannedPaymentCard(),
      didYouKnow_pinAddTransactionWidgetCard(),
      didYouKnow_expensesPieChart(),
    )

    fun smsCategorizeCard(): CustomerJourneyCardModel = CustomerJourneyCardModel(
      id = SMS_CATEGORIZE_ID,
      condition = { _, _, _, deps -> deps.smsPendingCount > 0 },
      title = "Transactions need a category",
      description = "Ivy wasn't sure about these SMS transactions. Tell it once and it remembers.",
      cta = "Categorize",
      ctaIcon = R.drawable.ic_custom_category_s,
      background = Gradient.solid(Ivy),
      hasDismiss = false,
      onAction = { navigation, _, _ -> navigation.navigateTo(CategorizeScreen) }
    )

    fun smsSetupCard(): CustomerJourneyCardModel = CustomerJourneyCardModel(
      id = "sms_setup",
      condition = { _, _, _, deps -> !deps.smsEnabled },
      title = "Set up from your bank SMS",
      description = "Ivy reads your CBE, Dashen, telebirr and M-PESA SMS to create your accounts, " +
        "set their balances and record new transactions automatically.",
      cta = "Set up",
      ctaIcon = R.drawable.ic_custom_account_s,
      background = Gradient.solid(Ivy),
      hasDismiss = true,
      onAction = { navigation, _, _ -> navigation.navigateTo(SmsSetupScreen) }
    )

    fun addPlannedPaymentCard() = CustomerJourneyCardModel(
      id = "add_planned_payment",
      condition = { trnCount, plannedPaymentCount, _, _ ->
        trnCount >= 1 && plannedPaymentCount == 0L
      },
      title = stringRes(R.string.create_first_planned_payment),
      description = stringRes(R.string.create_first_planned_payment_description),
      cta = stringRes(R.string.add_planned_payment),
      ctaIcon = R.drawable.ic_planned_payments,
      background = Gradient.solid(Orange),
      hasDismiss = true,
      onAction = { navigation, _, _ ->
        navigation.navigateTo(
          EditPlannedScreen(
            type = TransactionType.EXPENSE,
            plannedPaymentRuleId = null
          )
        )
      }
    )

    fun didYouKnow_pinAddTransactionWidgetCard() = CustomerJourneyCardModel(
      id = "add_transaction_widget",
      condition = { trnCount, _, _, _ ->
        trnCount >= 3
      },
      title = stringRes(R.string.did_you_know),
      description = stringRes(R.string.widget_description),
      cta = stringRes(R.string.add_widget),
      ctaIcon = R.drawable.ic_custom_atom_s,
      background = Gradient.solid(GreenLight),
      hasDismiss = true,
      onAction = { _, _, ivyActivity ->
        ivyActivity.pinWidget(AddTransactionWidgetCompact::class.java)
      }
    )

    fun didYouKnow_expensesPieChart() = CustomerJourneyCardModel(
      id = "expenses_pie_chart",
      condition = { trnCount, _, _, _ ->
        trnCount >= 7
      },
      title = stringRes(R.string.did_you_know),
      description = stringRes(R.string.you_can_see_a_piechart),
      cta = stringRes(R.string.expenses_piechart),
      ctaIcon = R.drawable.ic_custom_bills_s,
      background = Gradient.solid(Red),
      hasDismiss = true,
      onAction = { navigation, _, _ ->
        navigation.navigateTo(PieChartStatisticScreen(type = TransactionType.EXPENSE))
      }
    )
  }
}
