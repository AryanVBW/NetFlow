package com.netflow.predict.data.capture

import androidx.room.withTransaction
import com.netflow.predict.data.device.AndroidDeviceContext
import com.netflow.predict.data.device.UnderlyingNetwork
import com.netflow.predict.data.local.NetFlowDatabase
import com.netflow.predict.data.local.dao.*
import com.netflow.predict.data.local.entity.ConnectionEntity
import com.netflow.predict.data.local.entity.DomainDailyEntity
import com.netflow.predict.data.local.entity.HttpRequestEntity
import com.netflow.predict.data.local.entity.TrafficHourlyEntity
import com.netflow.predict.data.model.UserSettings
import com.netflow.predict.data.policy.RulesTrafficPolicy
import com.netflow.predict.data.repository.SettingsRepository
import com.netflow.predict.engine.AppProtocol
import com.netflow.predict.engine.ConnectionOwnerResolver
import com.netflow.predict.engine.ConnectionSnapshot
import com.netflow.predict.engine.ConnectionState
import com.netflow.predict.engine.DeviceContext
import com.netflow.predict.engine.EngineConfig
import com.netflow.predict.engine.EngineStats
import com.netflow.predict.engine.HttpRequestEvent
import com.netflow.predict.engine.NetworkType
import com.netflow.predict.engine.Transport
import com.netflow.predict.engine.dpi.PiiFinding
import com.netflow.predict.engine.dpi.PiiType
import com.netflow.predict.engine.intel.DomainIntelInfo
import com.netflow.predict.ui.state.AlertType
import com.netflow.predict.ui.state.ConnectionFlag
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkStatic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Collections
import java.util.concurrent.atomic.AtomicLong

/** Recorder behaviour against mocked DAOs; the writer runs on real threads, so this uses runBlocking. */
class TrafficRecorderTest {

    private val appDao = mockk<AppDao>(relaxed = true)
    private val domainDao = mockk<DomainDao>(relaxed = true)
    private val connectionDao = mockk<ConnectionDao>(relaxed = true)
    private val dnsDao = mockk<DnsQueryDao>(relaxed = true)
    private val httpDao = mockk<HttpRequestDao>(relaxed = true)
    private val alertDao = mockk<AlertDao>(relaxed = true)
    private val hourlyDao = mockk<TrafficHourlyDao>(relaxed = true)
    private val dailyDao = mockk<DomainDailyDao>(relaxed = true)
    private val db = mockk<NetFlowDatabase>()

    private val published = Collections.synchronizedList(mutableListOf<NotifiableAlert>())
    private val hourly = Collections.synchronizedList(mutableListOf<TrafficHourlyEntity>())
    private val daily = Collections.synchronizedList(mutableListOf<DomainDailyEntity>())
    private val inserted = Collections.synchronizedList(mutableListOf<ConnectionEntity>())
    private val rowIds = AtomicLong(100)
    private lateinit var scope: CoroutineScope
    private lateinit var recorder: TrafficRecorder

    private val config = EngineConfig()

    @Before
    fun setUp() {
        mockkStatic("androidx.room.RoomDatabaseKt")
        coEvery { db.withTransaction(any<suspend () -> Any?>()) } coAnswers { secondArg<suspend () -> Any?>().invoke() }
        every { db.appDao() } returns appDao
        every { db.domainDao() } returns domainDao
        every { db.connectionDao() } returns connectionDao
        every { db.dnsQueryDao() } returns dnsDao
        every { db.httpRequestDao() } returns httpDao
        every { db.alertDao() } returns alertDao
        every { db.trafficHourlyDao() } returns hourlyDao
        every { db.domainDailyDao() } returns dailyDao

        coEvery { appDao.findByPackage(any()) } returns null
        coEvery { appDao.insert(any()) } answers { rowIds.incrementAndGet() }
        coEvery { domainDao.findByName(any()) } returns null
        coEvery { domainDao.insert(any()) } answers { rowIds.incrementAndGet() }
        val connection = slot<ConnectionEntity>()
        coEvery { connectionDao.insert(capture(connection)) } answers {
            inserted += connection.captured
            rowIds.incrementAndGet()
        }
        val hour = slot<TrafficHourlyEntity>()
        coEvery { hourlyDao.add(capture(hour)) } answers { hourly += hour.captured }
        val day = slot<DomainDailyEntity>()
        coEvery { dailyDao.add(capture(day)) } answers { daily += day.captured }
        coEvery { alertDao.findByDedupeKey(any()) } returns null
        coEvery { alertDao.insertIgnore(any()) } answers { rowIds.incrementAndGet() }

        val catalog = mockk<AppCatalog> {
            every { resolve(any()) } answers {
                val uid = firstArg<Int>()
                if (uid == ConnectionOwnerResolver.UID_UNKNOWN) AppCatalog.UNKNOWN
                else AppIdentity(uid = uid, packageName = "pkg.$uid", label = "App $uid", isSystem = false)
            }
            every { version } returns MutableStateFlow(0)
        }
        val device = mockk<AndroidDeviceContext> {
            every { isInteractive } returns true
            every { networkType } returns NetworkType.WIFI
            every { network } returns MutableStateFlow(UnderlyingNetwork())
        }
        val fakeDevice = object : DeviceContext {
            override val isInteractive = true
            override val networkType = NetworkType.WIFI
        }
        val settings = mockk<SettingsRepository> { every { this@mockk.settings } returns flowOf(UserSettings()) }
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        recorder = TrafficRecorder(
            db = db,
            catalog = catalog,
            policy = RulesTrafficPolicy(fakeDevice) { DomainIntelInfo.UNKNOWN },
            device = device,
            settingsRepository = settings,
            alertStore = AlertStore(alertDao),
            publisher = { published += it },
            scope = scope,
        )
    }

    @After
    fun tearDown() {
        scope.cancel()
        unmockkStatic("androidx.room.RoomDatabaseKt")
    }

    private fun snapshot(
        id: Long,
        uid: Int = 10_100,
        dstIp: String = "93.184.216.34",
        dstPort: Int = 80,
        protocol: AppProtocol = AppProtocol.HTTP,
        httpHost: String? = "example.com",
        sni: String? = null,
        startTime: Long = System.currentTimeMillis(),
        endTime: Long? = System.currentTimeMillis(),
        bytesOut: Long = 700,
        bytesIn: Long = 4_000,
        state: ConnectionState = ConnectionState.CLOSED,
    ) = ConnectionSnapshot(
        id = id,
        uid = uid,
        transport = if (dstPort == 53) Transport.UDP else Transport.TCP,
        ipVersion = 4,
        srcPort = 40_000,
        dstIp = dstIp,
        dstPort = dstPort,
        dnsName = null,
        sni = sni,
        httpHost = httpHost,
        appProtocol = protocol,
        alpn = emptyList(),
        tlsVersion = null,
        hasEch = false,
        startTime = startTime,
        lastActivity = startTime,
        endTime = endTime,
        bytesOut = bytesOut,
        bytesIn = bytesIn,
        packetsOut = 2,
        packetsIn = 3,
        state = state,
        screenOnAtStart = true,
        networkType = NetworkType.WIFI,
        closeReason = if (endTime != null) "fin" else null,
    )

    @Test
    fun `cleartext request with personal data is recorded, flagged, aggregated and alerted`() = runBlocking {
        val session = recorder.startSession(config)
        // The HTTP event arrives before the connection's first snapshot.
        session.onHttpRequest(
            HttpRequestEvent(
                connectionId = 1,
                timestamp = System.currentTimeMillis(),
                uid = 10_100,
                method = "GET",
                host = "example.com",
                path = "/collect?email=a.b@example.com",
                userAgent = "UA",
                contentType = null,
                contentLength = null,
                headerNames = listOf("Host"),
                findings = listOf(PiiFinding(PiiType.EMAIL, "query parameter 'email'", "a•••@e•••.com")),
            )
        )
        session.onConnections(listOf(snapshot(id = 1)))
        session.onStats(EngineStats(uptimeMs = 1_000, activeTcp = 1))
        recorder.endSession(session)

        val row = inserted.single()
        assertEquals("example.com", row.host)
        assertTrue(ConnectionFlags.has(row.flags, ConnectionFlag.CLEARTEXT))
        val connectionRow = 103L // apps, domains and the connection share the fake id sequence
        coVerify {
            httpDao.insert(match<HttpRequestEntity> {
                it.path == "/collect?email=${HttpPathRedactor.MASK}" && it.findingCount == 1 && it.connectionId == connectionRow
            })
        }
        coVerify { connectionDao.addFlags(connectionRow, ConnectionFlags.bit(ConnectionFlag.PII)) }
        val hour = hourly.single()
        assertEquals(1, hour.connections)
        assertEquals(1, hour.cleartextConnections)
        assertEquals(700L, hour.bytesOut)
        assertEquals(4_000L, hour.bytesIn)
        assertEquals(1, daily.single().connections)
        val alertTypes = published.map { it.title }
        assertTrue(alertTypes.toString(), alertTypes.any { it.contains("personal data") })
        coVerify { alertDao.insertIgnore(match { it.type == AlertType.CLEARTEXT_TRAFFIC }) }
        assertEquals(EngineStats(), recorder.stats.value)
    }

    @Test
    fun `flows to the virtual DNS server are not recorded as connections`() = runBlocking {
        val session = recorder.startSession(config)
        session.onConnections(
            listOf(snapshot(id = 2, dstIp = config.virtualDnsV4, dstPort = 53, protocol = AppProtocol.DNS, httpHost = null))
        )
        recorder.endSession(session)
        assertTrue(inserted.isEmpty())
        assertTrue(hourly.isEmpty())
    }

    @Test
    fun `unsettled connections are counted once the session ends`() = runBlocking {
        val session = recorder.startSession(config)
        session.onConnections(
            listOf(
                snapshot(
                    id = 3,
                    uid = ConnectionOwnerResolver.UID_UNKNOWN,
                    dstPort = 443,
                    protocol = AppProtocol.UNKNOWN,
                    httpHost = null,
                    endTime = null,
                    state = ConnectionState.CONNECTING,
                    bytesOut = 0,
                    bytesIn = 0,
                )
            )
        )
        recorder.endSession(session)
        assertEquals(1, inserted.size)
        coVerify { connectionDao.update(match { it.endTime != null && it.state == ConnectionState.CLOSED }) }
        assertEquals(1, hourly.single().connections)
    }
}
