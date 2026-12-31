package com.netflow.predict.worker

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkerParameters
import com.netflow.predict.data.repository.DataMaintenance
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/** Daily cleanup: deletes data older than the retention setting and prunes unused domains. */
@HiltWorker
class DataRetentionWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val maintenance: DataMaintenance,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result = try {
        maintenance.applyRetention()
        Result.success()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Retention cleanup failed", e)
        if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.failure()
    }

    companion object {
        private const val TAG = "DataRetentionWorker"
        private const val MAX_ATTEMPTS = 3
        const val WORK_NAME = "netflow_data_retention"

        /** Once a day, skipped while the battery is low (VACUUM additionally waits for charging). */
        fun buildWorkRequest(): PeriodicWorkRequest =
            PeriodicWorkRequestBuilder<DataRetentionWorker>(1, TimeUnit.DAYS)
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES)
                .build()
    }
}
