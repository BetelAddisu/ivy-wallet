package com.ivy.sms.history

import android.content.Context
import android.provider.Telephony
import com.ivy.sms.ingest.SmsIngestionCoordinator
import com.ivy.sms.model.SmsMessage
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Scans the existing SMS inbox for supported financial messages and reprocesses
 * them through the **same** [SmsIngestionCoordinator] used for live SMS. There
 * is no second historical parser — provider identification, parsing,
 * validation, deduplication, account resolution, classification and transfer
 * reconciliation all reuse the existing pipeline.
 *
 * Idempotent: the [com.ivy.sms.ingest.DeduplicationService] / `sms_import_records`
 * unique `dedupKey` prevents duplicate transactions across scans, restarts and
 * later live delivery of the same SMS.
 *
 * The original SMS delivery date is preserved as `SmsMessage.receivedAt` so
 * historical transactions appear at their actual date in Ivy's history, never
 * "today" (see docs/financial-baseline-setup.md §3).
 *
 * Only messages recognized by a registered [com.ivy.sms.parser.FinancialSmsParser]
 * enter the pipeline; unsupported/non-financial SMS are skipped (false positives
 * are worse than ignoring an unsupported SMS).
 */
@Singleton
class HistoricalSmsScanner @Inject constructor(
    @ApplicationContext private val context: Context,
    private val coordinator: SmsIngestionCoordinator,
) {

    /** Outcome of a historical scan. */
    data class ScanResult(
        val scanned: Int,
        val imported: Int,
        val duplicates: Int,
        val unsupported: Int,
    )

    /**
     * Scans the inbox (ascending by date, bounded by [limit]) and processes
     * each message through the ingestion pipeline. Safe to call repeatedly.
     */
    suspend fun scanInbox(limit: Int = DEFAULT_LIMIT): ScanResult =
        withContext(Dispatchers.IO) {
            var scanned = 0
            var imported = 0
            var duplicates = 0
            var unsupported = 0

            val cursor = runCatching {
                context.contentResolver.query(
                    Telephony.Sms.CONTENT_URI,
                    arrayOf(Telephony.Sms.DATE, Telephony.Sms.ADDRESS, Telephony.Sms.BODY),
                    null,
                    null,
                    "${Telephony.Sms.DATE} ASC LIMIT $limit"
                )
            }.getOrElse {
                Timber.w(it, "historical SMS query failed")
                return@withContext ScanResult(scanned, imported, duplicates, unsupported)
            } ?: return@withContext ScanResult(scanned, imported, duplicates, unsupported)

            cursor.use { c ->
                val dateIdx = c.getColumnIndexOrThrow(Telephony.Sms.DATE)
                val addrIdx = c.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
                val bodyIdx = c.getColumnIndexOrThrow(Telephony.Sms.BODY)
                while (c.moveToNext()) {
                    scanned++
                    val dateMs = c.getLong(dateIdx)
                    val sender = c.getString(addrIdx).orEmpty()
                    val body = c.getString(bodyIdx).orEmpty()
                    if (body.isBlank()) continue

                    // Bound message length defensively (malformed PDU protection).
                    val safeBody = if (body.length > MAX_BODY_LENGTH) {
                        body.substring(0, MAX_BODY_LENGTH)
                    } else {
                        body
                    }

                    val message = SmsMessage(
                        sender = sender,
                        body = safeBody,
                        receivedAt = Instant.ofEpochMilli(dateMs),
                    )
                    when (coordinator.process(message)) {
                        is SmsIngestionCoordinator.IngestionResult.Imported -> imported++
                        is SmsIngestionCoordinator.IngestionResult.Duplicate -> duplicates++
                        is SmsIngestionCoordinator.IngestionResult.Unsupported -> unsupported++
                    }
                }
            }
            Timber.d("historical scan: scanned=$scanned imported=$imported dup=$duplicates unsupported=$unsupported")
            ScanResult(scanned, imported, duplicates, unsupported)
        }

    companion object {
        const val DEFAULT_LIMIT = 500
        const val MAX_BODY_LENGTH = 2000
    }
}
