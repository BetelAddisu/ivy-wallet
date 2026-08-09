package com.ivy.sms.model

import java.time.Instant

/**
 * Minimal representation of an inbound SMS, decoupled from the Android
 * framework type so parsers can be unit-tested without Robolectric.
 */
data class SmsMessage(
    val sender: String,
    val body: String,
    val receivedAt: Instant,
    val id: String? = null,
)
