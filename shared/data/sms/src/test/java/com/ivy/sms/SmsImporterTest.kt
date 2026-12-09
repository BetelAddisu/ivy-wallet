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
import com.ivy.data.model.primitive.AssetCode
import com.ivy.data.model.primitive.NonZeroDouble
import com.ivy.data.repository.AccountRepository
import com.ivy.data.repository.CategoryRepository
import com.ivy.data.repository.TransactionRepository
import com.ivy.domain.usecase.account.AccountBalanceUseCase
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
    fun `unknown merchant is asked once, then remembered`() = runTest {
        val first = importer.import(sms(SmsFixtures.Telebirr.MERCHANT_PURCHASE), emptySet())
        val second = importer.import(sms(purchaseWithRef("DGF0V1SRNB")), emptySet())
        (first as SmsImporter.Result.Imported).needsCategory shouldBe true
        (second as SmsImporter.Result.Imported).needsCategory shouldBe true
        importer.pending() shouldHaveSize 2

        importer.ensureCategories()
        val shopping = categories.first { it.name.value == "Shopping" }
        // One answer categorizes both pending transactions from that merchant.
        importer.categorize(importer.pending().first().recordId, shopping.id) shouldBe 2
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

    private fun balanceOf(account: AccountId): Double = transactions.values.sumOf {
        when {
            it is Income && it.account == account -> it.value.amount.value
            it is Expense && it.account == account -> -it.value.amount.value
            else -> 0.0
        }
    }

    private fun purchaseWithRef(ref: String) = SmsFixtures.Telebirr.MERCHANT_PURCHASE.replace("DGF0V1SRNA", ref)

    private fun categoryName(id: CategoryId?) = categories.firstOrNull { it.id == id }?.name?.value

    private fun sms(body: String, sender: String = "127") =
        SmsMessage(sender = sender, body = body, receivedAt = Instant.parse("2026-08-06T10:00:00Z"))

    private fun recordDao() = mockk<SmsImportRecordDao> {
        coEvery { findByDedupKey(any()) } answers { records.values.firstOrNull { it.dedupKey == firstArg() } }
        coEvery { findById(any()) } answers { records[firstArg()] }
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
