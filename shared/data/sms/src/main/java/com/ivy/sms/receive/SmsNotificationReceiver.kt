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
 * Buttons on a transaction notification: "Add a note" (inline reply), on a
 * detected cash withdrawal "Not cash" (turns it back into an expense to
 * categorize), and on a move between own accounts "Not a transfer" (splits it
 * back into the debit and the credit).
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
        val action = intent.action
        if (action == ACTION_NOTE && note.isNullOrEmpty()) return

        // Null when called outside a real broadcast (tests).
        val pending: PendingResult? = goAsync()
        scope.launch {
            try {
                when (action) {
                    ACTION_NOT_CASH -> importer.undoCashWithdrawal(recordId)?.let(notifier::askAgain)
                    ACTION_NOT_TRANSFER -> importer.splitOwnTransfer(recordId).forEach(notifier::askAgain)
                    ACTION_NOTE -> note?.let { notifier.noteSaved(recordId, it, importer.addNote(recordId, it)) }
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
        const val ACTION_NOT_TRANSFER = "com.ivy.sms.ACTION_NOT_TRANSFER"
        const val EXTRA_RECORD_ID = "sms_record_id"
        const val KEY_NOTE = "sms_note"
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
