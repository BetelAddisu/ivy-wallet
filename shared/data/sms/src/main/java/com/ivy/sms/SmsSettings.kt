package com.ivy.sms

import android.content.Context
import com.ivy.sms.model.FinancialProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Plain SharedPreferences: synchronous reads are safe from a BroadcastReceiver.
 */
@Singleton
class SmsSettings @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val prefs = context.getSharedPreferences("ivy_sms", Context.MODE_PRIVATE)

    /** Live import of incoming bank SMS. Turned on by the setup wizard. */
    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_ENABLED, value).apply()

    /** Providers the user un-ticked during setup: their SMS are ignored. */
    var ignoredProviders: Set<FinancialProvider>
        get() = prefs.getStringSet(KEY_IGNORED, emptySet()).orEmpty()
            .mapNotNull { name -> FinancialProvider.entries.firstOrNull { it.name == name } }
            .toSet()
        set(value) = prefs.edit().putStringSet(KEY_IGNORED, value.map { it.name }.toSet()).apply()

    private companion object {
        const val KEY_ENABLED = "enabled"
        const val KEY_IGNORED = "ignored_providers"
    }
}
