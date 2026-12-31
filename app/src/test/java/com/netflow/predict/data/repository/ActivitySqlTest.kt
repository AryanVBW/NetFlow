package com.netflow.predict.data.repository

import com.netflow.predict.data.capture.ConnectionFlags
import com.netflow.predict.ui.state.ActivityFilter
import com.netflow.predict.ui.state.ConnectionFlag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActivitySqlTest {

    @Test
    fun `first page has no keyset condition and orders newest first`() {
        val statement = ActivitySql.connections(ConnectionQuery(), key = null, newer = false, inclusive = false, limit = 50)
        assertFalse(statement.sql.contains("WHERE"))
        assertTrue(statement.sql.endsWith("ORDER BY c.startTime DESC, c.id DESC LIMIT ?"))
        assertEquals(listOf<Any>(50), statement.args)
    }

    @Test
    fun `older pages continue strictly after the key`() {
        val statement = ActivitySql.connections(ConnectionQuery(), TimeKey(1_000, 7), newer = false, inclusive = false, limit = 50)
        assertTrue(statement.sql.contains("c.startTime <= ? AND (c.startTime < ? OR c.id < ?)"))
        assertEquals(listOf<Any>(1_000L, 1_000L, 7L, 50), statement.args)
    }

    @Test
    fun `refresh from a key includes the key row and prepend loads newer rows ascending`() {
        val refresh = ActivitySql.connections(ConnectionQuery(), TimeKey(1_000, 7), newer = false, inclusive = true, limit = 10)
        assertTrue(refresh.sql.contains("(c.startTime < ? OR c.id <= ?)"))
        val prepend = ActivitySql.connections(ConnectionQuery(), TimeKey(1_000, 7), newer = true, inclusive = false, limit = 10)
        assertTrue(prepend.sql.contains("c.startTime >= ? AND (c.startTime > ? OR c.id > ?)"))
        assertTrue(prepend.sql.endsWith("ORDER BY c.startTime ASC, c.id ASC LIMIT ?"))
    }

    @Test
    fun `filters become flag-bit tests served by the index`() {
        assertEquals(0, ActivitySql.flagMask(ActivityFilter.ALL))
        assertEquals(ConnectionFlags.bit(ConnectionFlag.TRACKER), ActivitySql.flagMask(ActivityFilter.TRACKERS))
        assertEquals(ConnectionFlags.bit(ConnectionFlag.AI_SERVICE), ActivitySql.flagMask(ActivityFilter.AI))
        assertEquals(ConnectionFlags.bit(ConnectionFlag.CLEARTEXT), ActivitySql.flagMask(ActivityFilter.CLEARTEXT))
        assertEquals(ConnectionFlags.bit(ConnectionFlag.BLOCKED), ActivitySql.flagMask(ActivityFilter.BLOCKED))
        assertEquals(ConnectionFlags.SYSTEM_APP, ActivitySql.flagMask(ActivityFilter.SYSTEM))
        val flagged = ActivitySql.flagMask(ActivityFilter.FLAGGED)
        assertTrue(ConnectionFlags.has(flagged, ConnectionFlag.PII))
        assertFalse("informational flags are not 'flagged'", ConnectionFlags.has(flagged, ConnectionFlag.BACKGROUND))
        assertFalse(ConnectionFlags.has(flagged, ConnectionFlag.ECH))

        val statement = ActivitySql.connections(ConnectionQuery(filter = ActivityFilter.AI, appId = 3), null, false, false, 20)
        assertTrue(statement.sql.contains("WHERE (c.flags & ?) != 0 AND c.appId = ?"))
        assertEquals(listOf<Any>(ConnectionFlags.bit(ConnectionFlag.AI_SERVICE), 3L, 20), statement.args)
    }

    @Test
    fun `hostname search goes through the domains table with escaped wildcards`() {
        val statement = ActivitySql.connections(ConnectionQuery(search = " Ads_100% "), null, false, false, 20)
        assertTrue(statement.sql.contains("c.domainId IN (SELECT id FROM domains WHERE name LIKE ? ESCAPE '\\')"))
        assertFalse(statement.sql.contains("c.dstIp LIKE"))
        assertEquals("%ads\\_100\\%%", statement.args[0])
    }

    @Test
    fun `ip-like search also matches destination addresses`() {
        val statement = ActivitySql.connections(ConnectionQuery(search = "142.250"), null, false, false, 20)
        assertTrue(statement.sql.contains("OR c.dstIp LIKE ? ESCAPE '\\'"))
        assertEquals(listOf<Any>("%142.250%", "%142.250%", 20), statement.args)
        assertTrue(ActivitySql.looksLikeIp("2001:db8::"))
        assertFalse(ActivitySql.looksLikeIp("google"))
    }

    @Test
    fun `dns pages filter by app and domain`() {
        val statement = ActivitySql.dns(DnsQuery(appId = 4, search = "example"), TimeKey(5, 6), newer = false, inclusive = false, limit = 30)
        assertTrue(statement.sql.contains("q.timestamp <= ? AND (q.timestamp < ? OR q.id < ?) AND q.appId = ? AND q.domain LIKE ? ESCAPE '\\'"))
        assertEquals(listOf<Any>(5L, 5L, 6L, 4L, "%example%", 30), statement.args)
    }
}
