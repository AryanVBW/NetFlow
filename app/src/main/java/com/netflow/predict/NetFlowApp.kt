package com.netflow.predict

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.WorkManager
import com.netflow.predict.worker.DataRetentionWorker
import com.netflow.predict.worker.PredictionWorker
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

/**
 * Application: Hilt entry point and on-demand WorkManager initialisation with the Hilt worker
 * factory (the default initializer is removed in the manifest). Schedules the periodic risk
 * analysis and the daily retention cleanup.
 */
@HiltAndroidApp
class NetFlowApp : Application(), Configuration.Provider {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun onCreate() {
        super.onCreate()
        val workManager = WorkManager.getInstance(this)
        workManager.enqueueUniquePeriodicWork(
            PredictionWorker.WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            PredictionWorker.buildWorkRequest(),
        )
        workManager.enqueueUniquePeriodicWork(
            DataRetentionWorker.WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            DataRetentionWorker.buildWorkRequest(),
        )
    }
}
