package com.ivy.sms.receive

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import com.ivy.sms.SmsImporter
import com.ivy.sms.SmsNotifier
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import timber.log.Timber
import java.util.UUID
import javax.inject.Inject

/**
 * Buttons on a transaction notification: "Add a note" (inline reply) and, on a
 * detected cash withdrawal, "Not cash" (turns it back into an expense to categorize).
 */
@AndroidEntryPoint
class SmsNotificationReceiver : BroadcastReceiver() {

    @Inject
    lateinit var importer: SmsImporter

    @Inject
    lateinit var notifier: SmsNotifier

    override fun onReceive(context: Context, intent: Intent) {
        val recordId = intent.getStringExtra(EXTRA_RECORD_ID)
            ?.let { runCatching { UUID.fromString(it) }.getOrNull() } ?: return
        val note = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_NOTE)?.toString()?.trim()
        val notCash = intent.action == ACTION_NOT_CASH
        if (!notCash && note.isNullOrEmpty()) return

        // Null when called outside a real broadcast (tests).
        val pending: PendingResult? = goAsync()
        scope.launch {
            try {
                if (notCash) {
                    importer.undoCashWithdrawal(recordId)?.let(notifier::askAgain)
                } else if (note != null) {
                    notifier.noteSaved(recordId, note, importer.addNote(recordId, note))
                }
            } catch (e: Exception) {
                Timber.w(e, "SMS notification action failed")
            } finally {
                pending?.finish()
            }
        }
    }

    companion object {
        const val ACTION_NOTE = "com.ivy.sms.ACTION_NOTE"
        const val ACTION_NOT_CASH = "com.ivy.sms.ACTION_NOT_CASH"
        const val EXTRA_RECORD_ID = "sms_record_id"
        const val KEY_NOTE = "sms_note"
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
