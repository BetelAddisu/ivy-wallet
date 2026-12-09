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

/** Saves the note typed into a transaction notification's "Add a note" reply. */
@AndroidEntryPoint
class SmsNoteReceiver : BroadcastReceiver() {

    @Inject
    lateinit var importer: SmsImporter

    @Inject
    lateinit var notifier: SmsNotifier

    override fun onReceive(context: Context, intent: Intent) {
        val recordId = intent.getStringExtra(EXTRA_RECORD_ID)
            ?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        val note = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_NOTE)?.toString()?.trim()
        if (recordId == null || note.isNullOrEmpty()) return

        // Null when called outside a real broadcast (tests).
        val pending: PendingResult? = goAsync()
        scope.launch {
            try {
                val category = importer.addNote(recordId, note)
                notifier.noteSaved(recordId, note, category)
            } catch (e: Exception) {
                Timber.w(e, "Saving SMS note failed")
            } finally {
                pending?.finish()
            }
        }
    }

    companion object {
        const val EXTRA_RECORD_ID = "sms_record_id"
        const val KEY_NOTE = "sms_note"
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
