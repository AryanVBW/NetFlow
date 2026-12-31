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
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/** Periodic privacy-risk analysis (heuristic scoring of the 7-day aggregates, see [RiskAnalyzer]). */
@HiltWorker
class PredictionWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val analyzer: RiskAnalyzer,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result = try {
        analyzer.analyze()
        Result.success()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Risk analysis failed", e)
        if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.failure()
    }

    companion object {
        private const val TAG = "PredictionWorker"
        private const val MAX_ATTEMPTS = 3
        const val WORK_NAME = "netflow_prediction_analysis"

        /** Hourly (within a 15-minute flex window), skipped while the battery is low. */
        fun buildWorkRequest(): PeriodicWorkRequest =
            PeriodicWorkRequestBuilder<PredictionWorker>(1, TimeUnit.HOURS, 15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.MINUTES)
                .build()
    }
}
