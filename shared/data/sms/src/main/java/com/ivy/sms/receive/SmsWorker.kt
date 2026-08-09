package com.ivy.sms.receive

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.ivy.sms.ingest.SmsIngestionCoordinator
import com.ivy.sms.model.SmsMessage
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import timber.log.Timber
import java.time.Instant

/**
 * One-shot WorkManager worker that runs the full SMS ingestion pipeline for a
 * single message on IO. Fully offline (no network constraint).
 */
@HiltWorker
class SmsWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val coordinator: SmsIngestionCoordinator,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val sender = inputData.getString(KEY_SENDER) ?: return Result.success()
        val body = inputData.getString(KEY_BODY) ?: return Result.success()
        val timestamp = inputData.getLong(KEY_TIMESTAMP, System.currentTimeMillis())

        return try {
            val message = SmsMessage(
                sender = sender,
                body = body,
                receivedAt = Instant.ofEpochMilli(timestamp),
            )
            val result = coordinator.process(message)
            Timber.d("SMS ingestion result: ${result::class.simpleName}")
            Result.success()
        } catch (t: Throwable) {
            Timber.w(t, "SMS ingestion failed (sender redacted)")
            // Retry once on transient failure, then give up — never crash.
            if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.failure()
        }
    }

    companion object {
        const val KEY_SENDER = "sender"
        const val KEY_BODY = "body"
        const val KEY_TIMESTAMP = "timestamp"
        private const val MAX_ATTEMPTS = 2
    }
}
