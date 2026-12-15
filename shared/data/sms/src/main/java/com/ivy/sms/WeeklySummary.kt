package com.ivy.sms

import com.ivy.data.db.sms.SmsImportRecordDao
import com.ivy.data.model.Expense
import com.ivy.data.model.Income
import com.ivy.data.model.Transaction
import com.ivy.data.repository.CategoryRepository
import com.ivy.data.repository.TransactionRepository
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import javax.inject.Inject

/**
 * The Sunday-evening notification: what the last 7 days cost, the biggest
 * categories, money in, bank fees & taxes, and how many still need a category.
 * Moves between accounts (cash withdrawals, own transfers) and Ivy's own
 * corrections (opening balance, balance sync) are not spending.
 */
class WeeklySummary @Inject constructor(
    private val transactionRepository: TransactionRepository,
    private val categoryRepository: CategoryRepository,
    private val recordDao: SmsImportRecordDao,
) {

    data class Week(
        val spent: Double,
        val earned: Double,
        /** Up to three categories, biggest first. */
        val top: List<Pair<String, Double>>,
        val fees: Double,
        val waiting: Long,
    )

    /** @return null when nothing happened that week. */
    suspend fun lastWeek(now: Instant): Week? {
        val start = now.minus(WEEK)
        val trns = transactionRepository.findAllBetween(start, now).filterNot(::isCorrection)
        val expenses = trns.filterIsInstance<Expense>()
        val income = trns.filterIsInstance<Income>()
        if (expenses.isEmpty() && income.isEmpty()) return null
        val names = categoryRepository.findAll().associate { it.id to it.name.value }
        val top = expenses
            .groupBy { names[it.category] ?: NO_CATEGORY }
            .mapValues { (_, list) -> list.sumOf { it.value.amount.value } }
            .entries.sortedByDescending { it.value }
            .take(TOP)
            .map { it.key to it.value }
        val records = recordDao.findAll().filter { it.smsReceivedAt in start..now }
        return Week(
            spent = expenses.sumOf { it.value.amount.value },
            earned = income.sumOf { it.value.amount.value },
            top = top,
            fees = records.sumOf { r -> ((r.totalAmount ?: r.amount) - r.amount).coerceAtLeast(0.0) },
            waiting = recordDao.countByStatus(SmsImporter.STATUS_NEEDS_CATEGORY),
        )
    }

    private fun isCorrection(trn: Transaction): Boolean {
        val title = trn.title?.value.orEmpty()
        return Corrections.any { title.startsWith(it) }
    }

    companion object {
        private val WEEK: Duration = Duration.ofDays(7)
        private const val TOP = 3
        private const val NO_CATEGORY = "No category"
        private val Corrections = listOf("Opening balance", "Cash on hand", "Balance sync")
        private val SUMMARY_TIME: LocalTime = LocalTime.of(19, 0)

        /** The next Sunday 19:00 in [zone] after [now]. */
        fun nextSundayEvening(now: Instant, zone: ZoneId): Instant {
            val local = now.atZone(zone)
            val thisSunday = local.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY)).with(SUMMARY_TIME)
            val next = if (thisSunday.isAfter(local)) thisSunday else thisSunday.plusWeeks(1)
            return next.toInstant()
        }
    }
}
