package com.netflow.predict.data.policy

import com.netflow.predict.data.local.entity.AppRuleRow
import com.netflow.predict.data.local.entity.DomainDecisionRow
import com.netflow.predict.data.model.CaptureSettings
import com.netflow.predict.data.model.PrivateDnsMode
import com.netflow.predict.engine.ConnectionCheck
import com.netflow.predict.engine.DeviceContext
import com.netflow.predict.engine.NetworkType
import com.netflow.predict.engine.Transport
import com.netflow.predict.engine.Verdict
import com.netflow.predict.engine.intel.DomainCategory
import com.netflow.predict.engine.intel.DomainIntelInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrafficPolicyTest {

    private class FakeDevice(
        override var isInteractive: Boolean = true,
        override var networkType: NetworkType = NetworkType.CELLULAR,
    ) : DeviceContext

    private val classify: (String) -> DomainIntelInfo = { host ->
        when {
            host.endsWith("doubleclick.net") -> DomainIntelInfo(DomainCategory.ADVERTISING, "Google", "DoubleClick")
            host.endsWith("app-measurement.com") -> DomainIntelInfo(DomainCategory.ANALYTICS, "Google", "Firebase Analytics")
            else -> DomainIntelInfo.UNKNOWN
        }
    }

    private fun check(uid: Int = APP_UID, host: String? = "www.example.com", ip: String = "93.184.216.34") =
        ConnectionCheck(uid = uid, transport = Transport.TCP, dstIp = ip, dstPort = 443, hostname = host)

    private fun policy(snapshot: PolicySnapshot, device: DeviceContext = FakeDevice()) =
        RulesTrafficPolicy(device, classify).apply { update(snapshot) }

    @Test
    fun `everything is allowed without rules`() {
        val policy = policy(PolicySnapshot.EMPTY)
        assertEquals(Verdict.ALLOW, policy.checkConnection(check()))
        assertEquals(Verdict.ALLOW, policy.checkDns(APP_UID, "www.example.com"))
    }

    @Test
    fun `blocked domains match themselves and their subdomains only`() {
        val snapshot = PolicySnapshot(blockedDomains = setOf("example.com"))
        assertTrue(snapshot.isDomainBlocked("example.com"))
        assertTrue(snapshot.isDomainBlocked("a.b.example.com"))
        assertTrue(snapshot.isDomainBlocked("WWW.Example.COM."))
        assertFalse(snapshot.isDomainBlocked("notexample.com"))
        assertFalse(snapshot.isDomainBlocked("example.com.evil.net"))
        assertFalse(snapshot.isDomainBlocked(null))
    }

    @Test
    fun `a bare top-level domain never matches`() {
        val snapshot = PolicySnapshot(blockedDomains = setOf("com"))
        assertFalse(snapshot.isDomainBlocked("example.com"))
    }

    @Test
    fun `blocked IP literals match exactly`() {
        val policy = policy(PolicySnapshot(blockedDomains = setOf("203.0.113.7")))
        assertEquals(Verdict.BLOCK, policy.checkConnection(check(host = null, ip = "203.0.113.7")))
        assertEquals(Verdict.ALLOW, policy.checkConnection(check(host = null, ip = "203.0.113.70")))
    }

    @Test
    fun `blocked apps are rejected regardless of destination`() {
        val policy = policy(PolicySnapshot(blockedUids = setOf(APP_UID)))
        assertEquals(BlockRule.APP_BLOCKED, policy.blockRuleFor(check()))
        assertEquals(Verdict.ALLOW, policy.checkConnection(check(uid = OTHER_UID)))
    }

    @Test
    fun `tracker blocking applies to tracker hosts of that app only`() {
        val policy = policy(PolicySnapshot(trackerBlockUids = setOf(APP_UID)))
        assertEquals(BlockRule.TRACKER_BLOCKED, policy.blockRuleFor(check(host = "ad.doubleclick.net")))
        assertNull(policy.blockRuleFor(check(host = "www.example.com")))
        assertNull(policy.blockRuleFor(check(uid = OTHER_UID, host = "ad.doubleclick.net")))
    }

    @Test
    fun `trusted domains are exempt from tracker blocking`() {
        val policy = policy(PolicySnapshot(trackerBlockUids = setOf(APP_UID), trustedDomains = setOf("app-measurement.com")))
        assertNull(policy.blockRuleFor(check(host = "region1.app-measurement.com")))
    }

    @Test
    fun `screen-off rule blocks only while the screen is off`() {
        val device = FakeDevice(isInteractive = true)
        val policy = policy(PolicySnapshot(screenOffBlockUids = setOf(APP_UID)), device)
        assertEquals(Verdict.ALLOW, policy.checkConnection(check()))
        device.isInteractive = false
        assertEquals(BlockRule.SCREEN_OFF, policy.blockRuleFor(check()))
    }

    @Test
    fun `wifi exemption lifts tracker and screen-off rules on wifi but not app blocks`() {
        val device = FakeDevice(isInteractive = false, networkType = NetworkType.WIFI)
        val policy = policy(
            PolicySnapshot(
                trackerBlockUids = setOf(APP_UID),
                screenOffBlockUids = setOf(APP_UID),
                wifiExemptUids = setOf(APP_UID),
            ),
            device,
        )
        assertNull(policy.blockRuleFor(check(host = "ad.doubleclick.net")))
        device.networkType = NetworkType.CELLULAR
        assertEquals(BlockRule.TRACKER_BLOCKED, policy.blockRuleFor(check(host = "ad.doubleclick.net")))

        val blockedOnWifi = policy(PolicySnapshot(blockedUids = setOf(APP_UID), wifiExemptUids = setOf(APP_UID)),
            FakeDevice(networkType = NetworkType.WIFI))
        assertEquals(BlockRule.APP_BLOCKED, blockedOnWifi.blockRuleFor(check()))
    }

    @Test
    fun `dns answers are blocked only for globally blocked domains`() {
        val policy = policy(PolicySnapshot(blockedUids = setOf(APP_UID), trackerBlockUids = setOf(APP_UID), blockedDomains = setOf("bad.example")))
        assertEquals(Verdict.BLOCK, policy.checkDns(OTHER_UID, "cdn.bad.example"))
        assertEquals(Verdict.ALLOW, policy.checkDns(APP_UID, "ad.doubleclick.net"))
        assertEquals(Verdict.ALLOW, policy.checkDns(APP_UID, "www.example.com"))
    }

    @Test
    fun `snapshot swaps are visible to the engine immediately`() {
        val policy = policy(PolicySnapshot.EMPTY)
        assertFalse(policy.blockQuic)
        policy.update(PolicySnapshot(blockQuic = true, blockPrivateDnsProbe = false))
        assertTrue(policy.blockQuic)
        assertFalse(policy.blockPrivateDnsProbe)
    }

    // ── Snapshot building ────────────────────────────────────────────────────

    private fun rule(pkg: String, uid: Int = APP_UID, blockAll: Boolean = false, trackers: Boolean = false, screenOff: Boolean = false, wifi: Boolean = false) =
        AppRuleRow(uid = uid, packageName = pkg, blockAll = blockAll, blockTrackers = trackers, blockWhenScreenOff = screenOff, allowOnWifi = wifi)

    @Test
    fun `rules follow the current uid of a reinstalled package and skip uninstalled ones`() {
        val snapshot = PolicyUpdater.build(
            rules = listOf(
                rule("com.example.reinstalled", uid = 10_001, blockAll = true),
                rule("com.example.removed", uid = 10_002, blockAll = true),
                rule("com.example.trackers", uid = 10_003, trackers = true, screenOff = true, wifi = true),
            ),
            decisions = emptyList(),
            capture = CaptureSettings(),
            privateDns = PrivateDnsMode.OFF,
            installedUid = { pkg ->
                when (pkg) {
                    "com.example.reinstalled" -> 10_050
                    "com.example.trackers" -> 10_003
                    else -> null
                }
            },
        )
        assertEquals(setOf(10_050), snapshot.blockedUids)
        assertEquals(setOf(10_003), snapshot.trackerBlockUids)
        assertEquals(setOf(10_003), snapshot.screenOffBlockUids)
        assertEquals(setOf(10_003), snapshot.wifiExemptUids)
    }

    @Test
    fun `domain decisions are normalised and split into block and trust sets`() {
        val snapshot = PolicyUpdater.build(
            rules = emptyList(),
            decisions = listOf(
                DomainDecisionRow(name = "Ads.Example.com.", isBlocked = true, isTrusted = false),
                DomainDecisionRow(name = "safe.example.com", isBlocked = false, isTrusted = true),
            ),
            capture = CaptureSettings(),
            privateDns = PrivateDnsMode.OFF,
            installedUid = { null },
        )
        assertEquals(setOf("ads.example.com"), snapshot.blockedDomains)
        assertEquals(setOf("safe.example.com"), snapshot.trustedDomains)
    }

    @Test
    fun `private dns probe blocking is disabled under strict private dns`() {
        val capture = CaptureSettings(blockQuic = true, blockPrivateDnsProbe = true)
        val opportunistic = PolicyUpdater.build(emptyList(), emptyList(), capture, PrivateDnsMode.OPPORTUNISTIC) { null }
        val strict = PolicyUpdater.build(emptyList(), emptyList(), capture, PrivateDnsMode.STRICT) { null }
        assertTrue(opportunistic.blockPrivateDnsProbe)
        assertFalse(strict.blockPrivateDnsProbe)
        assertTrue(strict.blockQuic)
    }

    private companion object {
        const val APP_UID = 10_123
        const val OTHER_UID = 10_456
    }
}
