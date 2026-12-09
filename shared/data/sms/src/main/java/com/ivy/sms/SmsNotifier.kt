package com.ivy.sms

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import com.ivy.data.model.Income
import com.ivy.data.model.Transfer
import com.ivy.domain.AppStarter
import com.ivy.sms.receive.SmsNoteReceiver
import com.ivy.wallet.android.notification.IvyNotificationChannel
import com.ivy.wallet.android.notification.NotificationService
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import java.util.UUID
import javax.inject.Inject

/**
 * One notification per recorded SMS transaction, with an "Add a note" reply:
 * - not sure of the category: "What was ETB 250?" (tap → categorize screen)
 * - sure: "ETB 250 · Food & Drinks"
 * - ATM: "ETB 2,000 moved to Cash"
 */
class SmsNotifier @Inject constructor(
    @ApplicationContext private val context: Context,
    private val notificationService: NotificationService,
    private val appStarter: AppStarter,
) {
    fun notifyImported(imported: SmsImporter.Result.Imported) {
        val trn = imported.transaction
        val amount = "${imported.parsed.currency} ${format(SmsImporter.totalOf(imported.parsed).toDouble())}"
        val title = trn.title?.value.orEmpty()
        val (heading, text) = when {
            trn is Transfer -> "$amount moved to ${SmsImporter.CASH}" to title
            imported.needsCategory -> "What was $amount?" to "$title · tap to pick a category"
            else -> {
                val sign = if (trn is Income) "+" else "−"
                "$sign$amount · ${imported.categoryName.orEmpty()}".trimEnd(' ', '·') to title
            }
        }
        val ask = imported.needsCategory
        val channel = if (ask) IvyNotificationChannel.SMS_CATEGORY else IvyNotificationChannel.SMS_IMPORTED
        val priority = if (ask) NotificationCompat.PRIORITY_DEFAULT else NotificationCompat.PRIORITY_LOW
        val id = notificationId(imported.recordId)
        val notification = notificationService.defaultIvyNotification(channel, priority = priority)
            .setContentTitle(heading)
            .setContentText(text)
            .setContentIntent(openApp(imported.needsCategory, id))
            .addAction(noteAction(imported.recordId, id))
        notificationService.showNotification(notification, id)
    }

    /** Replaces the notification once the note is saved (Android shows a spinner until then). */
    fun noteSaved(recordId: UUID, note: String, categoryName: String?) {
        val id = notificationId(recordId)
        val notification = notificationService
            .defaultIvyNotification(IvyNotificationChannel.SMS_IMPORTED, priority = NotificationCompat.PRIORITY_LOW)
            .setContentTitle(if (categoryName != null) "Saved as $categoryName" else "Note saved")
            .setContentText(note)
            .setTimeoutAfter(NOTE_SAVED_TIMEOUT_MS)
        notificationService.showNotification(notification, id)
    }

    private fun openApp(categorize: Boolean, requestCode: Int): PendingIntent {
        val intent = appStarter.getRootIntent()
        if (categorize) intent.putExtra(EXTRA_OPEN_CATEGORIZE, true)
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun noteAction(recordId: UUID, requestCode: Int): NotificationCompat.Action {
        val intent = Intent(context, SmsNoteReceiver::class.java)
            .setPackage(context.packageName)
            .putExtra(SmsNoteReceiver.EXTRA_RECORD_ID, recordId.toString())
        // Mutable: the system writes the typed text into the intent.
        val pending = PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        )
        val input = RemoteInput.Builder(SmsNoteReceiver.KEY_NOTE).setLabel("What was it for?").build()
        return NotificationCompat.Action.Builder(0, "Add a note", pending)
            .addRemoteInput(input)
            .setAllowGeneratedReplies(false)
            .build()
    }

    companion object {
        /** Intent extra handled by RootViewModel. */
        const val EXTRA_OPEN_CATEGORIZE = "open_sms_categorize"
        private const val NOTE_SAVED_TIMEOUT_MS = 4_000L

        /** Stable per transaction, so the note reply updates the right notification. */
        fun notificationId(recordId: UUID): Int = NOTIFICATION_BASE + (recordId.hashCode() and ID_MASK)

        private fun format(value: Double): String = String.format(Locale.US, "%,.2f", value)

        private const val NOTIFICATION_BASE = 0x7300_0000
        private const val ID_MASK = 0x00FF_FFFF
    }
}
