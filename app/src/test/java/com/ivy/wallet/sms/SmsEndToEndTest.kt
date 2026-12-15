package com.ivy.wallet.sms

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import androidx.core.app.RemoteInput
import androidx.hilt.work.HiltWorkerFactory
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import com.ivy.base.legacy.appContext
import com.ivy.data.db.sms.SmsImportRecordDao
import com.ivy.data.model.Account
import com.ivy.data.model.Transaction
import com.ivy.data.model.TransactionId
import com.ivy.data.model.Transfer
import com.ivy.data.repository.AccountRepository
import com.ivy.data.repository.CategoryRepository
import com.ivy.data.repository.TransactionRepository
import com.ivy.sms.SmsImporter
import com.ivy.sms.SmsInbox
import com.ivy.sms.SmsSettings
import com.ivy.sms.finance.Answer
import com.ivy.sms.finance.CategorizeViewModel
import com.ivy.sms.finance.SetupStep
import com.ivy.sms.finance.SmsSetupViewModel
import com.ivy.sms.model.FinancialProvider
import com.ivy.sms.receive.SmsNotificationReceiver
import com.ivy.sms.receive.SmsWeeklyWorker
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
import io.kotest.matchers.string.shouldContain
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
 *
 * Setup only reads balances from the inbox; transactions are recorded from
 * the SMS that arrive afterwards (through the real [SmsWorker]).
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

    @Inject lateinit var recordDao: SmsImportRecordDao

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
    fun `setup saves balances only, past SMS are not imported`() {
        val vm = runSetup(cash = "2,500")
        val expected = trueNetWorth() + CASH
        vm.netWorth shouldBe expected.plusOrMinus(CENT)

        accounts().map { it.name.value } shouldContainExactlyInAnyOrder
            listOf("CBE", "telebirr", "Dashen Bank", "M-PESA", "Cash")
        FinancialProvider.entries.forEach { p ->
            balance(account(p.displayName)) shouldBe corpus.trueBalance(p).toDouble().plusOrMinus(CENT)
        }
        balance(account("Cash")) shouldBe CASH.plusOrMinus(CENT)
        walletBalance() shouldBe expected.plusOrMinus(CENT)
        // One opening balance per account + cash on hand, nothing else, nothing to categorize.
        transactions().map { it.title?.value } shouldContainExactlyInAnyOrder
            List(FinancialProvider.entries.size) { "Opening balance" } + "Cash on hand"
        runBlocking { importer.countPending() } shouldBe 0
        settings.enabled shouldBe true
        settings.ignoredProviders shouldBe emptySet()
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

    // region Live SMS after setup
    /**
     * Setup sees the first 70% of the inbox; the remaining SMS then arrive one by
     * one. After each, the account shows exactly what the bank SMS says.
     */
    @Test
    fun `every new SMS after setup keeps the balance exact`() {
        val cut = corpus.events[corpus.events.size * 7 / 10].sms.receivedAt
        FakeSmsProvider.messages = corpus.inbox.filter { it.receivedAt < cut }
        runSetup(cash = "2500", balances = { corpus.balanceAt(it, cut) })
        val live = corpus.events.filter { it.sms.receivedAt >= cut }
        val accounts = FinancialProvider.entries.associateWith { account(it.displayName) }

        val wrong = live.mapNotNull { e ->
            work(e.sms) shouldBe ListenableWorker.Result.success()
            val actual = balance(accounts.getValue(e.provider))
            val off = kotlin.math.abs(actual - e.trueBalance.toDouble()) > CENT
            if (off) "${e.provider} ${e.trueBalance} but $actual: ${e.sms.body}" else null
        }
        wrong.take(5).shouldBeEmpty()

        // Everything added up, so no correction was needed.
        syncs().shouldBeEmpty()
        FinancialProvider.entries.forEach { p ->
            balance(accounts.getValue(p)) shouldBe corpus.trueBalance(p).toDouble().plusOrMinus(CENT)
        }
        val withdrawn = live.mapNotNull { it.toCash }.fold(BigDecimal.ZERO, BigDecimal::add).toDouble()
        (withdrawn > 0) shouldBe true
        balance(account("Cash")) shouldBe (CASH + withdrawn).plusOrMinus(CENT)
        walletBalance() shouldBe (trueNetWorth() + CASH + withdrawn).plusOrMinus(CENT)
        transactions().filter { it.time.isAfter(Instant.now()) }.shouldBeEmpty()
    }

    @Test
    fun `new SMS are categorized when sure, asked when not, and each one notifies`() {
        val cut = corpus.events[corpus.events.size * 7 / 10].sms.receivedAt
        FakeSmsProvider.messages = corpus.inbox.filter { it.receivedAt < cut }
        runSetup(balances = { corpus.balanceAt(it, cut) })
        val live = corpus.events.filter { it.sms.receivedAt >= cut }
        live.forEach { work(it.sms) }

        val categories = runBlocking { categoryRepository.findAll() }.associate { it.id to it.name.value }
        val actual = transactions().mapNotNull { it.category?.let(categories::get) }.groupingBy { it }.eachCount()
        actual shouldBe live.mapNotNull { it.category }.groupingBy { it }.eachCount()
        runBlocking { importer.countPending() } shouldBe live.count { it.asksCategory }.toLong()
        transactions().filterIsInstance<Transfer>().size shouldBe live.count { it.toCash != null }

        val titles = notifications().map { it.extras.getString("android.title").orEmpty() }
        titles.size shouldBe live.size
        titles.count { it.startsWith("What was") } shouldBe live.count { it.asksCategory }
        titles.count { it.endsWith("moved to Cash") } shouldBe live.count { it.toCash != null }
    }

    @Test
    fun `an ATM withdrawal moves money to Cash, asks nothing and lists its fees`() {
        runSetup(cash = "2500")
        val cbe = corpus.trueBalance(FinancialProvider.CBE)
        work(cbeAtmSms(cbe - BigDecimal("4016.80")))

        balance(account("CBE")) shouldBe (cbe - BigDecimal("4016.80")).toDouble().plusOrMinus(CENT)
        balance(account("Cash")) shouldBe (CASH + 4000.0).plusOrMinus(CENT)
        // Only the fee left the wallet.
        walletBalance() shouldBe (trueNetWorth() + CASH - 16.80).plusOrMinus(CENT)
        val transfer = transactions().filterIsInstance<Transfer>().single()
        transfer.title?.value shouldBe "Cash withdrawal"
        transfer.description?.value shouldBe "fees ETB 14.70 · VAT ETB 2.10"
        runBlocking { importer.countPending() } shouldBe 0
        syncs().shouldBeEmpty()
        val notification = notifications().single()
        notification.extras.getString("android.title") shouldBe "ETB 4,016.80 moved to Cash"
        notification.actions.map { it.title.toString() } shouldBe listOf("Add a note", "Not cash")

        val fees = runBlocking { importer.feesByMonth() }.single()
        fees.serviceCharges shouldBe 14.0.plusOrMinus(CENT)
        fees.disasterRecovery shouldBe 0.70.plusOrMinus(CENT)
        fees.vat shouldBe 2.10.plusOrMinus(CENT)
    }

    @Test
    fun `Not cash turns a withdrawal back into spending to categorize`() {
        runSetup(cash = "2500")
        val cbe = corpus.trueBalance(FinancialProvider.CBE)
        work(cbeAtmSms(cbe - BigDecimal("4016.80")))
        val recordId = runBlocking { recordIdOf(transactions().filterIsInstance<Transfer>().single()) }

        val intent = Intent(context, SmsNotificationReceiver::class.java)
            .setAction(SmsNotificationReceiver.ACTION_NOT_CASH)
            .putExtra(SmsNotificationReceiver.EXTRA_RECORD_ID, recordId.toString())
        SmsNotificationReceiver().onReceive(context, intent)
        waitUntil { runBlocking { importer.countPending() } == 1L }

        transactions().filterIsInstance<Transfer>().shouldBeEmpty()
        balance(account("Cash")) shouldBe CASH.plusOrMinus(CENT)
        balance(account("CBE")) shouldBe (cbe - BigDecimal("4016.80")).toDouble().plusOrMinus(CENT)
        waitUntil { notifications().any { it.extras.getString("android.title") == "What was ETB 4,016.80?" } }

        // ...and the What was this? screen can make it a withdrawal again.
        val vm = CategorizeViewModel(importer, categoryRepository)
        waitUntil { !vm.loading && vm.items.size == 1 }
        vm.cashWithdrawal(vm.items.single())
        waitUntil { vm.items.isEmpty() }
        balance(account("Cash")) shouldBe (CASH + 4000.0).plusOrMinus(CENT)
    }

    @Test
    fun `a note typed into the notification is saved and can categorize`() {
        runSetup()
        val telebirr = corpus.trueBalance(FinancialProvider.TELEBIRR)
        work(telebirrTransferSms(BigDecimal("150.00"), telebirr - BigDecimal("152.00"), now.minusSeconds(60)))
        val pending = runBlocking { importer.pending() }.single()

        val intent = Intent(context, SmsNotificationReceiver::class.java)
            .setAction(SmsNotificationReceiver.ACTION_NOTE)
            .putExtra(SmsNotificationReceiver.EXTRA_RECORD_ID, pending.recordId.toString())
        val input = RemoteInput.Builder(SmsNotificationReceiver.KEY_NOTE).build()
        val typed = Bundle().apply { putString(SmsNotificationReceiver.KEY_NOTE, "lunch") }
        RemoteInput.addResultsToIntent(arrayOf(input), intent, typed)
        SmsNotificationReceiver().onReceive(context, intent)
        waitUntil { runBlocking { importer.countPending() } == 0L }

        val trn = runBlocking { transactionRepository.findById(TransactionId(pending.transactionId)) }!!
        trn.description?.value shouldBe "lunch · fees ETB 1.74 · VAT ETB 0.26"
        runBlocking { categoryRepository.findById(trn.category!!) }?.name?.value shouldBe "Food & Drinks"
        waitUntil { notifications().any { it.extras.getString("android.title") == "Saved as Food & Drinks" } }
    }

    @Test
    fun `a category applies to the one transfer picked, unless asked to remember the person`() {
        runSetup()
        var balance = corpus.trueBalance(FinancialProvider.TELEBIRR)
        fun sendToEtenesh(minutesAgo: Long) {
            balance -= BigDecimal("12.00")
            work(telebirrTransferSms(BigDecimal("10.00"), balance, now.minusSeconds(minutesAgo * 60)))
        }
        fun toHer() = transactions().filter { it.title?.value == "To Etenesh Asefa" }
        sendToEtenesh(40)
        sendToEtenesh(30)
        sendToEtenesh(20)
        val vm = CategorizeViewModel(importer, categoryRepository)
        waitUntil { !vm.loading && vm.items.size == 3 }
        val first = vm.items.first()
        first.isPerson shouldBe true
        first.who shouldBe "Etenesh Asefa"
        first.similar shouldBe 2

        // Back-to-back transfers: picking one leaves the others waiting.
        val shopping = runBlocking { categoryRepository.findAll() }.first { it.name.value == "Shopping" }
        vm.pick(first, shopping, Answer("for mum", remember = false))
        waitUntil { vm.items.size == 2 }
        toHer().count { it.category == shopping.id } shouldBe 1
        toHer().count { it.description?.value?.startsWith("for mum") == true } shouldBe 1

        // Skip also touches only the one.
        vm.skip(vm.items.first())
        waitUntil { vm.items.size == 1 }
        toHer().count { it.category == null } shouldBe 2

        // "Always use this": the rest and future transfers to her get it without asking.
        vm.pick(vm.items.single(), shopping, Answer("", remember = true))
        waitUntil { vm.items.isEmpty() }
        sendToEtenesh(10)
        toHer().count { it.category == shopping.id } shouldBe 3
        runBlocking { importer.countPending() } shouldBe 0
        balance(account("telebirr")) shouldBe balance.toDouble().plusOrMinus(CENT)
    }

    @Test
    fun `money moved CBE to telebirr within 10 minutes is one transfer, not a withdrawal`() {
        runSetup(cash = "2500")
        val cbe = corpus.trueBalance(FinancialProvider.CBE)
        val telebirr = corpus.trueBalance(FinancialProvider.TELEBIRR)
        // Alone, this CBE SMS looks like an ATM withdrawal (round amount, fees, nobody named).
        work(cbeAtmSms(cbe - BigDecimal("4016.80")))
        work(telebirrIncomingSms(BigDecimal("4000.00"), telebirr + BigDecimal("4000.00"), now.minusSeconds(30)))

        val transfer = transactions().filterIsInstance<Transfer>().single()
        transfer.fromAccount shouldBe account("CBE").id
        transfer.toAccount shouldBe account("telebirr").id
        balance(account("Cash")) shouldBe CASH.plusOrMinus(CENT)
        balance(account("CBE")) shouldBe (cbe - BigDecimal("4016.80")).toDouble().plusOrMinus(CENT)
        balance(account("telebirr")) shouldBe (telebirr + BigDecimal("4000.00")).toDouble().plusOrMinus(CENT)
        walletBalance() shouldBe (trueNetWorth() + CASH - 16.80).plusOrMinus(CENT)
        syncs().shouldBeEmpty()
        runBlocking { importer.countPending() } shouldBe 0
        // One notification for the pair: the "moved to Cash" one is replaced.
        val notification = notifications().single()
        notification.extras.getString("android.title") shouldBe "ETB 4,000.00 moved CBE → telebirr"
        notification.actions.map { it.title.toString() } shouldBe listOf("Add a note", "Not a transfer")

        // A coincidence? "Not a transfer" splits it back into spending and income to categorize.
        val intent = Intent(context, SmsNotificationReceiver::class.java)
            .setAction(SmsNotificationReceiver.ACTION_NOT_TRANSFER)
            .putExtra(SmsNotificationReceiver.EXTRA_RECORD_ID, runBlocking { recordIdOf(transfer) }.toString())
        SmsNotificationReceiver().onReceive(context, intent)
        waitUntil { runBlocking { importer.countPending() } == 2L }
        transactions().filterIsInstance<Transfer>().shouldBeEmpty()
        balance(account("CBE")) shouldBe (cbe - BigDecimal("4016.80")).toDouble().plusOrMinus(CENT)
        balance(account("telebirr")) shouldBe (telebirr + BigDecimal("4000.00")).toDouble().plusOrMinus(CENT)
    }

    @Test
    fun `the same amount 15 minutes later is not an own transfer`() {
        runSetup(cash = "2500")
        val cbe = corpus.trueBalance(FinancialProvider.CBE)
        val telebirr = corpus.trueBalance(FinancialProvider.TELEBIRR)
        work(cbeAtmSms(cbe - BigDecimal("4016.80")))
        work(telebirrIncomingSms(BigDecimal("4000.00"), telebirr + BigDecimal("4000.00"), now.minusSeconds(16 * 60)))

        transactions().filterIsInstance<Transfer>().single().toAccount shouldBe account("Cash").id
        balance(account("Cash")) shouldBe (CASH + 4000.0).plusOrMinus(CENT)
        balance(account("telebirr")) shouldBe (telebirr + BigDecimal("4000.00")).toDouble().plusOrMinus(CENT)
    }

    @Test
    fun `a bank SMS Ivy cannot read is shown with a Share button and changes nothing`() {
        runSetup()
        val before = transactions().size
        work(
            FakeSms(
                "127",
                "Dear Betel\nYou have sent ETB 200.00 to a new wallet XYZ on ${ADDIS.format(now)}. " +
                    "Thank you for using telebirr",
                now,
            )
        ) shouldBe ListenableWorker.Result.success()

        transactions().size shouldBe before
        val notification = notifications().single()
        notification.extras.getString("android.title") shouldBe "Ivy couldn't read this telebirr SMS"
        notification.extras.getCharSequence("android.bigText").toString() shouldContain "new wallet XYZ"
        notification.actions.map { it.title.toString() } shouldBe listOf("Share")

        // Chat, codes and promotions stay silent.
        work(FakeSms("0911000000", "See you at 7, bring ETB 200", now))
        work(FakeSms("127", "Your telebirr verification code is 123456", now))
        notifications().size shouldBe 1
    }

    @Test
    fun `the weekly summary adds up the week, without moves and corrections`() {
        runSetup(cash = "2500")
        val telebirr = corpus.trueBalance(FinancialProvider.TELEBIRR)
        val cbe = corpus.trueBalance(FinancialProvider.CBE)
        val afterShop = telebirr - BigDecimal("20.00")
        work(telebirrPurchaseSms("SHOA SUPERMARKET", BigDecimal("20.00"), afterShop, now.minusSeconds(600)))
        work(telebirrTransferSms(BigDecimal("150.00"), telebirr - BigDecimal("172.00"), now.minusSeconds(300)))
        work(cbeAtmSms(cbe - BigDecimal("4016.80")))

        val result = runBlocking {
            TestListenableWorkerBuilder<SmsWeeklyWorker>(context).setWorkerFactory(workerFactory).build().doWork()
        }
        result shouldBe ListenableWorker.Result.success()
        val weekly = notifications().single { it.channelId == "sms_weekly" }
        // 20 at the shop + 152 to a person; the ATM withdrawal moved money, it wasn't spent.
        weekly.extras.getString("android.title") shouldBe "Your week: ETB 172.00 spent"
        val text = weekly.extras.getCharSequence("android.bigText").toString()
        text shouldContain "No category 152 · Groceries 20"
        text shouldContain "Bank fees & taxes: ETB 18.80"
        text shouldContain "1 still need a category"
    }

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
        val shoa = transactions().single { it.title?.value == "Shoa Supermarket" }
        shoa.category shouldNotBe null
        notifications().single().extras.getString("android.title") shouldBe "−ETB 20.00 · Groceries"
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
        val telebirr = corpus.trueBalance(FinancialProvider.TELEBIRR)
        work(
            telebirrPurchaseSms(
                merchant = "ABEBE GENERAL TRADING",
                amount = BigDecimal("30.00"),
                balance = telebirr - BigDecimal("30.00"),
                at = now.minusSeconds(60),
            )
        )
        runBlocking { importer.countPending() } shouldBe 1
        val notification = notifications().single()
        notification.extras.getString("android.title") shouldBe "What was ETB 30.00?"
        notification.actions.map { it.title.toString() } shouldBe listOf("Add a note")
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
        notifications().shouldBeEmpty()
    }
    // endregion

    // region helpers
    private fun newSetup() = SmsSetupViewModel(context, importer, inbox, settings)

    private fun runSetup(
        cash: String = "",
        untick: FinancialProvider? = null,
        balances: (FinancialProvider) -> BigDecimal = corpus::trueBalance,
    ): SmsSetupViewModel {
        grantSmsPermissions()
        val vm = newSetup()
        vm.onPermissionResult()
        waitUntil { vm.step == SetupStep.ACCOUNTS }
        if (vm.accounts.first { it.provider == FinancialProvider.MPESA }.balanceText.isEmpty()) {
            vm.setBalance(FinancialProvider.MPESA, balances(FinancialProvider.MPESA).toPlainString())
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
    private fun notifications(): List<Notification> =
        shadowOf(context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).allNotifications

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

    private fun telebirrIncomingSms(amount: BigDecimal, balance: BigDecimal, at: Instant) = FakeSms(
        "127",
        "Dear Betel,\nYou have received ETB ${SmsCorpusGenerator.comma(amount)} by transaction number " +
            "DGS${at.epochSecond % 10_000_000} on ${ADDIS_ISO.format(at)} from Commercial Bank of Ethiopia to your " +
            "telebirr Account 251941147708 - Betel. Your current balance is ETB ${SmsCorpusGenerator.comma(balance)}.",
        at,
    )

    private fun cbeAtmSms(balance: BigDecimal) = FakeSms(
        "CBE",
        "Dear Miss Betel your Account 1****1964 has been debited with ETB 4016.8 including Service charge " +
            "ETB14.00ETB0.70 and VAT(15%) ETB2.10. Your Current Balance is ETB ${SmsCorpusGenerator.plain(balance)}. " +
            "Thank you for Banking with CBE!. For feedback https://shorturl.at/auUX0",
        now.minusSeconds(60),
    )

    private suspend fun recordIdOf(trn: Transaction): java.util.UUID =
        recordDao.findByTransactionId(trn.id.value)!!.id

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
        val ADDIS_ISO: java.time.format.DateTimeFormatter = java.time.format.DateTimeFormatter
            .ofPattern("yyyy-MM-dd HH:mm:ss").withZone(java.time.ZoneId.of("Africa/Addis_Ababa"))
    }
    // endregion
}
