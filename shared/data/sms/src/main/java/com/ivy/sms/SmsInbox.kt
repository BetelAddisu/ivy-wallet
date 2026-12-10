package com.ivy.sms

import android.content.Context
import android.provider.Telephony
import com.ivy.sms.model.SmsMessage
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/** Reads the SMS inbox (requires READ_SMS). */
@Singleton
class SmsInbox @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    /** Inbox messages received after [since], oldest first. */
    suspend fun read(since: Instant): List<SmsMessage> = withContext(Dispatchers.IO) {
        val result = mutableListOf<SmsMessage>()
        runCatching {
            context.contentResolver.query(
                Telephony.Sms.Inbox.CONTENT_URI,
                arrayOf(Telephony.Sms.DATE, Telephony.Sms.ADDRESS, Telephony.Sms.BODY),
                "${Telephony.Sms.DATE} >= ?",
                arrayOf(since.toEpochMilli().toString()),
                "${Telephony.Sms.DATE} ASC"
            )?.use { c ->
                val date = c.getColumnIndexOrThrow(Telephony.Sms.DATE)
                val address = c.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
                val body = c.getColumnIndexOrThrow(Telephony.Sms.BODY)
                while (c.moveToNext() && result.size < MAX_MESSAGES) {
                    val text = c.getString(body).orEmpty()
                    if (text.isBlank()) continue
                    result += SmsMessage(
                        sender = c.getString(address).orEmpty(),
                        body = text.take(MAX_BODY_LENGTH),
                        receivedAt = Instant.ofEpochMilli(c.getLong(date)),
                    )
                }
            }
        }.onFailure { Timber.w(it, "SMS inbox read failed") }
        result
    }

    private companion object {
        const val MAX_MESSAGES = 20_000
        const val MAX_BODY_LENGTH = 2_000
    }
}
