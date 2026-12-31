package com.netflow.predict.data.policy

import com.netflow.predict.data.device.AndroidDeviceContext
import com.netflow.predict.engine.ConnectionCheck
import com.netflow.predict.engine.DeviceContext
import com.netflow.predict.engine.NetworkType
import com.netflow.predict.engine.TrafficPolicy
import com.netflow.predict.engine.Verdict
import com.netflow.predict.engine.intel.DomainIntel
import com.netflow.predict.engine.intel.DomainIntelInfo
import javax.inject.Inject
import javax.inject.Singleton

// ═════════════════════════════════════════════════════════════════════════════
//  Traffic policy: the user's block rules, answered from an immutable in-memory
//  snapshot (engine thread, no locks, no I/O). The snapshot is rebuilt off-thread
//  from Room and settings by PolicyUpdater and swapped in atomically.
// ═════════════════════════════════════════════════════════════════════════════

/** Which user rule blocked a connection. */
enum class BlockRule {
    /** "Block all network access" for the app. */
    APP_BLOCKED,
    /** The destination domain (or IP) is on the user's block list. */
    DOMAIN_BLOCKED,
    /** The app blocks ad and analytics trackers and the destination is one. */
    TRACKER_BLOCKED,
    /** The app is blocked while the screen is off. */
    SCREEN_OFF,
}

/** Immutable rule set. Domain sets hold lower-case names without a trailing dot (or IP literals). */
class PolicySnapshot(
    val blockedUids: Set<Int> = emptySet(),
    val trackerBlockUids: Set<Int> = emptySet(),
    val screenOffBlockUids: Set<Int> = emptySet(),
    /** Apps whose tracker / screen-off rules do not apply on Wi-Fi. */
    val wifiExemptUids: Set<Int> = emptySet(),
    val blockedDomains: Set<String> = emptySet(),
    val trustedDomains: Set<String> = emptySet(),
    val blockQuic: Boolean = false,
    val blockPrivateDnsProbe: Boolean = true,
) {
    /** True when [host] or one of its parent domains is blocked. */
    fun isDomainBlocked(host: String?): Boolean = matchesDomain(blockedDomains, host)

    /** True when [host] or one of its parent domains is trusted by the user. */
    fun isTrusted(host: String?): Boolean = matchesDomain(trustedDomains, host)

    /**
     * The user rule that blocks [request], or null when it is allowed.
     * [classify] categorises hostnames for the tracker rule.
     */
    fun evaluate(
        request: ConnectionCheck,
        interactive: Boolean,
        networkType: NetworkType,
        classify: (String) -> DomainIntelInfo,
    ): BlockRule? {
        val uid = request.uid
        if (uid in blockedUids) return BlockRule.APP_BLOCKED
        val host = request.hostname?.let(::normalizeHost)
        if (matchesDomain(blockedDomains, host) || normalizeHost(request.dstIp) in blockedDomains) {
            return BlockRule.DOMAIN_BLOCKED
        }
        if (uid in wifiExemptUids && networkType == NetworkType.WIFI) return null
        if (uid in trackerBlockUids && host != null && !matchesDomain(trustedDomains, host) &&
            classify(host).category.isTracker
        ) {
            return BlockRule.TRACKER_BLOCKED
        }
        if (uid in screenOffBlockUids && !interactive) return BlockRule.SCREEN_OFF
        return null
    }

    companion object {
        val EMPTY = PolicySnapshot()

        /** Lower-cases [host] and strips a trailing dot; allocates only when needed. */
        fun normalizeHost(host: String): String {
            val trimmed = if (host.endsWith('.')) host.dropLast(1) else host
            return if (trimmed.any { it in 'A'..'Z' }) trimmed.lowercase() else trimmed
        }

        /**
         * True when [host] equals an entry of [names] or is a subdomain of one. O(labels): walks the
         * parent domains of [host] with hash lookups. IP literals match exactly only.
         */
        fun matchesDomain(names: Set<String>, host: String?): Boolean {
            if (host.isNullOrEmpty() || names.isEmpty()) return false
            var name = normalizeHost(host)
            if (name in names) return true
            if (isIpLiteral(name)) return false
            while (true) {
                val dot = name.indexOf('.')
                if (dot < 0 || dot == name.length - 1) return false
                name = name.substring(dot + 1)
                if (name.indexOf('.') < 0) return false // never match a bare top-level domain
                if (name in names) return true
            }
        }

        private fun isIpLiteral(name: String): Boolean =
            name.contains(':') || name.all { it.isDigit() || it == '.' }
    }
}

/**
 * [TrafficPolicy] answered from the current [PolicySnapshot]. Thread-safe through a volatile
 * reference swap; every check is a handful of hash lookups.
 *
 * DNS answers are blocked only for globally blocked domains: Android shares its resolver cache
 * between apps, so a per-app DNS block would leak to every other app. Per-app rules are
 * enforced on connections instead.
 */
@Singleton
class RulesTrafficPolicy(
    private val device: DeviceContext,
    private val classify: (String) -> DomainIntelInfo,
) : TrafficPolicy {

    @Inject
    constructor(device: AndroidDeviceContext) : this(device = device, classify = { DomainIntel.classify(it) })

    @Volatile
    var snapshot: PolicySnapshot = PolicySnapshot.EMPTY
        private set

    fun update(snapshot: PolicySnapshot) {
        this.snapshot = snapshot
    }

    override fun checkConnection(request: ConnectionCheck): Verdict =
        if (blockRuleFor(request) == null) Verdict.ALLOW else Verdict.BLOCK

    override fun checkDns(uid: Int, domain: String): Verdict =
        if (snapshot.isDomainBlocked(domain)) Verdict.BLOCK else Verdict.ALLOW

    override val blockQuic: Boolean get() = snapshot.blockQuic

    override val blockPrivateDnsProbe: Boolean get() = snapshot.blockPrivateDnsProbe

    /** The user rule that blocks [request] under the current device state, or null. */
    fun blockRuleFor(request: ConnectionCheck): BlockRule? =
        snapshot.evaluate(request, device.isInteractive, device.networkType, classify)

    fun isTrusted(host: String?): Boolean = snapshot.isTrusted(host)
}
