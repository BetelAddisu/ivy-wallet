package com.ivy.sms.receive

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.ivy.data.model.getFromAccount
import com.ivy.sms.SmsImporter
import com.ivy.sms.SmsNotifier
import com.ivy.sms.SmsSettings
import com.ivy.sms.model.SmsMessage
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import timber.log.Timber
import java.time.Instant

/**
 * Imports one incoming SMS. When the SMS states the new balance, the account
 * is synced to it, so missed SMS or unknown fees never make the net worth drift.
 * Every recorded transaction gets a notification with an "Add a note" reply.
 */
@HiltWorker
class SmsWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val importer: SmsImporter,
    private val settings: SmsSettings,
    private val notifier: SmsNotifier,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val message = SmsMessage(
            sender = inputData.getString(KEY_SENDER).orEmpty(),
            body = inputData.getString(KEY_BODY) ?: return Result.success(),
            receivedAt = Instant.ofEpochMilli(inputData.getLong(KEY_TIMESTAMP, System.currentTimeMillis())),
        )
        return try {
            val result = importer.import(message, settings.ignoredProviders)
            if (result is SmsImporter.Result.Imported) {
                val parsed = result.parsed
                val time = result.transaction.time
                val balance = parsed.balanceAfter
                if (balance != null && importer.isLatest(parsed.provider, time)) {
                    importer.setBalance(
                        account = result.transaction.getFromAccount(),
                        target = balance.toDouble(),
                        time = time.plusSeconds(1),
                        title = "Balance sync (${parsed.provider.displayName})",
                    )
                }
                notifier.notifyImported(result)
            }
            Result.success()
        } catch (e: Exception) {
            Timber.w(e, "SMS import failed")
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
