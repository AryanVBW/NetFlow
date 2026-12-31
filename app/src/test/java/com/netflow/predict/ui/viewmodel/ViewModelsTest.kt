package com.netflow.predict.ui.viewmodel

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import com.netflow.predict.data.capture.ConnectionFlags
import com.netflow.predict.data.local.entity.AppDomainCountsRow
import com.netflow.predict.data.local.entity.AppEntity
import com.netflow.predict.data.local.entity.AppTrafficRow
import com.netflow.predict.data.local.entity.ConnectionDetailRow
import com.netflow.predict.data.local.entity.ConnectionEntity
import com.netflow.predict.data.model.UserSettings
import com.netflow.predict.data.repository.RulesRepository
import com.netflow.predict.data.repository.SettingsRepository
import com.netflow.predict.data.repository.TrafficRepository
import com.netflow.predict.engine.AppProtocol
import com.netflow.predict.engine.ConnectionState
import com.netflow.predict.engine.NetworkType
import com.netflow.predict.engine.Transport
import com.netflow.predict.engine.intel.DomainCategory
import com.netflow.predict.service.MonitorState
import com.netflow.predict.service.MonitoringController
import com.netflow.predict.ui.state.*
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ViewModelsTest {

    private val dispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    // ── MainViewModel ────────────────────────────────────────────────────────

    @Test
    fun `main state becomes ready with the stored preferences`() = runTest(dispatcher) {
        val settings = mockk<SettingsRepository>()
        every { settings.settings } returns flowOf(
            UserSettings(theme = ThemePreference.LIGHT, onboardingComplete = true, appLockEnabled = true)
        )
        val vm = MainViewModel(settings)
        vm.state.test {
            val state = expectMostRecentItem()
            assertTrue(state.ready)
            assertEquals(ThemePreference.LIGHT, state.theme)
            assertTrue(state.onboardingComplete)
            assertTrue(state.appLockEnabled)
        }
    }

    // ── AppsViewModel ────────────────────────────────────────────────────────

    private fun app(id: Long, label: String, system: Boolean = false, risk: RiskLevel = RiskLevel.LOW, lastSeen: Long = 0) =
        AppEntity(
            id = id,
            uid = 10_000 + id.toInt(),
            packageName = "pkg.$label".lowercase(),
            label = label,
            isSystem = system,
            firstSeen = 0,
            lastSeen = lastSeen,
            riskLevel = risk,
        )

    private fun traffic(app: AppEntity, sent: Long, received: Long, connections: Int) = AppTrafficRow(
        appId = app.id,
        uid = app.uid,
        packageName = app.packageName,
        label = app.label,
        isSystem = app.isSystem,
        bytesOut = sent,
        bytesIn = received,
        bytesOutScreenOff = 0,
        connections = connections,
        trackerConnections = 0,
        aiConnections = 0,
        cleartextConnections = 0,
        blockedConnections = 0,
    )

    private fun appsRepository(): TrafficRepository {
        val chat = app(1, "Chat", risk = RiskLevel.MEDIUM, lastSeen = 30)
        val maps = app(2, "Maps", risk = RiskLevel.HIGH, lastSeen = 10)
        val system = app(3, "Android System", system = true, lastSeen = 20)
        val repository = mockk<TrafficRepository>()
        every { repository.apps() } returns flowOf(listOf(chat, maps, system))
        every { repository.appTraffic(any<Long>()) } returns flowOf(
            listOf(traffic(chat, 500, 100, 3), traffic(maps, 100, 9_000, 40), traffic(system, 900, 10, 5))
        )
        every { repository.appDomainCounts(any<Long>()) } returns flowOf(
            listOf(AppDomainCountsRow(appId = 1, domains = 4, trackerDomains = 3, aiDomains = 1))
        )
        return repository
    }

    @Test
    fun `apps are sorted by data sent and can hide system apps`() = runTest(dispatcher) {
        val vm = AppsViewModel(appsRepository())
        vm.state.test {
            val initial = expectMostRecentItem()
            assertFalse(initial.loading)
            assertEquals(listOf("Android System", "Chat", "Maps"), initial.items.map { it.app.label })
            assertEquals(3, initial.items.first { it.app.label == "Chat" }.trackerDomains)

            vm.setShowSystem(false)
            assertEquals(listOf("Chat", "Maps"), expectMostRecentItem().items.map { it.app.label })

            vm.setSort(AppSort.TOTAL_DATA)
            assertEquals(listOf("Maps", "Chat"), expectMostRecentItem().items.map { it.app.label })

            vm.setSort(AppSort.RISK)
            assertEquals(listOf("Maps", "Chat"), expectMostRecentItem().items.map { it.app.label })

            vm.setSort(AppSort.RECENT)
            vm.setShowSystem(true)
            assertEquals(listOf("Chat", "Android System", "Maps"), expectMostRecentItem().items.map { it.app.label })

            vm.setQuery("ma")
            assertEquals(listOf("Maps"), expectMostRecentItem().items.map { it.app.label })
        }
    }

    // ── ConnectionDetailViewModel ────────────────────────────────────────────

    private fun detailRow() = ConnectionDetailRow(
        connection = ConnectionEntity(
            id = 5,
            appId = 1,
            uid = 10_001,
            domainId = 9,
            host = "tracker.example.com",
            dstIp = "203.0.113.5",
            dstPort = 80,
            srcPort = 41_000,
            transport = Transport.TCP,
            appProtocol = AppProtocol.HTTP,
            ipVersion = 4,
            sni = null,
            dnsName = "tracker.example.com",
            httpHost = "tracker.example.com",
            alpn = emptyList(),
            tlsVersion = null,
            hasEch = false,
            category = DomainCategory.ANALYTICS,
            startTime = 1_000,
            lastActivity = 2_000,
            endTime = 3_000,
            bytesOut = 400,
            bytesIn = 1_200,
            packetsOut = 3,
            packetsIn = 4,
            state = ConnectionState.CLOSED,
            closeReason = "fin",
            screenOnAtStart = false,
            networkType = NetworkType.CELLULAR,
            flags = ConnectionFlags.of(ConnectionFlag.TRACKER, ConnectionFlag.CLEARTEXT, ConnectionFlag.PII, ConnectionFlag.BACKGROUND),
        ),
        packageName = "pkg.chat",
        appLabel = "Chat",
        appIsSystem = false,
        domainName = "tracker.example.com",
        organization = "TrackCo",
        service = "Track SDK",
        domainBlocked = true,
        domainTrusted = false,
    )

    private fun controller(status: MonitorStatus = MonitorStatus.OFF): MonitoringController = mockk {
        every { state } returns MutableStateFlow(MonitorState(status = status))
        every { isRunning } returns (status == MonitorStatus.ON)
    }

    @Test
    fun `connection detail maps the row and explains its flags by severity`() = runTest(dispatcher) {
        val repository = mockk<TrafficRepository>()
        every { repository.connection(5) } returns flowOf(detailRow())
        every { repository.httpRequests(5) } returns flowOf(emptyList())
        val rules = mockk<RulesRepository>(relaxed = true)
        val vm = ConnectionDetailViewModel(SavedStateHandle(mapOf(NavArgs.CONNECTION_ID to 5L)), repository, rules, controller())

        vm.state.test {
            val state = expectMostRecentItem()
            assertFalse(state.loading)
            assertFalse(state.notFound)
            assertEquals("tracker.example.com", state.connection?.host)
            assertEquals("HTTP", state.connection?.protocolLabel)
            assertEquals("Mobile data", state.networkLabel)
            assertEquals("Closed normally", state.closeReason)
            assertEquals("Track SDK · TrackCo", state.serviceDescription)
            assertTrue(state.domainBlocked)
            assertFalse(state.screenOnAtStart)
            assertEquals(ConnectionFlag.PII, state.explanations.first().flag)
            assertEquals(ConnectionFlag.BACKGROUND, state.explanations.last().flag)
            assertFalse(state.connection?.isActive ?: true)

            vm.setDomainBlocked(false)
            coVerify { rules.setDomainBlocked("tracker.example.com", false) }
            vm.setDomainTrusted(true)
            coVerify { rules.setDomainTrusted("tracker.example.com", true) }
        }
    }

    @Test
    fun `connection detail reports not found for unknown or missing ids`() = runTest(dispatcher) {
        val repository = mockk<TrafficRepository>()
        every { repository.connection(7) } returns flowOf(null)
        every { repository.httpRequests(7) } returns flowOf(emptyList())
        val rules = mockk<RulesRepository>(relaxed = true)

        ConnectionDetailViewModel(SavedStateHandle(mapOf(NavArgs.CONNECTION_ID to "7")), repository, rules, controller()).state.test {
            assertTrue(expectMostRecentItem().notFound)
        }
        ConnectionDetailViewModel(SavedStateHandle(), repository, rules, controller()).state.test {
            assertTrue(expectMostRecentItem().notFound)
        }
    }
}
