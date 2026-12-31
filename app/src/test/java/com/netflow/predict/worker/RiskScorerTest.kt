package com.netflow.predict.worker

import com.netflow.predict.ui.state.RiskLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RiskScorerTest {

    private val mb = 1_024L * 1_024L

    private fun input(
        connections: Int = 100,
        trackers: Int = 0,
        cleartext: Int = 0,
        bytesOut: Long = 1 * mb,
        screenOff: Long = 0,
        ai: List<AiUpload> = emptyList(),
        pii: Int = 0,
        newDomains: Int = 0,
        established: Boolean = true,
        last24h: Long = 0,
        baseline: Long = 0,
        baselineDays: Int = 0,
    ) = AppRiskInput(
        appId = 1,
        label = "Example",
        connections = connections,
        trackerConnections = trackers,
        cleartextConnections = cleartext,
        bytesOut = bytesOut,
        bytesOutScreenOff = screenOff,
        aiUploads = ai,
        piiRequests = pii,
        newDomainsToday = newDomains,
        establishedApp = established,
        uploadLast24h = last24h,
        baselineDailyUpload = baseline,
        baselineDays = baselineDays,
    )

    @Test
    fun `no traffic means unknown risk`() {
        val result = RiskScorer.score(input(connections = 0, bytesOut = 0))
        assertEquals(RiskLevel.UNKNOWN, result.level)
        assertEquals(0, result.score)
    }

    @Test
    fun `clean app is low risk without reasons`() {
        val result = RiskScorer.score(input())
        assertEquals(RiskLevel.LOW, result.level)
        assertEquals(0, result.score)
        assertTrue(result.reasons.isEmpty())
    }

    @Test
    fun `personal data in cleartext alone is medium risk and leads the reasons`() {
        val result = RiskScorer.score(input(pii = 3, cleartext = 5))
        assertEquals(55, result.score)
        assertEquals(RiskLevel.MEDIUM, result.level)
        assertEquals("Sent personal data without encryption (3 requests)", result.reasons.first())
    }

    @Test
    fun `several concerns add up to high risk`() {
        val result = RiskScorer.score(
            input(
                trackers = 60,
                pii = 1,
                ai = listOf(AiUpload("ChatGPT API (OpenAI)", 2 * mb)),
                bytesOut = 10 * mb,
                screenOff = 6 * mb,
            )
        )
        assertEquals(100, result.score)
        assertEquals(RiskLevel.HIGH, result.level)
        assertTrue(result.reasons.any { it.contains("ChatGPT API (OpenAI)") })
        assertTrue(result.reasons.any { it.startsWith("60% of its connections") })
        assertTrue(result.reasons.any { it.startsWith("60% of its uploads") })
    }

    @Test
    fun `tracker share needs enough connections to count`() {
        assertEquals(0, RiskScorer.score(input(connections = 10, trackers = 9)).score)
        assertEquals(12, RiskScorer.score(input(connections = 40, trackers = 12)).score)
    }

    @Test
    fun `new domain bursts count only for established apps`() {
        val established = RiskScorer.score(input(newDomains = 25, established = true))
        assertTrue(RiskSignal.NEW_DOMAIN_BURST in established.signals)
        val fresh = RiskScorer.score(input(newDomains = 25, established = false))
        assertFalse(RiskSignal.NEW_DOMAIN_BURST in fresh.signals)
        assertEquals(0, fresh.score)
    }

    @Test
    fun `data spike needs a baseline and a large absolute upload`() {
        val spike = input(last24h = 100 * mb, baseline = 10 * mb, baselineDays = 5)
        assertTrue(RiskScorer.isSpike(spike))
        assertTrue(RiskSignal.DATA_SPIKE in RiskScorer.score(spike).signals)
        assertTrue(RiskScorer.score(spike).reasons.single().startsWith("Uploaded 10.0×"))
        assertFalse(RiskScorer.isSpike(spike.copy(baselineDays = 2)))
        assertFalse(RiskScorer.isSpike(spike.copy(uploadLast24h = 15 * mb, baselineDailyUpload = 1 * mb)))
        assertFalse(RiskScorer.isSpike(spike.copy(uploadLast24h = 30 * mb)))
    }

    @Test
    fun `device summary is led by the riskiest app`() {
        val results = listOf(
            AppRiskResult(1, 80, RiskLevel.HIGH, listOf("Sent personal data without encryption (2 requests)"), emptySet()),
            AppRiskResult(2, 40, RiskLevel.MEDIUM, listOf("Uses unencrypted connections (3 connections)"), emptySet()),
            AppRiskResult(3, 0, RiskLevel.LOW, emptyList(), emptySet()),
        )
        val device = RiskScorer.summarize(results, mapOf(1L to "Tracky", 2L to "Other", 3L to "Clean"))
        assertEquals(68, device.score)
        assertEquals(RiskLevel.HIGH, device.level)
        assertEquals(2, device.appsAtRisk)
        assertEquals("2 apps need attention: Tracky sent personal data without encryption (2 requests).", device.headline)
    }

    @Test
    fun `device summary without traffic asks for more data`() {
        val device = RiskScorer.summarize(listOf(AppRiskResult(1, 0, RiskLevel.UNKNOWN, emptyList(), emptySet())), emptyMap())
        assertEquals(RiskLevel.UNKNOWN, device.level)
        assertTrue(device.headline.startsWith("Not enough traffic yet"))
    }

    @Test
    fun `quiet devices get a reassuring headline`() {
        val device = RiskScorer.summarize(listOf(AppRiskResult(1, 10, RiskLevel.LOW, listOf("x"), emptySet())), mapOf(1L to "A"))
        assertEquals(RiskLevel.LOW, device.level)
        assertEquals("No significant privacy risks in the last 7 days.", device.headline)
    }

    @Test
    fun `non-verb reasons are phrased for the headline`() {
        val results = listOf(AppRiskResult(1, 35, RiskLevel.MEDIUM, listOf("62% of its uploads happen while the screen is off"), emptySet()))
        val device = RiskScorer.summarize(results, mapOf(1L to "Backup"))
        assertEquals("1 app needs attention: for Backup, 62% of its uploads happen while the screen is off.", device.headline)
    }
}
