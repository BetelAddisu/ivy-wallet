package com.ivy.sms.receive

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Receives `SMS_RECEIVED` broadcasts, extracts the sender/body/timestamp and
 * enqueues a one-shot [SmsWorker] (fully offline — no network constraint).
 *
 * Event-driven: no long-running background service. The work is persisted by
 * WorkManager across process death, so SMS arriving while the app is closed,
 * offline, or right after install are all handled.
 */
@AndroidEntryPoint
class SmsReceiver : BroadcastReceiver() {

    @Inject
    lateinit var ingestionEnabledProvider: SmsIngestionEnabledProvider

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        if (!ingestionEnabledProvider.isEnabled()) return

        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        if (messages.isEmpty()) return

        // A single logical SMS may arrive as multiple PDUs; concatenate bodies.
        val sender = messages[0].displayOriginatingAddress ?: messages[0].originatingAddress ?: ""
        val body = messages.joinToString("") { it.displayMessageBody ?: it.messageBody ?: "" }
        val timestamp = messages[0].timestampMillis
        if (body.isBlank()) return

        val inputData = Data.Builder()
            .putString(SmsWorker.KEY_SENDER, sender)
            .putString(SmsWorker.KEY_BODY, body)
            .putLong(SmsWorker.KEY_TIMESTAMP, timestamp)
            .build()

        val request = OneTimeWorkRequestBuilder<SmsWorker>()
            .setInputData(inputData)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.NOT_REQUIRED).build())
            .build()

        WorkManager.getInstance(context).enqueue(request)
    }
}
