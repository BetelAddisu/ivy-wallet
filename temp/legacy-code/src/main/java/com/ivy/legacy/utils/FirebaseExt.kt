package com.ivy.legacy.utils

import timber.log.Timber

// Crash reporting used to go to the original (discontinued) Ivy Wallet
// Firebase project. It was removed: errors are logged locally only.
fun sendToCrashlytics(
    msg: String
) {
    DeveloperException(msg).sendToCrashlytics(msg)
}

fun Exception.sendToCrashlytics(
    clarification: String? = null
) {
    Timber.e(this, clarification)
}

fun logToCrashlytics(msg: String) {
    Timber.d(msg)
}

class DeveloperException(msg: String) : Exception(msg)
