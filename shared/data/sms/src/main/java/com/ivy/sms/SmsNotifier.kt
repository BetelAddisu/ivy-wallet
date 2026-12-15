package com.ivy.sms

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import com.ivy.data.model.Income
import com.ivy.data.model.Transfer
import com.ivy.domain.AppStarter
import com.ivy.sms.model.FinancialProvider
import com.ivy.sms.model.SmsMessage
import com.ivy.sms.receive.SmsNotificationReceiver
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
 * - ATM: "ETB 2,000 moved to Cash", with a "Not cash" button for a wrong guess
 * - own accounts: "ETB 1,000 moved CBE → telebirr", with a "Not a transfer" button
 *
 * Also: a bank SMS Ivy couldn't read (with a Share button) and the weekly summary.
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
        val own = imported.ownTransfer
        if (own != null && trn is Transfer) {
            // The first half already had its own notification: this one replaces it.
            notificationService.dismissNotification(notificationId(own.debitRecordId))
            notificationService.dismissNotification(notificationId(own.creditRecordId))
            val moved = "${imported.parsed.currency} ${format(trn.toValue.amount.value)}"
            val fee = trn.fromValue.amount.value - trn.toValue.amount.value
            val text = "Between your own accounts" + if (fee >= CENT) " · fee ${format(fee)}" else ""
            show(imported.recordId, "$moved moved ${own.from} → ${own.to}", text, ask = false, extra = NOT_TRANSFER)
            return
        }
        val (heading, text) = when {
            trn is Transfer -> "$amount moved to ${SmsImporter.CASH}" to title
            imported.needsCategory -> "What was $amount?" to "$title · tap to pick a category"
            else -> {
                val sign = if (trn is Income) "+" else "−"
                "$sign$amount · ${imported.categoryName.orEmpty()}".trimEnd(' ', '·') to title
            }
        }
        val ask = imported.needsCategory
        show(imported.recordId, heading, text, ask = ask, extra = NOT_CASH.takeIf { trn is Transfer })
    }

    /** A bank SMS that moved money in a wording Ivy can't read yet: show it, offer to share it. */
    fun unreadable(message: SmsMessage, provider: FinancialProvider) {
        val id = UNREADABLE_BASE + (message.body.hashCode() and ID_MASK)
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, message.body)
        val share = PendingIntent.getActivity(
            context,
            id,
            Intent.createChooser(send, "Share the SMS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = notificationService
            .defaultIvyNotification(IvyNotificationChannel.SMS_CATEGORY, priority = NotificationCompat.PRIORITY_DEFAULT)
            .setContentTitle("Ivy couldn't read this ${provider.displayName} SMS")
            .setContentText("The balance is fixed by the next SMS. Share it so this wording gets added.")
            .setStyle(
                NotificationCompat.BigTextStyle().bigText(
                    "The balance is fixed by the next SMS that states it. Share it so this wording gets " +
                        "added:\n\n${message.body.take(MAX_SHOWN)}"
                )
            )
            .setContentIntent(openApp(categorize = false, requestCode = id))
            .addAction(NotificationCompat.Action.Builder(0, "Share", share).build())
        notificationService.showNotification(notification, id)
    }

    /** Sunday evening: what the week cost, by category, with the bank fees. */
    fun weekly(week: WeeklySummary.Week) {
        val top = week.top.joinToString(" · ") { (name, value) -> "$name ${whole(value)}" }
        val lines = listOfNotNull(
            top.takeIf { it.isNotEmpty() },
            "In: ETB ${format(week.earned)}".takeIf { week.earned >= CENT },
            "Bank fees & taxes: ETB ${format(week.fees)}".takeIf { week.fees >= CENT },
            "${week.waiting} still need a category".takeIf { week.waiting > 0 },
        )
        val notification = notificationService
            .defaultIvyNotification(IvyNotificationChannel.SMS_WEEKLY, priority = NotificationCompat.PRIORITY_DEFAULT)
            .setContentTitle("Your week: ETB ${format(week.spent)} spent")
            .setContentText(lines.firstOrNull().orEmpty())
            .setStyle(NotificationCompat.BigTextStyle().bigText(lines.joinToString("\n")))
            .setContentIntent(openApp(categorize = week.waiting > 0, requestCode = WEEKLY_ID))
        notificationService.showNotification(notification, WEEKLY_ID)
    }

    /** After "Not cash": the transaction is an expense again and needs a category. */
    fun askAgain(pending: SmsImporter.Pending) {
        val heading = "What was ${pending.currency} ${format(pending.amount)}?"
        show(pending.recordId, heading, "${pending.title} · tap to pick a category", ask = true, extra = null)
    }

    private enum class Extra(val label: String, val action: String) {
        NOT_CASH_BUTTON("Not cash", SmsNotificationReceiver.ACTION_NOT_CASH),
        NOT_TRANSFER_BUTTON("Not a transfer", SmsNotificationReceiver.ACTION_NOT_TRANSFER),
    }

    private fun show(recordId: UUID, heading: String, text: String, ask: Boolean, extra: Extra?) {
        val channel = if (ask) IvyNotificationChannel.SMS_CATEGORY else IvyNotificationChannel.SMS_IMPORTED
        val priority = if (ask) NotificationCompat.PRIORITY_DEFAULT else NotificationCompat.PRIORITY_LOW
        val id = notificationId(recordId)
        val notification = notificationService.defaultIvyNotification(channel, priority = priority)
            .setContentTitle(heading)
            .setContentText(text)
            .setContentIntent(openApp(ask, id))
            .addAction(noteAction(recordId, id))
        extra?.let { notification.addAction(button(it, recordId, id)) }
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
        val intent = Intent(context, SmsNotificationReceiver::class.java)
            .setAction(SmsNotificationReceiver.ACTION_NOTE)
            .setPackage(context.packageName)
            .putExtra(SmsNotificationReceiver.EXTRA_RECORD_ID, recordId.toString())
        // Mutable: the system writes the typed text into the intent.
        val pending = PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        )
        val input = RemoteInput.Builder(SmsNotificationReceiver.KEY_NOTE).setLabel("What was it for?").build()
        return NotificationCompat.Action.Builder(0, "Add a note", pending)
            .addRemoteInput(input)
            .setAllowGeneratedReplies(false)
            .build()
    }

    private fun button(extra: Extra, recordId: UUID, requestCode: Int): NotificationCompat.Action {
        val intent = Intent(context, SmsNotificationReceiver::class.java)
            .setAction(extra.action)
            .setPackage(context.packageName)
            .putExtra(SmsNotificationReceiver.EXTRA_RECORD_ID, recordId.toString())
        val pending = PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Action.Builder(0, extra.label, pending).build()
    }

    companion object {
        /** Intent extra handled by RootViewModel. */
        const val EXTRA_OPEN_CATEGORIZE = "open_sms_categorize"
        private const val NOTE_SAVED_TIMEOUT_MS = 4_000L

        /** Stable per transaction, so the note reply updates the right notification. */
        fun notificationId(recordId: UUID): Int = NOTIFICATION_BASE + (recordId.hashCode() and ID_MASK)

        private fun format(value: Double): String = String.format(Locale.US, "%,.2f", value)
        private fun whole(value: Double): String = String.format(Locale.US, "%,.0f", value)

        private val NOT_CASH = Extra.NOT_CASH_BUTTON
        private val NOT_TRANSFER = Extra.NOT_TRANSFER_BUTTON
        private const val CENT = 0.005
        private const val MAX_SHOWN = 600
        private const val WEEKLY_ID = 0x7200_0001
        private const val UNREADABLE_BASE = 0x7100_0000

        private const val NOTIFICATION_BASE = 0x7300_0000
        private const val ID_MASK = 0x00FF_FFFF
    }
}
