package com.ivy.sms.receive

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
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
        if (inputData.getString(KEY_BODY) == null) return Result.success()
        val message = message()
        return try {
            when (val result = importer.import(message, settings.ignoredProviders)) {
                is SmsImporter.Result.Imported -> {
                    syncBalance(result, message)
                    notifier.notifyImported(result)
                }
                is SmsImporter.Result.Unreadable -> notifier.unreadable(message, result.provider)
                else -> Unit
            }
            Result.success()
        } catch (e: Exception) {
            Timber.w(e, "SMS import failed")
            if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.failure()
        }
    }

    private suspend fun syncBalance(result: SmsImporter.Result.Imported, message: SmsMessage) {
        val parsed = result.parsed
        val balance = parsed.balanceAfter ?: return
        // This SMS's own time (a merged own-account transfer keeps the earlier of the two).
        val time = SmsImporter.timeOf(parsed, message)
        if (importer.isLatest(parsed.provider, time)) {
            importer.setBalance(
                // The account this SMS is about (for an own transfer, maybe the receiving one).
                account = importer.accountFor(parsed.provider),
                target = balance.toDouble(),
                time = time.plusSeconds(1),
                title = "Balance sync (${parsed.provider.displayName})",
            )
        }
    }

    private fun message(): SmsMessage = SmsMessage(
        sender = inputData.getString(KEY_SENDER).orEmpty(),
        body = inputData.getString(KEY_BODY).orEmpty(),
        receivedAt = Instant.ofEpochMilli(inputData.getLong(KEY_TIMESTAMP, System.currentTimeMillis())),
    )

    companion object {
        const val KEY_SENDER = "sender"
        const val KEY_BODY = "body"
        const val KEY_TIMESTAMP = "timestamp"
        private const val MAX_ATTEMPTS = 2
    }
}
