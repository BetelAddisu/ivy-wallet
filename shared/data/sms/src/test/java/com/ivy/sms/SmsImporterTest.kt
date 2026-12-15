package com.ivy.sms

import com.ivy.data.DataObserver
import com.ivy.data.db.sms.AccountExternalIdentifierEntity
import com.ivy.data.db.sms.MerchantCategoryRuleDao
import com.ivy.data.db.sms.MerchantCategoryRuleEntity
import com.ivy.data.db.sms.SmsImportRecordDao
import com.ivy.data.db.sms.SmsImportRecordEntity
import com.ivy.data.db.sms.WriteAccountExternalIdentifierDao
import com.ivy.data.db.sms.WriteMerchantCategoryRuleDao
import com.ivy.data.db.sms.WriteSmsImportRecordDao
import com.ivy.data.model.Account
import com.ivy.data.model.AccountId
import com.ivy.data.model.Category
import com.ivy.data.model.CategoryId
import com.ivy.data.model.Expense
import com.ivy.data.model.Income
import com.ivy.data.model.Transaction
import com.ivy.data.model.TransactionId
import com.ivy.data.model.Transfer
import com.ivy.data.model.primitive.AssetCode
import com.ivy.data.model.primitive.NonZeroDouble
import com.ivy.data.repository.AccountRepository
import com.ivy.data.repository.CategoryRepository
import com.ivy.data.repository.TransactionRepository
import com.ivy.domain.usecase.account.AccountBalanceUseCase
import com.ivy.sms.model.FinancialProvider
import com.ivy.sms.model.FinancialTransactionType
import com.ivy.sms.model.SmsMessage
import com.ivy.sms.parser.ProviderParserRegistry
import com.ivy.sms.parser.SmsFixtures
import com.ivy.sms.parser.cbe.CbeSmsParser
import com.ivy.sms.parser.dashen.DashenSmsParser
import com.ivy.sms.parser.mpesa.MpesaSmsParser
import com.ivy.sms.parser.telebirr.TelebirrSmsParser
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.util.UUID

/** End-to-end pipeline test with in-memory fakes for the repositories and DAOs. */
class SmsImporterTest {

    private val accounts = mutableListOf<Account>()
    private val categories = mutableListOf<Category>()
    private val transactions = linkedMapOf<UUID, Transaction>()
    private val records = linkedMapOf<UUID, SmsImportRecordEntity>()
    private val identifiers = mutableListOf<AccountExternalIdentifierEntity>()
    private val rules = mutableListOf<MerchantCategoryRuleEntity>()

    private lateinit var importer: SmsImporter

    @Before
    fun setup() {
        importer = SmsImporter(
            registry = ProviderParserRegistry(
                setOf(CbeSmsParser(), DashenSmsParser(), TelebirrSmsParser(), MpesaSmsParser())
            ),
            recordDao = recordDao(),
            writeRecordDao = writeRecordDao(),
            identifierDao = mockk {
                coEvery { findAllByProvider(any()) } answers { identifiers.filter { it.provider == firstArg() } }
            },
            writeIdentifierDao = mockk<WriteAccountExternalIdentifierDao> {
                val s = slot<AccountExternalIdentifierEntity>()
                coEvery { save(capture(s)) } answers {
                    identifiers.removeAll { it.id == s.captured.id }
                    identifiers += s.captured
                }
            },
            ruleDao = mockk<MerchantCategoryRuleDao> {
                coEvery { findByExactPattern(any()) } answers { rules.firstOrNull { it.merchantPattern == firstArg() } }
            },
            writeRuleDao = mockk<WriteMerchantCategoryRuleDao> {
                val s = slot<MerchantCategoryRuleEntity>()
                coEvery { save(capture(s)) } answers {
                    rules.removeAll { it.id == s.captured.id }
                    rules += s.captured
                }
            },
            accountRepository = mockk<AccountRepository> {
                val s = slot<Account>()
                coEvery { findAll() } answers { accounts.toList() }
                coEvery { findById(any()) } answers { accounts.firstOrNull { it.id.value == uuid(firstArg()) } }
                coEvery { findMaxOrderNum() } answers { accounts.maxOfOrNull { it.orderNum } ?: 0.0 }
                coEvery { save(capture(s)) } answers { accounts += s.captured }
            },
            categoryRepository = mockk<CategoryRepository> {
                val s = slot<Category>()
                coEvery { findAll() } answers { categories.toList() }
                coEvery { findById(any()) } answers { categories.firstOrNull { it.id.value == uuid(firstArg()) } }
                coEvery { findMaxOrderNum() } answers { categories.maxOfOrNull { it.orderNum } ?: 0.0 }
                coEvery { save(capture(s)) } answers { categories += s.captured }
            },
            transactionRepository = mockk<TransactionRepository> {
                val s = slot<Transaction>()
                coEvery { save(capture(s)) } answers { transactions[s.captured.id.value] = s.captured }
                coEvery { findById(any()) } answers { transactions[uuid(firstArg())] }
                coEvery { deleteById(any()) } answers { transactions.remove(uuid(firstArg())) }
            },
            accountBalanceUseCase = mockk<AccountBalanceUseCase> {
                coEvery { calculate(any<AccountId>()) } answers {
                    val balance = balanceOf(AccountId(uuid(firstArg())))
                    if (balance == 0.0) emptyMap() else mapOf(ETB to NonZeroDouble.unsafe(balance))
                }
            },
            dataObserver = DataObserver(),
        )
    }

    @Test
    fun `airtime is imported into an auto-created telebirr account and auto-categorized`() = runTest {
        val result = importer.import(sms(SmsFixtures.Telebirr.AIRTIME_RECHARGE), emptySet())

        result.shouldBeInstanceOf<SmsImporter.Result.Imported>()
        result.needsCategory shouldBe false
        accounts.map { it.name.value } shouldBe listOf("telebirr")
        categoryName(result.transaction.category) shouldBe "Airtime & Data"
        importer.countPending() shouldBe 0
    }

    @Test
    fun `the same SMS twice is imported once`() = runTest {
        importer.import(sms(SmsFixtures.Cbe.OUTGOING_TRANSFER, "CBE"), emptySet())
        importer.import(sms(SmsFixtures.Cbe.OUTGOING_TRANSFER, "CBE"), emptySet()) shouldBe SmsImporter.Result.Duplicate
        transactions.size shouldBe 1
    }

    @Test
    fun `each provider gets its own account, reused afterwards`() = runTest {
        importer.import(sms(SmsFixtures.Cbe.INCOMING_TRANSFER, "CBE"), emptySet())
        importer.import(sms(SmsFixtures.Cbe.INCOMING_SALARY, "CBE"), emptySet())
        importer.import(sms(SmsFixtures.Telebirr.PACKAGE_PURCHASE), emptySet())
        accounts.map { it.name.value }.sorted() shouldBe listOf("CBE", "telebirr")
    }

    @Test
    fun `money out of CBE and into telebirr within 10 minutes is one transfer, fee on the CBE side`() = runTest {
        importer.cashAccount()
        // The CBE SMS alone looks like an ATM withdrawal (round amount, fees, nobody named).
        val debit = importer.import(sms(SmsFixtures.Cbe.ATM_WITHDRAWAL, "CBE"), emptySet())
        (debit as SmsImporter.Result.Imported).transaction.shouldBeInstanceOf<Transfer>()

        val credit = importer.import(telebirrIn("4,000.00", "2026-08-06 13:04:00"), emptySet())
        credit as SmsImporter.Result.Imported
        credit.ownTransfer shouldBe SmsImporter.OwnTransfer("CBE", "telebirr", debit.recordId, credit.recordId)
        val transfer = transactions.values.single() as Transfer
        transfer.toAccount shouldBe account("telebirr")
        transfer.fromValue.amount.value shouldBe 4016.8.plusOrMinus(0.001)
        transfer.toValue.amount.value shouldBe 4000.0.plusOrMinus(0.001)
        transfer.title?.value shouldBe "To telebirr"
        balanceOf(account("Cash")) shouldBe 0.0
        balanceOf(account("CBE")) shouldBe (-4016.8).plusOrMinus(0.001)
        balanceOf(account("telebirr")) shouldBe 4000.0.plusOrMinus(0.001)
        importer.countPending() shouldBe 0
        // Fees are still counted once, on the CBE side.
        importer.feesByMonth().single().total shouldBe 16.8.plusOrMinus(0.001)
    }

    @Test
    fun `the credit may arrive first`() = runTest {
        importer.import(telebirrIn("4,000.00", "2026-08-06 12:58:00"), emptySet())
        val debit = importer.import(sms(SmsFixtures.Cbe.ATM_WITHDRAWAL, "CBE"), emptySet())
        (debit as SmsImporter.Result.Imported).ownTransfer?.to shouldBe "telebirr"
        transactions.values.single().shouldBeInstanceOf<Transfer>()
    }

    @Test
    fun `more than 10 minutes apart, or another amount, stays two transactions`() = runTest {
        importer.import(sms(SmsFixtures.Cbe.ATM_WITHDRAWAL, "CBE"), emptySet())
        importer.import(telebirrIn("4,000.00", "2026-08-06 13:11:00"), emptySet())
        importer.import(telebirrIn("3,999.00", "2026-08-06 13:02:00"), emptySet())
        transactions.values.filterIsInstance<Income>() shouldHaveSize 2
        transactions.values.filterIsInstance<Transfer>().single().toAccount shouldBe account("Cash")
    }

    @Test
    fun `Not a transfer splits it back, both waiting for a category`() = runTest {
        importer.import(sms(SmsFixtures.Cbe.ATM_WITHDRAWAL, "CBE"), emptySet())
        val credit = importer.import(telebirrIn("4,000.00", "2026-08-06 13:04:00"), emptySet())
        val pending = importer.splitOwnTransfer((credit as SmsImporter.Result.Imported).recordId)

        pending.map { it.isIncome }.sorted() shouldBe listOf(false, true)
        transactions.values.filterIsInstance<Transfer>() shouldHaveSize 0
        balanceOf(account("CBE")) shouldBe (-4016.8).plusOrMinus(0.001)
        balanceOf(account("telebirr")) shouldBe 4000.0.plusOrMinus(0.001)
    }

    @Test
    fun `a shop payment is never taken for an own transfer`() = runTest {
        // Same amount into Dashen 4 minutes before paying a shop from telebirr.
        val dashenIn = SmsFixtures.Dashen.INCOMING_FROM_CBE.replace("3,350.00", "3,331.00")
        importer.import(sms(dashenIn, "DashenBank"), emptySet())
        importer.import(sms(SmsFixtures.Telebirr.MERCHANT_PURCHASE), emptySet())
        transactions.values shouldHaveSize 2
        transactions.values.filterIsInstance<Transfer>() shouldHaveSize 0
    }

    @Test
    fun `a bank SMS in an unknown wording is reported, codes and chat are not`() = runTest {
        val unknown = "Dear Abebech\nYou have sent ETB 200.00 to a new wallet XYZ on 06/08/2026 13:00:00. " +
            "Thank you for using telebirr"
        importer.import(sms(unknown), emptySet()) shouldBe SmsImporter.Result.Unreadable(FinancialProvider.TELEBIRR)
        importer.import(sms(unknown), setOf(FinancialProvider.TELEBIRR)) shouldBe SmsImporter.Result.Skipped
        val code = "Your telebirr verification code is 123456. Do not share it. Amount ETB 0 paid"
        importer.import(sms(code), emptySet()) shouldBe SmsImporter.Result.Skipped
        importer.import(sms(SmsFixtures.NON_FINANCIAL, "0911000000"), emptySet()) shouldBe SmsImporter.Result.Skipped
        transactions.values shouldHaveSize 0
    }

    @Test
    fun `weekly summary is sent Sunday 19 00`() {
        val addis = java.time.ZoneId.of("Africa/Addis_Ababa")
        // Thursday 2026-12-17 10:00 Addis -> Sunday 2026-12-20 19:00 Addis.
        WeeklySummary.nextSundayEvening(Instant.parse("2026-12-17T07:00:00Z"), addis) shouldBe
            Instant.parse("2026-12-20T16:00:00Z")
        // Sunday after 19:00 -> next Sunday.
        WeeklySummary.nextSundayEvening(Instant.parse("2026-12-20T16:30:00Z"), addis) shouldBe
            Instant.parse("2026-12-27T16:00:00Z")
    }

    @Test
    fun `without remember, a category applies to that one transaction only`() = runTest {
        importer.import(sms(SmsFixtures.Telebirr.MERCHANT_PURCHASE), emptySet())
        importer.import(sms(purchaseWithRef("DGF0V1SRNB")), emptySet())
        importer.ensureCategories()
        val shopping = categories.first { it.name.value == "Shopping" }

        importer.categorize(importer.pending().first().recordId, shopping.id) shouldBe 1
        importer.pending() shouldHaveSize 1
        importer.pending().single().similar shouldBe 0
        transactions.values.count { it.category == shopping.id } shouldBe 1

        // Nothing learned: the next one there is asked again.
        val third = importer.import(sms(purchaseWithRef("DGF0V1SRNC")), emptySet())
        (third as SmsImporter.Result.Imported).needsCategory shouldBe true
    }

    @Test
    fun `skip leaves the other waiting transactions alone`() = runTest {
        importer.import(sms(SmsFixtures.Telebirr.MERCHANT_PURCHASE), emptySet())
        importer.import(sms(purchaseWithRef("DGF0V1SRNB")), emptySet())
        importer.skip(importer.pending().first().recordId)
        importer.pending() shouldHaveSize 1
    }

    @Test
    fun `a transfer is from a person, so remembering is not the default`() = runTest {
        importer.import(sms(SmsFixtures.Telebirr.TRANSFER), emptySet())
        importer.pending().single().apply {
            title shouldBe "To Etenesh Asefa"
            who shouldBe "Etenesh Asefa"
            isPerson shouldBe true
        }
    }

    @Test
    fun `telebirr transfer with double spaces keeps fee and VAT`() = runTest {
        val result = importer.import(sms(SmsFixtures.Telebirr.TRANSFER_DOUBLE_SPACES), emptySet())
        result as SmsImporter.Result.Imported
        result.parsed.amount.toDouble() shouldBe 1000.0
        result.parsed.fee?.toDouble() shouldBe 3.48
        result.parsed.vat?.toDouble() shouldBe 0.52
        result.parsed.balanceAfter?.toDouble() shouldBe 52.07
        result.parsed.transactionId shouldBe "DKP0A0AAAA"
        SmsImporter.totalOf(result.parsed).toDouble() shouldBe 1004.0
        result.transaction.title?.value shouldBe "To Etenesh Asefa"
        result.needsCategory shouldBe true
    }

    @Test
    fun `telebirr payment worded as Service Fee is imported as spending at the cinema`() = runTest {
        val result = importer.import(sms(SmsFixtures.Telebirr.MERCHANT_SERVICE_FEE), emptySet())
        result as SmsImporter.Result.Imported
        result.transaction.title?.value shouldBe "Alem Cinema Bole"
        result.needsCategory shouldBe false
        result.categoryName shouldBe "Entertainment"
    }

    @Test
    fun `unknown merchant is asked once, then remembered`() = runTest {
        val first = importer.import(sms(SmsFixtures.Telebirr.MERCHANT_PURCHASE), emptySet())
        val second = importer.import(sms(purchaseWithRef("DGF0V1SRNB")), emptySet())
        (first as SmsImporter.Result.Imported).needsCategory shouldBe true
        (second as SmsImporter.Result.Imported).needsCategory shouldBe true
        importer.pending() shouldHaveSize 2
        importer.pending().first().apply {
            who shouldBe "Klik Investment"
            isPerson shouldBe false
            similar shouldBe 1
        }

        importer.ensureCategories()
        val shopping = categories.first { it.name.value == "Shopping" }
        // "Always use this" categorizes both pending transactions from that merchant.
        importer.categorize(importer.pending().first().recordId, shopping.id, remember = true) shouldBe 2
        importer.pending() shouldHaveSize 0
        transactions.values.all { it.category == shopping.id } shouldBe true

        // ...and the next purchase there is categorized without asking.
        val third = importer.import(sms(purchaseWithRef("DGF0V1SRNC")), emptySet())
        (third as SmsImporter.Result.Imported).needsCategory shouldBe false
        third.transaction.category shouldBe shopping.id
    }

    @Test
    fun `ignored providers are skipped`() = runTest {
        val result = importer.import(
            sms(SmsFixtures.Cbe.INCOMING_TRANSFER, "CBE"),
            setOf(com.ivy.sms.model.FinancialProvider.CBE)
        )
        result shouldBe SmsImporter.Result.Skipped
        accounts shouldHaveSize 0
    }

    @Test
    fun `airtime received as a gift is not money and is skipped`() = runTest {
        importer.import(sms(SmsFixtures.Telebirr.AIRTIME_RECEIVED), emptySet()) shouldBe SmsImporter.Result.Skipped
    }

    @Test
    fun `setBalance makes the account match the bank`() = runTest {
        importer.import(sms(SmsFixtures.Cbe.OUTGOING_TRANSFER, "CBE"), emptySet()) // -470.61
        val cbe = importer.accountFor(com.ivy.sms.model.FinancialProvider.CBE)
        balanceOf(cbe) shouldBe (-470.61 plusOrMinus 0.001)

        importer.setBalance(cbe, target = 2478.43, time = Instant.EPOCH, title = "Opening balance")
        balanceOf(cbe) shouldBe (2478.43 plusOrMinus 0.001)

        // Already correct → nothing added.
        val count = transactions.size
        importer.setBalance(cbe, target = 2478.43, time = Instant.EPOCH, title = "Opening balance")
        transactions.size shouldBe count
    }

    @Test
    fun `cash account is created once`() = runTest {
        val a = importer.cashAccount()
        val b = importer.cashAccount()
        a shouldBe b
        accounts.map { it.name.value } shouldBe listOf("Cash")
    }

    @Test
    fun `ATM withdrawal moves money to Cash, fee leaves the bank, nothing to categorize`() = runTest {
        val body = SmsFixtures.Cbe.GENERIC_DEBIT + " ATM: CBE BOLE BRANCH"
        val result = importer.import(sms(body, "CBE"), emptySet())

        result.shouldBeInstanceOf<SmsImporter.Result.Imported>()
        result.needsCategory shouldBe false
        val transfer = result.transaction.shouldBeInstanceOf<Transfer>()
        transfer.title?.value shouldBe "Cash withdrawal"
        transfer.fromValue.amount.value shouldBe (1212.0 plusOrMinus 0.001)
        transfer.toValue.amount.value shouldBe (1200.0 plusOrMinus 0.001)
        val cbe = importer.accountFor(FinancialProvider.CBE)
        balanceOf(cbe) shouldBe (-1212.0 plusOrMinus 0.001)
        balanceOf(importer.cashAccount()) shouldBe (1200.0 plusOrMinus 0.001)
        importer.countPending() shouldBe 0
    }

    @Test
    fun `withdrawal wording is recognized, card payments and credits are not`() {
        val debit = registry().parse(sms(SmsFixtures.Cbe.GENERIC_DEBIT_VARIANT, "CBE"))!!
        val credit = registry().parse(sms(SmsFixtures.Cbe.INCOMING_TRANSFER, "CBE"))!!
        fun type(p: com.ivy.sms.model.ParsedFinancialTransaction, body: String) =
            SmsImporter.validate(p, body)?.type
        type(debit, "… at ATM 0042 Bole") shouldBe FinancialTransactionType.CASH_WITHDRAWAL
        type(debit, "Cash withdrawal of ETB 500") shouldBe FinancialTransactionType.CASH_WITHDRAWAL
        type(debit, "You have withdrawn ETB 500") shouldBe FinancialTransactionType.CASH_WITHDRAWAL
        type(debit, "You have cashed out ETB 500 at agent") shouldBe FinancialTransactionType.CASH_WITHDRAWAL
        type(debit, "Paid with your ATM card at Shoa") shouldBe debit.type
        type(debit, "Thank you for Banking with CBE!") shouldBe debit.type
        type(credit, "ATM deposit") shouldBe credit.type
    }

    @Test
    fun `a note in the SMS becomes the description and helps categorize`() = runTest {
        val body = SmsFixtures.Cbe.OUTGOING_TRANSFER + " Reason: lunch with Abel."
        val result = importer.import(sms(body, "CBE"), emptySet())

        result.shouldBeInstanceOf<SmsImporter.Result.Imported>()
        result.transaction.description?.value shouldBe "lunch with Abel · fees ETB 0.53 · VAT ETB 0.08"
        result.categoryName shouldBe "Food & Drinks"
        result.needsCategory shouldBe false
    }

    @Test
    fun `note extraction is cautious`() {
        SmsImporter.noteOf("... Remark: rent for May. Thank you") shouldBe "rent for May"
        SmsImporter.noteOf("... Narration - school fees; balance") shouldBe "school fees"
        SmsImporter.noteOf("Please note your balance is ETB 5") shouldBe null
        SmsImporter.noteOf(SmsFixtures.Cbe.OUTGOING_TRANSFER) shouldBe null
    }

    @Test
    fun `description is just the fee, no SMS clutter`() = runTest {
        val result = importer.import(sms(SmsFixtures.Cbe.OUTGOING_TRANSFER, "CBE"), emptySet())
        (result as SmsImporter.Result.Imported).transaction.description?.value shouldBe "fees ETB 0.53 · VAT ETB 0.08"
    }

    @Test
    fun `the user's note is saved, replaces an earlier note and can categorize`() = runTest {
        val result = importer.import(sms(SmsFixtures.Cbe.OUTGOING_TRANSFER, "CBE"), emptySet())
        result as SmsImporter.Result.Imported
        result.needsCategory shouldBe true

        importer.addNote(result.recordId, "  money for Degu ") shouldBe null
        transactions.getValue(result.transaction.id.value).description?.value shouldBe
            "money for Degu · fees ETB 0.53 · VAT ETB 0.08"
        importer.countPending() shouldBe 1

        importer.addNote(result.recordId, "taxi to Bole") shouldBe "Transport"
        val trn = transactions.getValue(result.transaction.id.value)
        trn.description?.value shouldBe "taxi to Bole · fees ETB 0.53 · VAT ETB 0.08"
        categoryName(trn.category) shouldBe "Transport"
        importer.countPending() shouldBe 0
        // A note never teaches the merchant rule: one person gets paid for many things.
        rules shouldHaveSize 0
    }

    @Test
    fun `categorize with a note saves both`() = runTest {
        val result = importer.import(sms(SmsFixtures.Telebirr.MERCHANT_PURCHASE), emptySet())
        result as SmsImporter.Result.Imported
        importer.ensureCategories()
        val shopping = categories.first { it.name.value == "Shopping" }
        importer.categorize(result.recordId, shopping.id, "new shoes") shouldBe 1
        val trn = transactions.getValue(result.transaction.id.value)
        trn.category shouldBe shopping.id
        trn.description?.value?.startsWith("new shoes") shouldBe true
    }

    @Test
    fun `real CBE ATM and branch withdrawals go to Cash with their fees itemized`() = runTest {
        val atm = importer.import(sms(SmsFixtures.Cbe.ATM_WITHDRAWAL, "CBE"), emptySet())
        val branch = importer.import(sms(SmsFixtures.Cbe.BRANCH_WITHDRAWAL, "CBE"), emptySet())

        val a = (atm as SmsImporter.Result.Imported).transaction.shouldBeInstanceOf<Transfer>()
        a.fromValue.amount.value shouldBe (4016.80 plusOrMinus 0.001)
        a.toValue.amount.value shouldBe (4000.0 plusOrMinus 0.001)
        a.description?.value shouldBe "fees ETB 14.70 · VAT ETB 2.10"
        val b = (branch as SmsImporter.Result.Imported).transaction.shouldBeInstanceOf<Transfer>()
        b.toValue.amount.value shouldBe (5000.0 plusOrMinus 0.001)
        b.description?.value shouldBe "fees ETB 10.00 · VAT ETB 1.50"

        balanceOf(importer.cashAccount()) shouldBe (9000.0 plusOrMinus 0.001)
        balanceOf(importer.accountFor(FinancialProvider.CBE)) shouldBe (-9028.30 plusOrMinus 0.001)
        importer.countPending() shouldBe 0
    }

    @Test
    fun `a Dashen withdrawal in the same format also goes to Cash`() = runTest {
        val result = importer.import(sms(SmsFixtures.Dashen.ASSUMED_ATM_WITHDRAWAL, "DashenBank"), emptySet())
        val transfer = (result as SmsImporter.Result.Imported).transaction.shouldBeInstanceOf<Transfer>()
        result.parsed.provider shouldBe FinancialProvider.DASHEN
        transfer.fromValue.amount.value shouldBe (2016.80 plusOrMinus 0.001)
        transfer.toValue.amount.value shouldBe (2000.0 plusOrMinus 0.001)
        transfer.description?.value shouldBe "fees ETB 14.70 · VAT ETB 2.10"
    }

    @Test
    fun `a bare debit with an odd amount or no fee is still asked about`() = runTest {
        val odd = SmsFixtures.Cbe.BRANCH_WITHDRAWAL.replace("5011.50", "4361.50")
        val result = importer.import(sms(odd, "CBE"), emptySet())
        (result as SmsImporter.Result.Imported).transaction.shouldBeInstanceOf<Expense>()
        result.needsCategory shouldBe true
    }

    @Test
    fun `fees and taxes are summed per month, separately from the amounts`() = runTest {
        importer.import(sms(SmsFixtures.Cbe.ATM_WITHDRAWAL, "CBE"), emptySet())
        importer.import(sms(SmsFixtures.Cbe.OUTGOING_TRANSFER, "CBE"), emptySet())
        importer.import(sms(SmsFixtures.Cbe.INCOMING_TRANSFER, "CBE"), emptySet())

        val month = importer.feesByMonth().single()
        month.month shouldBe java.time.YearMonth.of(2026, 8)
        month.serviceCharges shouldBe (14.50 plusOrMinus 0.001)
        month.vat shouldBe (2.18 plusOrMinus 0.001)
        month.disasterRecovery shouldBe (0.73 plusOrMinus 0.001)
        month.other shouldBe (0.0 plusOrMinus 0.001)
        month.total shouldBe (17.41 plusOrMinus 0.001)
        month.transactions shouldBe 2
    }

    @Test
    fun `a withdrawal can be undone, and a debit can be marked as one`() = runTest {
        val result = importer.import(sms(SmsFixtures.Cbe.ATM_WITHDRAWAL, "CBE"), emptySet())
        result as SmsImporter.Result.Imported
        val cbe = importer.accountFor(FinancialProvider.CBE)

        val pending = importer.undoCashWithdrawal(result.recordId)!!
        pending.title shouldBe "Payment"
        pending.amount shouldBe (4016.80 plusOrMinus 0.001)
        transactions.getValue(result.transaction.id.value).shouldBeInstanceOf<Expense>()
        balanceOf(importer.cashAccount()) shouldBe (0.0 plusOrMinus 0.001)
        balanceOf(cbe) shouldBe (-4016.80 plusOrMinus 0.001)
        importer.countPending() shouldBe 1

        importer.markCashWithdrawal(result.recordId) shouldBe true
        transactions.getValue(result.transaction.id.value).shouldBeInstanceOf<Transfer>()
        balanceOf(importer.cashAccount()) shouldBe (4000.0 plusOrMinus 0.001)
        balanceOf(cbe) shouldBe (-4016.80 plusOrMinus 0.001)
        importer.countPending() shouldBe 0
    }

    private fun registry() = ProviderParserRegistry(
        setOf(CbeSmsParser(), DashenSmsParser(), TelebirrSmsParser(), MpesaSmsParser())
    )

    private fun balanceOf(account: AccountId): Double = transactions.values.sumOf {
        when {
            it is Income && it.account == account -> it.value.amount.value
            it is Expense && it.account == account -> -it.value.amount.value
            it is Transfer && it.fromAccount == account -> -it.fromValue.amount.value
            it is Transfer && it.toAccount == account -> it.toValue.amount.value
            else -> 0.0
        }
    }

    private fun purchaseWithRef(ref: String) = SmsFixtures.Telebirr.MERCHANT_PURCHASE.replace("DGF0V1SRNA", ref)

    private fun categoryName(id: CategoryId?) = categories.firstOrNull { it.id == id }?.name?.value

    /** telebirr money in from a bank, [addis] like "2026-08-06 13:04:00" (Addis Ababa time). */
    private fun telebirrIn(amount: String, addis: String) = SmsMessage(
        sender = "127",
        body = "Dear Abebech,\nYou have received ETB $amount by transaction number " +
            "DGS0${addis.filter { it.isDigit() }.takeLast(6)} " +
            "on $addis from Commercial Bank of Ethiopia to your telebirr Account 251900000000 - Abebech. " +
            "Your current balance is ETB 4,018.05.",
        receivedAt = Instant.parse("2026-08-06T10:20:00Z"),
    )

    private fun account(name: String): AccountId = accounts.first { it.name.value == name }.id

    private fun sms(body: String, sender: String = "127") =
        SmsMessage(sender = sender, body = body, receivedAt = Instant.parse("2026-08-06T10:00:00Z"))

    private fun recordDao() = mockk<SmsImportRecordDao> {
        coEvery { findByDedupKey(any()) } answers { records.values.firstOrNull { it.dedupKey == firstArg() } }
        coEvery { findById(any()) } answers { records[firstArg()] }
        coEvery { findAll() } answers { records.values.toList() }
        coEvery { findAllByStatus(any()) } answers { records.values.filter { it.status == firstArg() } }
        coEvery { countByStatus(any()) } answers { records.values.count { it.status == firstArg() }.toLong() }
        coEvery { findLatestByProvider(any()) } answers {
            records.values.filter { it.provider == firstArg() }.maxByOrNull { it.smsReceivedAt }
        }
    }

    private fun writeRecordDao() = mockk<WriteSmsImportRecordDao> {
        val s = slot<SmsImportRecordEntity>()
        coEvery { save(capture(s)) } answers { records[s.captured.id] = s.captured }
        coEvery { updateStatus(any(), any()) } answers {
            val id = firstArg<UUID>()
            records[id]?.let { records[id] = it.copy(status = secondArg()) }
        }
        coEvery { updateTransactionAndStatus(any(), any(), any()) } answers {
            val id = firstArg<UUID>()
            records[id]?.let { records[id] = it.copy(importedTransactionId = secondArg(), status = thirdArg()) }
        }
    }

    /** mockk hands value-class arguments over unwrapped. */
    private fun uuid(arg: Any): UUID = when (arg) {
        is UUID -> arg
        is AccountId -> arg.value
        is CategoryId -> arg.value
        is TransactionId -> arg.value
        else -> error("unexpected $arg")
    }

    private companion object {
        val ETB = AssetCode.unsafe("ETB")
    }
}
