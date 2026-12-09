package com.ivy.sms

import android.app.PendingIntent
import android.content.Context
import androidx.core.app.NotificationCompat
import com.ivy.domain.AppStarter
import com.ivy.wallet.android.notification.IvyNotificationChannel
import com.ivy.wallet.android.notification.NotificationService
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject

/** "What was ETB 250 at X?" — tapping opens the categorize screen. */
class SmsNotifier @Inject constructor(
    @ApplicationContext private val context: Context,
    private val notificationService: NotificationService,
    private val appStarter: AppStarter,
) {
    fun askForCategory(imported: SmsImporter.Result.Imported) {
        val trn = imported.transaction
        val amount = String.format(Locale.US, "%,.2f", SmsImporter.totalOf(imported.parsed).toDouble())
        val intent = appStarter.getRootIntent().putExtra(EXTRA_OPEN_CATEGORIZE, true)
        val notification = notificationService
            .defaultIvyNotification(IvyNotificationChannel.SMS_CATEGORY, priority = NotificationCompat.PRIORITY_DEFAULT)
            .setContentTitle("What was ${imported.parsed.currency} $amount?")
            .setContentText("${trn.title?.value.orEmpty()} · tap to pick a category")
            .setContentIntent(
                PendingIntent.getActivity(
                    context,
                    REQUEST_CODE,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
        notificationService.showNotification(notification, NOTIFICATION_ID)
    }

    companion object {
        /** Intent extra handled by RootViewModel. */
        const val EXTRA_OPEN_CATEGORIZE = "open_sms_categorize"
        private const val REQUEST_CODE = 7301
        private const val NOTIFICATION_ID = 7301
    }
}
