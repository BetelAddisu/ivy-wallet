package com.ivy.sms.receive

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tiny DataStore-backed gate for SMS ingestion. The feature is OFF by default
 * until the user enables it in settings (existing users see no behavior change
 * on upgrade). Read synchronously in [SmsReceiver] via [isEnabled] (runBlocking
 * — DataStore reads are fast after first load).
 */
private val Context.smsDataStore: DataStore<Preferences> by preferencesDataStore("sms_settings")

@Singleton
class SmsIngestionEnabledProvider @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val key = booleanPreferencesKey("ingestion_enabled")
    private val setupStageKey = intPreferencesKey("setup_stage")
    private val setupCompletedKey = booleanPreferencesKey("setup_completed")

    /** Synchronous read (used from BroadcastReceiver.onReceive). */
    fun isEnabled(): Boolean = runBlocking { context.smsDataStore.data.map { it[key] ?: false }.first() }

    suspend fun setEnabled(enabled: Boolean) {
        context.smsDataStore.edit { it[key] = enabled }
    }

    suspend fun isEnabledAsync(): Boolean = context.smsDataStore.data.map { it[key] ?: false }.first()

    /**
     * Persists the current financial-setup stage so setup is resumable if the
     * app is closed mid-scan (Part 12). 0 = not started.
     */
    suspend fun setSetupStage(stage: Int) {
        context.smsDataStore.edit { it[setupStageKey] = stage }
    }

    suspend fun getSetupStage(): Int =
        context.smsDataStore.data.map { it[setupStageKey] ?: 0 }.first()

    suspend fun setSetupCompleted(completed: Boolean) {
        context.smsDataStore.edit { it[setupCompletedKey] = completed }
    }

    suspend fun isSetupCompleted(): Boolean =
        context.smsDataStore.data.map { it[setupCompletedKey] ?: false }.first()
}
