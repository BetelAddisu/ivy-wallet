package com.ivy.sms.finance

import com.google.testing.junit.testparameterinjector.TestParameter
import com.google.testing.junit.testparameterinjector.TestParameterInjector
import com.ivy.base.legacy.Theme
import com.ivy.data.model.Category
import com.ivy.data.model.CategoryId
import com.ivy.data.model.primitive.ColorInt
import com.ivy.data.model.primitive.IconAsset
import com.ivy.data.model.primitive.NotBlankTrimmedString
import com.ivy.legacy.IvyWalletPreview
import com.ivy.sms.SmsCategory
import com.ivy.sms.SmsImporter
import com.ivy.sms.model.FinancialProvider
import com.ivy.ui.testing.PaparazziScreenshotTest
import com.ivy.ui.testing.PaparazziTheme
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.YearMonth
import java.util.TimeZone
import java.util.UUID

@RunWith(TestParameterInjector::class)
class SmsScreensPaparazziTest(
    @TestParameter private val theme: PaparazziTheme,
) : PaparazziScreenshotTest() {

    @Before
    fun timeZone() {
        TimeZone.setDefault(TimeZone.getTimeZone("Africa/Addis_Ababa"))
    }

    @Test
    fun `setup 1 intro`() = setup(FakeSetup(SetupStep.INTRO))

    @Test
    fun `setup 2 accounts`() = setup(FakeSetup(SetupStep.ACCOUNTS))

    @Test
    fun `setup 3 cash`() = setup(FakeSetup(SetupStep.CASH))

    @Test
    fun `setup 4 net worth`() = setup(FakeSetup(SetupStep.NET_WORTH))

    @Test
    fun `setup 5 done`() = setup(FakeSetup(SetupStep.DONE))

    @Test
    fun `categorize`() {
        snapshot(theme) {
            IvyWalletPreview(legacyTheme()) {
                CategorizeContent(
                    loading = false,
                    pending = persistentListOf(
                        pending(
                            title = "To Etenesh Asefa",
                            amount = 158.0,
                            provider = "telebirr",
                            income = false,
                            time = "2026-12-08T09:12:00Z",
                            note = "lunch money",
                            who = "Etenesh Asefa",
                            person = true,
                            similar = 1,
                        ),
                        pending(
                            title = "Alem Cinema Bole",
                            amount = 1399.98,
                            provider = "telebirr",
                            income = false,
                            time = "2026-12-07T15:40:00Z",
                            who = "Alem Cinema Bole",
                        ),
                        pending("Payment", 470.0, "CBE", false, "2026-12-06T11:05:00Z"),
                    ),
                    categories = SmsCategory.entries.mapIndexed { i, c ->
                        Category(
                            id = CategoryId(UUID.nameUUIDFromBytes(c.name.toByteArray())),
                            name = NotBlankTrimmedString.unsafe(c.displayName),
                            color = ColorInt(c.color.toInt()),
                            icon = IconAsset.unsafe(c.icon),
                            orderNum = i.toDouble(),
                        )
                    }.toImmutableList(),
                    onBack = {},
                    onPick = { _, _, _ -> },
                    onCash = {},
                    onSkip = {},
                )
            }
        }
    }

    @Test
    fun `fees and taxes`() {
        snapshot(theme) {
            IvyWalletPreview(legacyTheme()) {
                SmsFeesContent(
                    loading = false,
                    months = persistentListOf(
                        SmsImporter.MonthFees(YearMonth.of(2026, 12), 38.0, 5.70, 1.40, 2.0, 6),
                        SmsImporter.MonthFees(YearMonth.of(2026, 11), 52.5, 7.88, 2.10, 0.0, 9),
                    ),
                    onBack = {},
                )
            }
        }
    }

    private fun setup(state: SmsSetupState) {
        snapshot(theme) {
            IvyWalletPreview(legacyTheme()) {
                SmsSetupContent(state = state, onBack = {}, onAllow = {}, onFinish = {})
            }
        }
    }

    private fun legacyTheme() = if (theme == PaparazziTheme.Dark) Theme.DARK else Theme.LIGHT

    @Suppress("LongParameterList")
    private fun pending(
        title: String,
        amount: Double,
        provider: String,
        income: Boolean,
        time: String,
        note: String? = null,
        who: String? = null,
        person: Boolean = false,
        similar: Int = 0,
    ) =
        SmsImporter.Pending(
            recordId = UUID.nameUUIDFromBytes(title.toByteArray()),
            transactionId = UUID.nameUUIDFromBytes((title + "t").toByteArray()),
            title = title,
            amount = amount,
            currency = "ETB",
            isIncome = income,
            time = Instant.parse(time),
            provider = provider,
            note = note,
            who = who,
            isPerson = person,
            similar = similar,
        )

    private class FakeSetup(override val step: SetupStep) : SmsSetupState {
        override val accounts = listOf(
            FoundAccount(FinancialProvider.TELEBIRR, messages = 152, balanceText = "1042.05", included = true),
            FoundAccount(FinancialProvider.CBE, messages = 114, balanceText = "24948.43", included = true),
            FoundAccount(FinancialProvider.DASHEN, messages = 57, balanceText = "3401.87", included = true),
            FoundAccount(FinancialProvider.MPESA, messages = 57, balanceText = "", included = false),
        )
        override val cashText = "2,500"
        override val netWorth = 31_892.35
        override fun skipSms(): Unit = Unit
        override fun toggle(provider: FinancialProvider): Unit = Unit
        override fun setBalance(provider: FinancialProvider, text: String): Unit = Unit
        override fun setCash(text: String): Unit = Unit
        override fun next(): Unit = Unit
        override fun finish(): Unit = Unit
    }
}
