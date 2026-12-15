package com.ivy.wallet.sms

import com.ivy.sms.model.FinancialProvider
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.random.Random

/** One SMS as the phone's inbox stores it. */
data class FakeSms(val sender: String, val body: String, val receivedAt: Instant)

/** A bank SMS plus what it really did to the account. */
data class BankEvent(
    val sms: FakeSms,
    val provider: FinancialProvider,
    /** + money in, − money out, fees included. */
    val signedTotal: BigDecimal,
    /** The balance printed in the SMS, if any. */
    val statedBalance: BigDecimal?,
    /** The real balance after this transaction. */
    val trueBalance: BigDecimal,
    /** Expected auto-category; null = the app should ask (unless it's an ATM withdrawal). */
    val category: String?,
    /** ATM withdrawals: what reached the user's pocket (the fee did not). */
    val toCash: BigDecimal?,
) {
    val asksCategory: Boolean get() = category == null && toCash == null
}

class SmsCorpus(
    /** Bank SMS inside the 180-day scan window, oldest first. */
    val events: List<BankEvent>,
    /** Bank SMS older than the scan window: must not be imported. */
    val tooOld: List<FakeSms>,
    /** SMS that must never become a transaction. */
    val noise: List<FakeSms>,
) {
    val inbox: List<FakeSms> = (events.map { it.sms } + tooOld + noise).sortedBy { it.receivedAt }

    fun trueBalance(provider: FinancialProvider): BigDecimal =
        events.last { it.provider == provider }.trueBalance

    fun eventsOf(provider: FinancialProvider): List<BankEvent> = events.filter { it.provider == provider }

    /** The real balance just before [time]. */
    fun balanceAt(provider: FinancialProvider, time: Instant): BigDecimal =
        events.last { it.provider == provider && it.sms.receivedAt < time }.trueBalance
}

/**
 * Generates ~6 months of realistic Ethiopian bank SMS whose stated balances
 * add up exactly (fees included), from the real message templates in
 * `SmsFixtures`, plus spam, OTPs and spoofed messages.
 */
// Long, flat message templates read best as they are.
@Suppress("MagicNumber", "TooManyFunctions", "LongMethod")
class SmsCorpusGenerator(private val now: Instant, seed: Int = 42) {

    private val random = Random(seed)
    private val balances = mutableMapOf(
        FinancialProvider.CBE to money("5000.00"),
        FinancialProvider.TELEBIRR to money("300.00"),
        FinancialProvider.DASHEN to money("1200.00"),
        FinancialProvider.MPESA to money("150.00"),
    )
    private val events = mutableListOf<BankEvent>()
    private val usedRefs = mutableSetOf<String>()

    fun generate(count: Int = 380): SmsCorpus {
        val start = now.minus(Duration.ofDays(172))
        var nextSalary = start.plus(Duration.ofDays(3))
        repeat(count) { i ->
            val t = start.plus(Duration.ofHours(10L * i)).plusSeconds(random.nextLong(0, 7200))
            if (t >= nextSalary) {
                cbeSalary(t)
                nextSalary = nextSalary.plus(Duration.ofDays(30))
            } else {
                val roll = random.nextInt(100)
                when {
                    roll < 30 -> cbe(t)
                    roll < 70 -> telebirr(t)
                    roll < 85 -> dashen(t)
                    else -> mpesa(t)
                }
            }
        }
        return SmsCorpus(events.toList(), tooOld(), noise(start))
    }

    // region CBE (no date in the SMS: the received time is used)
    private fun cbeSalary(t: Instant) {
        val a = money("15000.00")
        val bal = credit(FinancialProvider.CBE, a)
        add(
            t,
            "CBE",
            FinancialProvider.CBE,
            a,
            bal,
            "Salary",
            "Dear Miss Betel your Account 1**1964 has been credited by MEKANISA MAZORIYA " +
                "PAYROL with ETB ${plain(a)}. Your Current Balance is ETB ${plain(bal)}. Thank you for " +
                "Banking with CBE!"
        )
    }

    private fun cbe(t: Instant) {
        val p = FinancialProvider.CBE
        // Not enough for the biggest debit (3000 + fees): payday instead.
        if (balances.getValue(p) < money("3100.00")) return cbeSalary(t)
        when (random.nextInt(5)) {
            4 -> cbeAtm(t)
            0 -> {
                val a = amount(200, 3000)
                val bal = credit(p, a)
                add(
                    t,
                    "CBE",
                    p,
                    a,
                    bal,
                    null,
                    "Dear Bethel Addisu Bitew You have received ETB ${plain(a)} from account " +
                        "1**6745 (Etenesh Assefa Adinew) to your account 1**1964. " +
                        "Your current balance is ETB${comma(bal)}. Thanks for Banking with CBE."
                )
            }
            1 -> {
                val a = amount(100, 2000)
                val total = a + money("0.61")
                val bal = debit(p, total)
                add(
                    t,
                    "CBE",
                    p,
                    total.negate(),
                    bal,
                    null,
                    "Dear  Bethel Addisu Bitew You have successfully transferred ETB${plain(a)} from account " +
                        "1**1964 to account 1**9775 (Degu Fentahun Zeleke). Service charge of ETB 0.50 " +
                        "and VAT(15%) of ETB0.08 and Disaster Recovery(5%) of 0.03 with total of " +
                        "ETB${plain(total)} .Your current balance is ETB${comma(bal)}."
                )
            }
            2 -> {
                val a = amount(50, 1500)
                val bal = debit(p, a)
                add(
                    t,
                    "CBE",
                    p,
                    a.negate(),
                    bal,
                    null,
                    "Dear Miss Betel your Account 1****1964 has been debited with ETB ${plain(a)}. " +
                        "Your Current Balance is ETB ${plain(bal)}. Thank you for Banking with CBE!."
                )
            }
            else -> {
                val a = amount(500, 3000)
                val total = a + money("12.00")
                val bal = debit(p, total)
                add(
                    t,
                    "CBE",
                    p,
                    total.negate(),
                    bal,
                    null,
                    "Dear Bethel Addisu Bitew A debit transaction of ETB ${plain(a)}. has occurred on " +
                        "your account 1**1964. Service charge of ETB 10.00 and VAT(15%) of ETB1.50 " +
                        "and Disaster Recovery(5%) of 0.50 with total of ETB${plain(total)} .Your current " +
                        "balance is ETB${comma(bal)}."
                )
            }
        }
    }

    /** The real CBE formats: the stated amount already includes the fees. */
    private fun cbeAtm(t: Instant) {
        val p = FinancialProvider.CBE
        val atm = random.nextBoolean()
        val a = money(listOf("500.00", "1000.00", "2000.00", "3000.00").random(random))
        val total = a + if (atm) money("16.80") else money("11.50")
        val bal = debit(p, total)
        val body = if (atm) {
            "Dear Miss Betel your Account 1****1964 has been debited with ETB " +
                "${total.stripTrailingZeros().toPlainString()} including Service charge ETB14.00ETB0.70 and " +
                "VAT(15%) ETB2.10. Your Current Balance is ETB ${plain(bal)}. Thank you for Banking with CBE!. " +
                "For feedback https://shorturl.at/auUX0"
        } else {
            "Dear Miss Betel your Account 1****1964 has been debited with ETB ${plain(total)} including " +
                "Service charge 10.00 and VAT(15%) 1.50. Your Current Balance is ETB ${plain(bal)}. " +
                "Thank you for Banking with CBE!. For feedback https://shorturl.at/auUX0"
        }
        add(t, "CBE", p, total.negate(), bal, null, body, toCash = a)
    }
    // endregion

    // region telebirr (sender "127", Addis Ababa time in the SMS)
    private data class Merchant(val till: String, val name: String, val category: String?, val purpose: String)

    private val merchants = listOf(
        Merchant("514965", "KLIK INVESTMENT PLC", null, "goods purchased"),
        Merchant("220311", "SHOA SUPERMARKET", "Groceries", "goods purchased"),
        Merchant("118822", "KALDI COFFEE", "Food & Drinks", "goods purchased"),
        Merchant("330045", "GISHEN PHARMACY", "Health", "goods purchased"),
        Merchant("442210", "FERES RIDE", "Transport", "goods purchased"),
        // Real wording seen on a cinema payment.
        Merchant("515600", "HAILE AND ALEM INTERNATIONAL PLC ALEM CINEMA BOLE", "Entertainment", "Service Fee"),
    )

    private fun telebirr(t: Instant) {
        val p = FinancialProvider.TELEBIRR
        val roll = random.nextInt(6)
        if (roll == 0 || balances.getValue(p) < money("60.00")) return telebirrIncoming(t)
        when (roll) {
            1 -> {
                val a = money(listOf("5.00", "10.00", "25.00", "50.00").random(random))
                val bal = debit(p, a)
                add(
                    t,
                    "127",
                    p,
                    a.negate(),
                    bal,
                    "Airtime & Data",
                    "Dear Betel\nYou have paid ETB ${plain(a)} for package Daily Internet Package 120 MB " +
                        "purchase made for 941147708 on ${addis(t)}. Your transaction number " +
                        "is ${ref("DH")}. Your current balance is ETB ${comma(bal)}."
                )
            }
            2 -> {
                val m = merchants.random(random)
                val a = amount(20, minOf(1500, balances.getValue(p).toInt() - 1))
                val bal = debit(p, a)
                add(
                    t,
                    "127",
                    p,
                    a.negate(),
                    bal,
                    m.category,
                    "Dear Betel\nYou have paid ETB ${comma(a)} for ${m.purpose} from ${m.till} - " +
                        "${m.name} on ${addis(t)}. Your transaction number is " +
                        "${ref("DG")}. Your current balance is ETB ${comma(bal)}."
                )
            }
            3 -> {
                val a = amount(10, minOf(800, balances.getValue(p).toInt() - 3))
                val total = a + money("2.00")
                val bal = debit(p, total)
                add(
                    t,
                    "127",
                    p,
                    total.negate(),
                    bal,
                    null,
                    "Dear Betel \nYou have transferred ETB ${plain(a)} to etenesh asefa (2519****7979) " +
                        "on ${addis(t)}. Your transaction number is ${ref("DH")}. The service " +
                        "fee is ETB 1.74 and 15% VAT on the service fee is ETB 0.26. Your current " +
                        "E-Money Account balance is ETB ${comma(bal)}."
                )
            }
            else -> {
                // No balance in this SMS: the next one with a balance must still add up.
                val a = money(listOf("5.00", "10.00", "15.00").random(random))
                val bal = debit(p, a)
                add(
                    t,
                    "127",
                    p,
                    a.negate(),
                    null,
                    "Airtime & Data",
                    "Dear Betel\nYou have recharged ETB ${plain(a)} airtime for 956818188 on " +
                        "${addis(t)}. Your transaction number is ${ref("DH")}.",
                    trueBalance = bal,
                )
            }
        }
    }

    private fun telebirrIncoming(t: Instant) {
        val p = FinancialProvider.TELEBIRR
        val a = amount(200, 2000)
        val bal = credit(p, a)
        add(
            t,
            "127",
            p,
            a,
            bal,
            null,
            "Dear Betel,\nYou have received ETB ${plain(a)} by transaction number ${ref("DGS")} " +
                "on ${ISO.format(t)} from Commercial Bank of Ethiopia to your telebirr " +
                "Account 251941147708 - Betel Addisu Bitew. Your current balance is ETB ${comma(bal)}."
        )
    }
    // endregion

    // region Dashen
    private fun dashen(t: Instant) {
        val p = FinancialProvider.DASHEN
        val roll = random.nextInt(3)
        if (roll == 0 || balances.getValue(p) < money("700.00")) {
            val a = amount(500, 4000)
            val bal = credit(p, a)
            add(
                t,
                "DashenBank",
                p,
                a,
                bal,
                null,
                "Dear, Betel Your Account '5387**011' has been credited with ETB ${comma(a)} " +
                    "from Other Bank (CBE) on ${DASHEN_12H.format(t)}. your current balance " +
                    "is ETB ${comma(bal)}."
            )
        } else if (roll == 1) {
            val a = amount(100, 600)
            val total = a + money("6.00")
            val bal = debit(p, total)
            add(
                t,
                "DashenBank",
                p,
                total.negate(),
                bal,
                null,
                "Dear Betel, you have successfully transferred ETB ${comma(a)} from your account " +
                    "5387**011 to Betel Addisu Bitew tele birr account +251941147708 on " +
                    "${DASHEN_ISO.format(t)} with transaction reference ${dashenRef()}. " +
                    "The service charge is ETB 5, VAT (15%) ETB 0.75 and DRRF (5%) ETB 0.25. " +
                    "Your current balance is ETB ${comma(bal)}."
            )
        } else if (random.nextInt(4) == 0) {
            // Assumed: Dashen words withdrawals like CBE (no real sample yet).
            val a = money(listOf("300.00", "500.00").random(random))
            val total = a + money("16.80")
            val bal = debit(p, total)
            add(
                t,
                "DashenBank",
                p,
                total.negate(),
                bal,
                null,
                "Dear Customer, your account 5387****011 has been debited with ETB " +
                    "${total.stripTrailingZeros().toPlainString()} including Service charge ETB14.00ETB0.70 and " +
                    "VAT(15%) ETB2.10. Your current balance is ETB ${comma(bal)}.",
                toCash = a,
            )
        } else {
            val a = amount(100, 600)
            val total = a + money("19.20")
            val bal = debit(p, total)
            add(
                t,
                "DashenBank",
                p,
                total.negate(),
                bal,
                null,
                "Dear Customer, your account 5387****011 has been debited with ETB ${comma(a)} " +
                    "on ${DASHEN_ISO.format(t)}. A service fee of ETB 16, VAT of ETB 2.4 and " +
                    "DRRF fee of ETB 0.8 have been applied. Your current balance is ETB ${comma(bal)}."
            )
        }
    }
    // endregion

    // region M-PESA (Amharic, never states a balance)
    private fun mpesa(t: Instant) {
        val p = FinancialProvider.MPESA
        if (random.nextBoolean() || balances.getValue(p) < money("20.00")) {
            val a = amount(100, 500)
            val bal = credit(p, a)
            add(
                t,
                "MPESA",
                p,
                a,
                null,
                null,
                "ውድ Etinesh፣ ${plain(a)} ብር ከ Commercial Bank Of Ethiopia-B2C - ከ Bethel Addisu " +
                    "በ ${MPESA_DATE.format(t)} በ ${MPESA_TIME.format(t)} ላይ ተቀብለዋል።",
                trueBalance = bal,
            )
        } else {
            val a = money(listOf("4.00", "5.00", "10.00").random(random))
            val bal = debit(p, a)
            add(
                t,
                "MPESA",
                p,
                a.negate(),
                null,
                "Airtime & Data",
                "ውድ Etinesh፣ የ${plain(a)} ብር የአየር ሰዓት ለራስዎ ስልክ ገዝተዋል። " +
                    "የገንዘብ ዝውውር መለያ ቁጥር ${ref("UGI")} ነው።",
                trueBalance = bal,
            )
        }
    }
    // endregion

    private fun tooOld(): List<FakeSms> = listOf(
        FakeSms(
            "CBE",
            "Dear Bethel Addisu Bitew You have received ETB 1000.00 from account " +
                "1**6745 (Etenesh Assefa Adinew) to your account 1**1964. " +
                "Your current balance is ETB5,000.00. Thanks for Banking with CBE.",
            now.minus(Duration.ofDays(200)),
        )
    )

    private fun noise(start: Instant): List<FakeSms> {
        val bodies = listOf(
            "+251911000111" to "Hey, are we still on for lunch at 1pm? Let me know!",
            "Google" to "G-482913 is your Google verification code.",
            "CBE" to "Your CBE Birr OTP is 553201. Do not share it with anyone.",
            "ethio telecom" to "Dear customer, enjoy 50% bonus on all packages this weekend! " +
                "Dial *999#. ethio telecom",
            "+251922333444" to "Dear Customer your account has been debited with ETB 500.00. " +
                "Your balance is ETB 1,000.00.",
            "CBE" to "Dear Bethel A debit transaction of ETB 0.00 has occurred on your account " +
                "1**1964. Your current balance is ETB2,749.04. Thanks for Banking with CBE.",
            "CBE" to "Dear Bethel A debit transaction of ETB 999999999999.00 has occurred on your " +
                "account 1**1964. Your current balance is ETB2,749.04. Thanks for Banking with CBE.",
            "CBE" to "Dear Customer a debit transaction has occurred. Thanks for Banking with CBE.",
            "127" to "Dear Customer\nYou have received ETB 5.00 airtime from 251941147708 on " +
                "06/08/2026 13:34:09. Your transaction number is DH60KHUWLK.\n" +
                "Thank you for using telebirr\nethio telecom",
            "+251933000999" to "ውድ ደንበኛ፣ ነገ ስብሰባ አለ። እባክዎ በሰዓቱ ይድረሱ።",
        )
        return bodies.mapIndexed { i, (sender, body) ->
            FakeSms(sender, body, start.plus(Duration.ofDays(5L + i * 15L)).plusSeconds(1234))
        }
    }

    // region helpers
    @Suppress("LongParameterList")
    private fun add(
        t: Instant,
        sender: String,
        provider: FinancialProvider,
        signed: BigDecimal,
        stated: BigDecimal?,
        category: String?,
        body: String,
        trueBalance: BigDecimal = stated ?: error("true balance needed"),
        toCash: BigDecimal? = null,
    ) {
        // The SMS arrives a few seconds after the transaction.
        val sms = FakeSms(sender, body, t.plusSeconds(5))
        events += BankEvent(sms, provider, signed, stated, trueBalance, category, toCash)
    }

    private fun credit(p: FinancialProvider, a: BigDecimal): BigDecimal =
        (balances.getValue(p) + a).also { balances[p] = it }

    private fun debit(p: FinancialProvider, a: BigDecimal): BigDecimal =
        (balances.getValue(p) - a).also { balances[p] = it }

    private fun amount(min: Int, max: Int): BigDecimal =
        BigDecimal.valueOf(random.nextLong(min * 100L, maxOf(min + 1, max) * 100L), 2)

    private fun ref(prefix: String): String {
        val chars = "ABCDEFGHJKLMNPQRSTUVWXYZ0123456789"
        while (true) {
            val r = prefix + random.nextInt(10) + (1..7).map { chars.random(random) }.joinToString("")
            if (usedRefs.add(r)) return r
        }
    }

    private fun dashenRef(): String {
        while (true) {
            val r = "387LTWS" + random.nextInt(1_000_000, 9_999_999) + "Wl"
            if (usedRefs.add(r)) return r
        }
    }

    private fun addis(t: Instant): String = TELEBIRR_DATE.format(t)
    // endregion

    companion object {
        private val ADDIS = ZoneId.of("Africa/Addis_Ababa")
        private val TELEBIRR_DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss").withZone(ADDIS)
        private val ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ADDIS)
        private val DASHEN_12H = DateTimeFormatter.ofPattern("dd/MM/yyyy 'at' hh:mm:ss a", Locale.US).withZone(ADDIS)
        private val DASHEN_ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd 'at' HH:mm:ss").withZone(ADDIS)
        private val MPESA_DATE = DateTimeFormatter.ofPattern("d/M/yy").withZone(ADDIS)
        private val MPESA_TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.US).withZone(ADDIS)

        fun money(s: String): BigDecimal = BigDecimal(s).setScale(2, RoundingMode.HALF_UP)
        fun plain(b: BigDecimal): String = b.setScale(2, RoundingMode.HALF_UP).toPlainString()
        fun comma(b: BigDecimal): String = String.format(Locale.US, "%,.2f", b)
    }
}
