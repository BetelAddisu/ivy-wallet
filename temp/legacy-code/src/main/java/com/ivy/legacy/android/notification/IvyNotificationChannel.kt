package com.ivy.wallet.android.notification

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.core.content.ContextCompat
import com.ivy.ui.R

enum class IvyNotificationChannel(
    val channelId: String,
    val channelName: String,
    val description: String,
    val importance: Int = NotificationManager.IMPORTANCE_MAX,
    val bypassDnd: Boolean = true
) {
    TRANSACTION_REMINDER(
        channelId = "transaction_reminder",
        channelName = "Transaction reminder",
        description = "Reminding you to record your transactions on a daily basis.",
        importance = NotificationManager.IMPORTANCE_HIGH,
        bypassDnd = false
    ),
    SMS_CATEGORY(
        channelId = "sms_category",
        channelName = "What was this?",
        description = "Asks you to pick a category when Ivy isn't sure about an SMS transaction.",
        importance = NotificationManager.IMPORTANCE_DEFAULT,
        bypassDnd = false
    ),
    SMS_IMPORTED(
        channelId = "sms_imported",
        channelName = "Recorded from SMS",
        description = "A quiet note for every bank SMS Ivy records, so you can add a comment.",
        importance = NotificationManager.IMPORTANCE_LOW,
        bypassDnd = false
    ),
    SMS_WEEKLY(
        channelId = "sms_weekly",
        channelName = "Weekly summary",
        description = "Sunday evening: what the week cost, by category, with bank fees.",
        importance = NotificationManager.IMPORTANCE_DEFAULT,
        bypassDnd = false
    );

    @SuppressLint("WrongConstant")
    fun create(context: Context): NotificationChannel {
        // Create the NotificationChannel, but only on API 26+ because
        // the NotificationChannel class is new and not in the support library
        val colorPurple = ContextCompat.getColor(context, R.color.green)
        val channel = NotificationChannel(
            channelId,
            channelName,
            importance
        )
        channel.description = description
        channel.lightColor = colorPurple
        channel.enableLights(true)
        channel.enableVibration(true)
        channel.setBypassDnd(false)
        return channel
    }
}
