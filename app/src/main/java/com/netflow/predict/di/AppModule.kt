package com.netflow.predict.di

import android.content.Context
import android.util.Log
import androidx.work.WorkManager
import com.netflow.predict.data.capture.AlertPublisher
import com.netflow.predict.data.local.NetFlowDatabase
import com.netflow.predict.data.local.dao.*
import com.netflow.predict.service.AlertNotifier
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import javax.inject.Qualifier
import javax.inject.Singleton

/** Process-wide coroutine scope for work that must outlive screens and services (e.g. flushing logs). */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApplicationScope

/** Provides the encrypted database, its DAOs, WorkManager and the application scope. */
@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    // ── Database ─────────────────────────────────────────────────────────────

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): NetFlowDatabase = NetFlowDatabase.build(context)

    // ── DAOs ─────────────────────────────────────────────────────────────────

    @Provides
    fun provideAppDao(db: NetFlowDatabase): AppDao = db.appDao()

    @Provides
    fun provideDomainDao(db: NetFlowDatabase): DomainDao = db.domainDao()

    @Provides
    fun provideConnectionDao(db: NetFlowDatabase): ConnectionDao = db.connectionDao()

    @Provides
    fun provideDnsQueryDao(db: NetFlowDatabase): DnsQueryDao = db.dnsQueryDao()

    @Provides
    fun provideHttpRequestDao(db: NetFlowDatabase): HttpRequestDao = db.httpRequestDao()

    @Provides
    fun provideAlertDao(db: NetFlowDatabase): AlertDao = db.alertDao()

    @Provides
    fun provideTrafficHourlyDao(db: NetFlowDatabase): TrafficHourlyDao = db.trafficHourlyDao()

    @Provides
    fun provideDomainDailyDao(db: NetFlowDatabase): DomainDailyDao = db.domainDailyDao()

    @Provides
    fun provideRiskSnapshotDao(db: NetFlowDatabase): RiskSnapshotDao = db.riskSnapshotDao()

    // ── Platform ─────────────────────────────────────────────────────────────

    @Provides
    @Singleton
    fun provideWorkManager(@ApplicationContext context: Context): WorkManager = WorkManager.getInstance(context)

    @Provides
    @Singleton
    @ApplicationScope
    fun provideApplicationScope(): CoroutineScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e ->
            Log.e("NetFlowApp", "Background task failed", e)
        }
    )
}

/** Interface bindings: the data layer defines the contracts, the platform layer implements them. */
@Module
@InstallIn(SingletonComponent::class)
abstract class BindingsModule {

    @Binds
    abstract fun bindAlertPublisher(notifier: AlertNotifier): AlertPublisher
}
