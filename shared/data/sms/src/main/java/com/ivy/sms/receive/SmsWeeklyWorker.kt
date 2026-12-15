package com.ivy.sms.receive

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.ivy.sms.SmsNotifier
import com.ivy.sms.SmsSettings
import com.ivy.sms.WeeklySummary
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import timber.log.Timber
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/** Posts the weekly summary (Sunday 19:00) while automatic SMS tracking is on. */
@HiltWorker
class SmsWeeklyWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val summary: WeeklySummary,
    private val settings: SmsSettings,
    private val notifier: SmsNotifier,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        if (!settings.enabled) return Result.success()
        return try {
            summary.lastWeek(Instant.now())?.let(notifier::weekly)
            Result.success()
        } catch (e: Exception) {
            Timber.w(e, "Weekly summary failed")
            Result.failure()
        }
    }

    companion object {
        private const val WORK_NAME = "sms_weekly_summary"
        private const val DAYS_PER_WEEK = 7L

        /** Idempotent: keeps an existing schedule. */
        fun schedule(context: Context, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()) {
            val delay = Duration.between(now, WeeklySummary.nextSundayEvening(now, zone))
            val request = PeriodicWorkRequestBuilder<SmsWeeklyWorker>(DAYS_PER_WEEK, TimeUnit.DAYS)
                .setInitialDelay(delay.toMillis(), TimeUnit.MILLISECONDS)
                .build()
            try {
                WorkManager.getInstance(context)
                    .enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
            } catch (e: IllegalStateException) {
                // WorkManager not initialized (unit tests).
                Timber.w(e, "Weekly summary not scheduled")
            }
        }
    }
}
