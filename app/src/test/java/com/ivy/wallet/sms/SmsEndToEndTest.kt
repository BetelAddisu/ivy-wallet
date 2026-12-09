package com.ivy.wallet.sms

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.os.Looper
import androidx.hilt.work.HiltWorkerFactory
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import com.ivy.base.legacy.appContext
import com.ivy.data.model.Account
import com.ivy.data.model.Transaction
import com.ivy.data.repository.AccountRepository
import com.ivy.data.repository.CategoryRepository
import com.ivy.data.repository.TransactionRepository
import com.ivy.sms.SmsImporter
import com.ivy.sms.SmsInbox
import com.ivy.sms.SmsSettings
import com.ivy.sms.finance.CategorizeViewModel
import com.ivy.sms.finance.SetupStep
import com.ivy.sms.finance.SmsSetupViewModel
import com.ivy.sms.model.FinancialProvider
import com.ivy.sms.receive.SmsWorker
import com.ivy.wallet.domain.action.account.CalcAccBalanceAct
import com.ivy.wallet.domain.action.wallet.CalcWalletBalanceAct
import com.ivy.wallet.domain.pure.data.ClosedTimeRange
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import javax.inject.Inject

/**
 * The whole app on the JVM: real Hilt graph, real Room database, real Ivy
 * balance maths, a fake SMS inbox holding 6 months of realistic bank SMS.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [34])
@Suppress("TooManyFunctions", "LargeClass")
class SmsEndToEndTest {

    @get:Rule
    val hilt = HiltAndroidRule(this)

    @Inject lateinit var importer: SmsImporter

    @Inject lateinit var inbox: SmsInbox

    @Inject lateinit var settings: SmsSettings

    @Inject lateinit var accountRepository: AccountRepository

    @Inject lateinit var transactionRepository: TransactionRepository

    @Inject lateinit var categoryRepository: CategoryRepository

    @Inject lateinit var calcAccBalance: CalcAccBalanceAct

    @Inject lateinit var calcWalletBalance: CalcWalletBalanceAct

    @Inject lateinit var workerFactory: HiltWorkerFactory

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val now = Instant.now()
    private val corpus = SmsCorpusGenerator(now).generate()

    @Before
    fun setUp() {
        hilt.inject()
        appContext = context
        FakeSmsProvider.messages = corpus.inbox
        Robolectric.setupContentProvider(FakeSmsProvider::class.java, "sms")
    }

    // region Setup wizard
    @Test
    fun `setup finds every bank and its current balance`() {
        grantSmsPermissions()
        val vm = newSetup()
        vm.onPermissionResult()
        waitUntil { vm.step == SetupStep.ACCOUNTS }

        vm.accounts.map { it.provider } shouldContainExactlyInAnyOrder FinancialProvider.entries
        vm.accounts.forEach { found ->
            found.messages shouldBe corpus.eventsOf(found.provider).size
        }
        listOf(FinancialProvider.CBE, FinancialProvider.TELEBIRR, FinancialProvider.DASHEN).forEach { p ->
            vm.accounts.first { it.provider == p }.balance!! shouldBe corpus.trueBalance(p).toDouble().plusOrMinus(CENT)
        }
        // M-PESA SMS never state a balance: the user types it.
        vm.accounts.first { it.provider == FinancialProvider.MPESA }.balance shouldBe null
    }

    @Test
    fun `after setup every account and the net worth are exact`() {
        val vm = runSetup(cash = "2,500")
        val expected = trueNetWorth() + CASH

        vm.imported shouldBe corpus.events.size
        vm.netWorth shouldBe expected.plusOrMinus(CENT)

        val accounts = accounts()
        accounts.map { it.name.value } shouldContainExactlyInAnyOrder
            listOf("CBE", "telebirr", "Dashen Bank", "M-PESA", "Cash")
        FinancialProvider.entries.forEach { p ->
            balance(account(p.displayName)) shouldBe corpus.trueBalance(p).toDouble().plusOrMinus(CENT)
        }
        balance(account("Cash")) shouldBe CASH.plusOrMinus(CENT)
        walletBalance() shouldBe expected.plusOrMinus(CENT)
        settings.enabled shouldBe true
        settings.ignoredProviders shouldBe emptySet()
    }

    @Test
    fun `the balance is right after every single SMS, fees included`() {
        runSetup()
        val accounts = FinancialProvider.entries.associateWith { account(it.displayName) }
        val wrong = corpus.events.filter { it.statedBalance != null }.mapNotNull { e ->
            val at = e.sms.receivedAt.plus(Duration.ofMinutes(1))
            val actual = balance(accounts.getValue(e.provider), ClosedTimeRange.to(at))
            val expected = e.statedBalance!!.toDouble()
            val off = kotlin.math.abs(actual - expected) > CENT
            if (off) "${e.provider} $expected but $actual: ${e.sms.body}" else null
        }
        wrong.take(5).shouldBeEmpty()
    }

    @Test
    fun `nothing is dated in the future and old SMS are not imported`() {
        runSetup()
        val trns = transactions()
        trns.filter { it.time.isAfter(Instant.now()) }.shouldBeEmpty()
        // Bank SMS + 3 opening balances (CBE/telebirr/Dashen; M-PESA was typed) + cash.
        val smsTrns = trns.filter { it.title?.value?.startsWith("Opening balance") != true }
            .filter { it.title?.value != "Cash on hand" }
        smsTrns.size shouldBe corpus.events.size
    }

    @Test
    fun `sure categories are applied, unsure ones are asked`() {
        val vm = runSetup()
        val categories = runBlocking { categoryRepository.findAll() }.associate { it.id to it.name.value }
        val actual = transactions().mapNotNull { it.category?.let(categories::get) }.groupingBy { it }.eachCount()
        val expected = corpus.events.mapNotNull { it.category }.groupingBy { it }.eachCount()
        actual shouldBe expected
        vm.needCategory shouldBe corpus.events.count { it.category == null }.toLong()
    }

    @Test
    fun `running setup twice changes nothing`() {
        runSetup(cash = "2500")
        val before = transactions().size
        val worth = walletBalance()

        runSetup(cash = "2500")

        transactions().size shouldBe before
        walletBalance() shouldBe worth.plusOrMinus(CENT)
        accounts().size shouldBe 5
    }

    @Test
    fun `an unticked bank is ignored now and later`() {
        runSetup(untick = FinancialProvider.DASHEN)
        accounts().none { it.name.value == "Dashen Bank" } shouldBe true
        settings.ignoredProviders shouldBe setOf(FinancialProvider.DASHEN)

        val result = work(dashenDebitSms(amount = "100.00", balance = "1.00", at = now.minusSeconds(60)))
        result shouldBe ListenableWorker.Result.success()
        accounts().none { it.name.value == "Dashen Bank" } shouldBe true
    }

    @Test
    fun `without SMS access the user gets a cash wallet`() {
        val vm = newSetup()
        vm.onPermissionResult() // READ_SMS denied
        vm.step shouldBe SetupStep.CASH
        vm.setCash("1500")
        vm.next()
        vm.step shouldBe SetupStep.NET_WORTH
        vm.netWorth shouldBe 1500.0
        vm.finish()
        waitUntil { vm.step == SetupStep.DONE }

        accounts().map { it.name.value } shouldBe listOf("Cash")
        walletBalance() shouldBe 1500.0.plusOrMinus(CENT)
        settings.enabled shouldBe false
    }
    // endregion

    // region "What was this?"
    @Test
    fun `answering once categorizes every SMS to the same person, and future ones`() {
        runSetup()
        val vm = CategorizeViewModel(importer, categoryRepository)
        waitUntil { !vm.loading }
        val pending = vm.items.size
        pending shouldBe corpus.events.count { it.category == null }

        val toEtenesh = vm.items.filter { it.title == "To etenesh asefa" }
        (toEtenesh.size > 1) shouldBe true
        val family = runBlocking { categoryRepository.findAll() }.first { it.name.value == "Shopping" }
        vm.pick(toEtenesh.first(), family)
        waitUntil { vm.items.size == pending - toEtenesh.size }
        transactions().filter { it.title?.value == "To etenesh asefa" }
            .all { it.category == family.id } shouldBe true

        // Skip one.
        vm.skip(vm.items.first())
        waitUntil { vm.items.size == pending - toEtenesh.size - 1 }

        // A new transfer to her is categorized without asking.
        val telebirr = corpus.trueBalance(FinancialProvider.TELEBIRR)
        work(
            telebirrTransferSms(
                amount = BigDecimal("10.00"),
                balance = telebirr - BigDecimal("12.00"),
                at = now.minusSeconds(60),
            )
        )
        transactions().filter { it.title?.value == "To etenesh asefa" }
            .all { it.category == family.id } shouldBe true
        runBlocking { importer.countPending() } shouldBe (pending - toEtenesh.size - 1).toLong()
    }
    // endregion

    // region Live SMS
    @Test
    fun `a live SMS that adds up does not need a balance sync`() {
        runSetup()
        val telebirr = corpus.trueBalance(FinancialProvider.TELEBIRR)
        val sms = telebirrPurchaseSms(
            merchant = "SHOA SUPERMARKET",
            amount = BigDecimal("20.00"),
            balance = telebirr - BigDecimal("20.00"),
            at = now.minusSeconds(120),
        )
        work(sms) shouldBe ListenableWorker.Result.success()

        balance(account("telebirr")) shouldBe (telebirr - BigDecimal("20.00")).toDouble().plusOrMinus(CENT)
        syncs().shouldBeEmpty()
        val shoa = transactions().first { it.time.isAfter(now.minusSeconds(300)) }
        shoa.category shouldNotBe null
    }

    @Test
    fun `a missed SMS is corrected by the next balance`() {
        runSetup()
        val cbe = corpus.trueBalance(FinancialProvider.CBE)
        // The user also spent 100 birr that never arrived as an SMS.
        val stated = cbe - BigDecimal("250.00") - BigDecimal("100.00")
        work(cbeDebitSms(amount = "250.00", balance = stated, at = now.minusSeconds(600)))

        balance(account("CBE")) shouldBe stated.toDouble().plusOrMinus(CENT)
        syncs().map { it.title?.value } shouldBe listOf("Balance sync (CBE)")

        // A late, older SMS must not "sync" the balance back into the past.
        work(cbeDebitSms(amount = "40.00", balance = BigDecimal("99999.00"), at = now.minus(Duration.ofHours(3))))
        syncs().size shouldBe 1
        balance(account("CBE")) shouldBe (stated - BigDecimal("40.00")).toDouble().plusOrMinus(CENT)
    }

    @Test
    fun `an unknown merchant notifies and asks`() {
        runSetup()
        val pendingBefore = runBlocking { importer.countPending() }
        val telebirr = corpus.trueBalance(FinancialProvider.TELEBIRR)
        work(
            telebirrPurchaseSms(
                merchant = "ABEBE GENERAL TRADING",
                amount = BigDecimal("30.00"),
                balance = telebirr - BigDecimal("30.00"),
                at = now.minusSeconds(60),
            )
        )
        runBlocking { importer.countPending() } shouldBe pendingBefore + 1
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notifications = shadowOf(nm).allNotifications
        notifications.size shouldBe 1
        notifications.first().extras.getString("android.title") shouldBe "What was ETB 30.00?"
    }

    @Test
    fun `the same SMS twice is imported once`() {
        runSetup()
        val telebirr = corpus.trueBalance(FinancialProvider.TELEBIRR)
        val sms = telebirrPurchaseSms("KALDI COFFEE", BigDecimal("55.00"), telebirr - BigDecimal("55.00"), now)
        work(sms)
        val count = transactions().size
        work(sms)
        transactions().size shouldBe count
        balance(account("telebirr")) shouldBe (telebirr - BigDecimal("55.00")).toDouble().plusOrMinus(CENT)
    }

    @Test
    fun `spam arriving live is ignored`() {
        runSetup()
        val count = transactions().size
        corpus.noise.forEach { work(it.copy(receivedAt = now)) }
        transactions().size shouldBe count
    }
    // endregion

    // region helpers
    private fun newSetup() = SmsSetupViewModel(context, importer, inbox, settings)

    private fun runSetup(cash: String = "", untick: FinancialProvider? = null): SmsSetupViewModel {
        grantSmsPermissions()
        val vm = newSetup()
        vm.onPermissionResult()
        waitUntil { vm.step == SetupStep.ACCOUNTS }
        if (vm.accounts.first { it.provider == FinancialProvider.MPESA }.balanceText.isEmpty()) {
            vm.setBalance(FinancialProvider.MPESA, corpus.trueBalance(FinancialProvider.MPESA).toPlainString())
        }
        untick?.let(vm::toggle)
        vm.next()
        vm.setCash(cash)
        vm.next()
        vm.step shouldBe SetupStep.NET_WORTH
        vm.finish()
        waitUntil { vm.step == SetupStep.DONE }
        return vm
    }

    private fun grantSmsPermissions() {
        shadowOf(context).grantPermissions(
            Manifest.permission.READ_SMS,
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.POST_NOTIFICATIONS,
        )
    }

    private fun waitUntil(timeoutMs: Long = 120_000, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!condition()) {
            shadowOf(Looper.getMainLooper()).idle()
            check(System.currentTimeMillis() < end) { "Timed out waiting" }
            Thread.sleep(5)
        }
    }

    private fun work(sms: FakeSms): ListenableWorker.Result = runBlocking {
        TestListenableWorkerBuilder<SmsWorker>(context)
            .setWorkerFactory(workerFactory)
            .setInputData(
                workDataOf(
                    SmsWorker.KEY_SENDER to sms.sender,
                    SmsWorker.KEY_BODY to sms.body,
                    SmsWorker.KEY_TIMESTAMP to sms.receivedAt.toEpochMilli(),
                )
            )
            .build()
            .doWork()
    }

    private fun accounts(): List<Account> = runBlocking { accountRepository.findAll() }
    private fun account(name: String): Account = accounts().first { it.name.value == name }
    private fun transactions(): List<Transaction> = runBlocking { transactionRepository.findAll() }
    private fun syncs() = transactions().filter { it.title?.value?.startsWith("Balance sync") == true }

    private fun balance(account: Account, range: ClosedTimeRange? = null): Double = runBlocking {
        calcAccBalance(CalcAccBalanceAct.Input(account, range)).balance.toDouble()
    }

    private fun walletBalance(): Double = runBlocking {
        calcWalletBalance(CalcWalletBalanceAct.Input(baseCurrency = "ETB")).toDouble()
    }

    private fun trueNetWorth(): Double = FinancialProvider.entries.sumOf { corpus.trueBalance(it).toDouble() }

    private fun telebirrPurchaseSms(merchant: String, amount: BigDecimal, balance: BigDecimal, at: Instant) = FakeSms(
        "127",
        "Dear Betel\nYou have paid ETB ${SmsCorpusGenerator.comma(amount)} for goods purchased from 123456 - " +
            "$merchant on ${ADDIS.format(at)}. Your transaction number is DG9${at.epochSecond % 10_000_000}. " +
            "Your current balance is ETB ${SmsCorpusGenerator.comma(balance)}.",
        at,
    )

    private fun telebirrTransferSms(amount: BigDecimal, balance: BigDecimal, at: Instant) = FakeSms(
        "127",
        "Dear Betel \nYou have transferred ETB ${SmsCorpusGenerator.plain(amount)} to etenesh asefa (2519****7979) " +
            "on ${ADDIS.format(at)}. Your transaction number is DH9${at.epochSecond % 10_000_000}. The service " +
            "fee is ETB 1.74 and 15% VAT on the service fee is ETB 0.26. Your current " +
            "E-Money Account balance is ETB ${SmsCorpusGenerator.comma(balance)}.",
        at,
    )

    private fun cbeDebitSms(amount: String, balance: BigDecimal, at: Instant) = FakeSms(
        "CBE",
        "Dear Miss Betel your Account 1****1964 has been debited with ETB $amount. " +
            "Your Current Balance is ETB ${SmsCorpusGenerator.plain(balance)}. Thank you for Banking with CBE!.",
        at,
    )

    private fun dashenDebitSms(amount: String, balance: String, at: Instant) = FakeSms(
        "DashenBank",
        "Dear Customer, your account 5387****011 has been debited with ETB $amount " +
            "on 2026-03-06 at 06:46:54. A service fee of ETB 16, VAT of ETB 2.4 and " +
            "DRRF fee of ETB 0.8 have been applied. Your current balance is ETB $balance.",
        at,
    )

    private companion object {
        const val CENT = 0.01
        const val CASH = 2500.0
        val ADDIS: java.time.format.DateTimeFormatter = java.time.format.DateTimeFormatter
            .ofPattern("dd/MM/yyyy HH:mm:ss").withZone(java.time.ZoneId.of("Africa/Addis_Ababa"))
    }
    // endregion
}
