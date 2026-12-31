package com.netflow.predict.data.policy

import com.netflow.predict.data.capture.AppCatalog
import com.netflow.predict.data.device.AndroidDeviceContext
import com.netflow.predict.data.local.dao.AppDao
import com.netflow.predict.data.local.dao.DomainDao
import com.netflow.predict.data.local.entity.AppRuleRow
import com.netflow.predict.data.local.entity.DomainDecisionRow
import com.netflow.predict.data.model.CaptureSettings
import com.netflow.predict.data.model.PrivateDnsMode
import com.netflow.predict.data.repository.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Rebuilds the [PolicySnapshot] whenever rules, domain decisions, capture settings, the
 * Private DNS mode or installed packages change, and swaps it into [RulesTrafficPolicy].
 */
@Singleton
class PolicyUpdater @Inject constructor(
    private val appDao: AppDao,
    private val domainDao: DomainDao,
    private val settings: SettingsRepository,
    private val device: AndroidDeviceContext,
    private val catalog: AppCatalog,
    private val policy: RulesTrafficPolicy,
) {
    // Room re-runs these queries on every write to apps / domains (the recorder touches lastSeen
    // every batch); distinctUntilChanged keeps the rebuild, and its PackageManager calls, to real changes.
    private val snapshots: Flow<PolicySnapshot> = combine(
        appDao.observeRules().distinctUntilChanged(),
        domainDao.observeDecisions().distinctUntilChanged(),
        settings.capture,
        device.network.map { it.privateDns }.distinctUntilChanged(),
        catalog.version,
    ) { rules, decisions, capture, privateDns, _ ->
        build(rules, decisions, capture, privateDns, catalog::installedUid)
    }.flowOn(Dispatchers.IO)

    /** Applies the current rules once (before the engine starts), then follows changes until cancelled. */
    suspend fun run() {
        snapshots.collect(policy::update)
    }

    /** Applies the current rules once. */
    suspend fun applyNow() {
        policy.update(snapshots.first())
    }

    companion object {
        /**
         * Builds a snapshot. [installedUid] maps a rule's package to its current UID (packages can
         * be reinstalled under a new UID); rules of uninstalled packages are skipped so a reused
         * UID never inherits them.
         */
        fun build(
            rules: List<AppRuleRow>,
            decisions: List<DomainDecisionRow>,
            capture: CaptureSettings,
            privateDns: PrivateDnsMode,
            installedUid: (String) -> Int?,
        ): PolicySnapshot {
            val blocked = HashSet<Int>()
            val trackers = HashSet<Int>()
            val screenOff = HashSet<Int>()
            val wifiExempt = HashSet<Int>()
            for (rule in rules) {
                val uid = installedUid(rule.packageName) ?: continue
                if (rule.blockAll) blocked += uid
                if (rule.blockTrackers) trackers += uid
                if (rule.blockWhenScreenOff) screenOff += uid
                if (rule.allowOnWifi) wifiExempt += uid
            }
            return PolicySnapshot(
                blockedUids = blocked,
                trackerBlockUids = trackers,
                screenOffBlockUids = screenOff,
                wifiExemptUids = wifiExempt,
                blockedDomains = decisions.filter { it.isBlocked }.mapTo(HashSet()) { PolicySnapshot.normalizeHost(it.name) },
                trustedDomains = decisions.filter { it.isTrusted }.mapTo(HashSet()) { PolicySnapshot.normalizeHost(it.name) },
                blockQuic = capture.blockQuic,
                // With strict Private DNS the system never falls back to plain DNS: rejecting
                // DNS-over-TLS would break name resolution for every app.
                blockPrivateDnsProbe = capture.blockPrivateDnsProbe && privateDns != PrivateDnsMode.STRICT,
            )
        }
    }
}
