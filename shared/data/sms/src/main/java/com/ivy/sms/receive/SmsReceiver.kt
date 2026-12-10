package com.ivy.sms.receive

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import androidx.work.Data
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.ivy.sms.SmsSettings

/**
 * Hands every incoming SMS to [SmsWorker] once the user finished SMS setup.
 * Non-financial SMS are dropped by the parsers inside the worker.
 */
class SmsReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        if (!SmsSettings(context.applicationContext).enabled) return

        val parts = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        if (parts.isNullOrEmpty()) return
        // A long SMS arrives as several parts.
        val sender = parts[0].displayOriginatingAddress ?: parts[0].originatingAddress.orEmpty()
        val body = parts.joinToString("") { it.displayMessageBody ?: it.messageBody.orEmpty() }
        if (body.isBlank()) return

        val input = Data.Builder()
            .putString(SmsWorker.KEY_SENDER, sender)
            .putString(SmsWorker.KEY_BODY, body.take(MAX_BODY_LENGTH))
            .putLong(SmsWorker.KEY_TIMESTAMP, parts[0].timestampMillis)
            .build()
        WorkManager.getInstance(context)
            .enqueue(OneTimeWorkRequestBuilder<SmsWorker>().setInputData(input).build())
    }

    private companion object {
        const val MAX_BODY_LENGTH = 2_000
    }
}
