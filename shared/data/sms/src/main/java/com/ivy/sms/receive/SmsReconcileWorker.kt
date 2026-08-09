package com.ivy.sms.receive

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.ivy.data.db.sms.SmsImportRecordDao
import com.ivy.sms.ingest.ImportStatus
import com.ivy.sms.ingest.TransferReconciler
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import timber.log.Timber

/**
 * Periodic worker that re-runs [TransferReconciler] over recent unmatched
 * import records to pair inter-bank transfer legs. Runs ~every 15 minutes
 * (WorkManager minimum interval).
 */
@HiltWorker
class SmsReconcileWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val recordDao: SmsImportRecordDao,
    private val reconciler: TransferReconciler,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
            val pending = recordDao.findAllByStatus(ImportStatus.PENDING_MATCH.name)
            Timber.d("Reconcile pass: ${pending.size} pending records")
            for (record in pending) {
                val result = reconciler.findCounterpart(record)
                if (result.matched && result.counterpartRecordId != null) {
                    Timber.d("Reconcile: matched ${record.id} -> ${result.counterpartRecordId}")
                }
            }
            Result.success()
        } catch (t: Throwable) {
            Timber.w(t, "Reconcile pass failed")
            Result.retry()
        }
    }

    companion object {
        const val UNIQUE_WORK_NAME = "ivy_sms_reconcile"
    }
}
