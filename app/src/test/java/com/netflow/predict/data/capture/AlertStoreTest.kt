package com.netflow.predict.data.capture

import com.netflow.predict.data.local.dao.AlertDao
import com.netflow.predict.data.local.entity.AlertEntity
import com.netflow.predict.ui.state.AlertType
import com.netflow.predict.ui.state.Severity
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertStoreTest {

    private val dao = mockk<AlertDao>(relaxed = true)
    private val store = AlertStore(dao)

    private fun candidate(
        severity: Severity = Severity.HIGH,
        notify: Boolean = true,
        mode: AlertWriteMode = AlertWriteMode.UPSERT,
    ) = AlertCandidate(
        type = AlertType.LARGE_UPLOAD,
        severity = severity,
        title = "Large upload by Example",
        description = "Example sent 6 MB.",
        appId = 1,
        domain = "upload.example.org",
        connectionId = 10,
        dedupeKey = "LARGE_UPLOAD:1:0",
        timestamp = 5_000,
        notify = notify,
        mode = mode,
    )

    private fun existing(severity: Severity, dismissed: Boolean = false) = AlertEntity(
        id = 3,
        type = AlertType.LARGE_UPLOAD,
        severity = severity,
        title = "old",
        description = "old",
        appId = 1,
        domain = null,
        connectionId = null,
        createdAt = 1_000,
        isDismissed = dismissed,
        dedupeKey = "LARGE_UPLOAD:1:0",
    )

    @Test
    fun `new alerts are inserted and notified when they ask for it`() = runTest {
        coEvery { dao.findByDedupeKey(any()) } returns null
        coEvery { dao.insertIgnore(any()) } returns 42
        val notifiable = store.persist(listOf(candidate()))
        assertEquals(listOf(42L), notifiable.map { it.alertId })
        coVerify { dao.insertIgnore(match { it.dedupeKey == "LARGE_UPLOAD:1:0" && it.createdAt == 5_000L }) }
    }

    @Test
    fun `quiet alerts are inserted without notification`() = runTest {
        coEvery { dao.findByDedupeKey(any()) } returns null
        coEvery { dao.insertIgnore(any()) } returns 42
        assertTrue(store.persist(listOf(candidate(severity = Severity.LOW, notify = false))).isEmpty())
    }

    @Test
    fun `aggregated alerts refresh the existing row and keep the highest severity`() = runTest {
        coEvery { dao.findByDedupeKey(any()) } returns existing(Severity.HIGH)
        val notifiable = store.persist(listOf(candidate(severity = Severity.MEDIUM)))
        assertTrue("same day, already high: no second notification", notifiable.isEmpty())
        coVerify {
            dao.updateAggregated(
                id = 3,
                severity = Severity.HIGH,
                title = "Large upload by Example",
                description = "Example sent 6 MB.",
                connectionId = 10,
                timestamp = 5_000,
            )
        }
        coVerify(exactly = 0) { dao.insertIgnore(any()) }
    }

    @Test
    fun `escalation to high notifies unless the alert was dismissed`() = runTest {
        coEvery { dao.findByDedupeKey(any()) } returns existing(Severity.MEDIUM)
        assertEquals(listOf(3L), store.persist(listOf(candidate())).map { it.alertId })
        coEvery { dao.findByDedupeKey(any()) } returns existing(Severity.MEDIUM, dismissed = true)
        assertTrue(store.persist(listOf(candidate())).isEmpty())
    }

    @Test
    fun `insert-only alerts never touch an existing row`() = runTest {
        coEvery { dao.findByDedupeKey(any()) } returns existing(Severity.LOW)
        assertTrue(store.persist(listOf(candidate(mode = AlertWriteMode.INSERT_ONLY))).isEmpty())
        coVerify(exactly = 0) { dao.updateAggregated(any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { dao.insertIgnore(any()) }
    }
}
