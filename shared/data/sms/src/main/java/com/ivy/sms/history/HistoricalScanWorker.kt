package com.ivy.sms.history

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.ivy.sms.receive.SmsIngestionEnabledProvider
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import timber.log.Timber

/**
 * One-shot WorkManager worker that runs the historical SMS inbox scan on IO.
 * Persisted by WorkManager across process death, so a scan interrupted by the
 * app being closed is retried. Fully offline.
 *
 * The scan is idempotent (see [HistoricalSmsScanner]), so retry never creates
 * duplicate transactions.
 */
@HiltWorker
class HistoricalScanWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val scanner: HistoricalSmsScanner,
    private val enabledProvider: SmsIngestionEnabledProvider,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        // Safety guard: never scan if the user has disabled SMS ingestion.
        if (!enabledProvider.isEnabledAsync()) return Result.success()
        return try {
            val result = scanner.scanInbox()
            Timber.d("historical scan worker done: imported=${result.imported}")
            Result.success()
        } catch (t: Throwable) {
            Timber.w(t, "historical scan failed")
            if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.failure()
        }
    }

    companion object {
        const val UNIQUE_WORK_NAME = "ivy_sms_historical_scan"
        private const val MAX_ATTEMPTS = 3
    }
}
