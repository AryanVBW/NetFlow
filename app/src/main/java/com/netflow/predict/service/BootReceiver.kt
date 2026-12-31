package com.netflow.predict.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.util.Log
import com.netflow.predict.data.repository.SettingsRepository
import com.netflow.predict.di.ApplicationScope
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Resumes monitoring after a reboot or an app update when "Start on boot" is enabled and the VPN
 * consent is still valid (VpnService.prepare() returns null; otherwise starting would fail).
 */
class BootReceiver : BroadcastReceiver() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Dependencies {
        fun settings(): SettingsRepository
        fun controller(): MonitoringController

        @ApplicationScope
        fun scope(): CoroutineScope
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val dependencies = EntryPointAccessors.fromApplication(context.applicationContext, Dependencies::class.java)
        val pending = goAsync()
        dependencies.scope().launch {
            try {
                val controller = dependencies.controller()
                val enabled = dependencies.settings().current().startOnBoot
                if (enabled && !controller.isRunning && VpnService.prepare(context) == null) controller.start()
            } catch (e: Exception) {
                Log.w(TAG, "Could not resume monitoring", e)
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        const val TAG = "BootReceiver"
    }
}
