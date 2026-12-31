package com.netflow.predict.data.repository

import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.room.InvalidationTracker
import androidx.room.RoomDatabase
import androidx.sqlite.db.SimpleSQLiteQuery
import com.netflow.predict.data.capture.ConnectionFlags
import com.netflow.predict.data.local.NetFlowDatabase
import com.netflow.predict.data.local.entity.ConnectionListRow
import com.netflow.predict.data.local.entity.DnsListRow
import com.netflow.predict.ui.state.ActivityFilter
import com.netflow.predict.ui.state.ConnectionFlag
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

// ═════════════════════════════════════════════════════════════════════════════
//  Activity lists: newest-first keyset pagination over connections and DNS queries.
//
//  Pages are loaded with `WHERE (time, id) < key ORDER BY time DESC, id DESC LIMIT n` on
//  the time index, so a page costs the same at row 100 as at row 500 000 and no COUNT(*)
//  runs on refresh (Room's LIMIT/OFFSET source counts the whole result every time the
//  recorder writes). Filters are flag bits that live in the same index.
// ═════════════════════════════════════════════════════════════════════════════

/** Position in a newest-first list. */
data class TimeKey(val time: Long, val id: Long)

/** Which connections the Activity list shows. */
data class ConnectionQuery(
    val filter: ActivityFilter = ActivityFilter.ALL,
    val appId: Long? = null,
    /** Free-text search on hostnames (and IP addresses when it looks like one); blank = none. */
    val search: String = "",
)

/** Which DNS queries the Activity list shows. */
data class DnsQuery(
    val appId: Long? = null,
    val search: String = "",
)

/** A built SQL statement and its bind arguments. */
class SqlStatement(val sql: String, val args: List<Any>)

/** Builds the keyset page statements; pure, so the SQL is unit-tested. */
object ActivitySql {

    /** Flags that make a connection worth a look (BACKGROUND and ECH are informational only). */
    val FLAGGED_MASK: Int = ConnectionFlags.of(
        ConnectionFlag.TRACKER,
        ConnectionFlag.AI_SERVICE,
        ConnectionFlag.CLEARTEXT,
        ConnectionFlag.PII,
        ConnectionFlag.LARGE_UPLOAD,
        ConnectionFlag.DNS_BYPASS,
        ConnectionFlag.DIRECT_IP,
        ConnectionFlag.BLOCKED,
    )

    fun flagMask(filter: ActivityFilter): Int = when (filter) {
        ActivityFilter.ALL -> 0
        ActivityFilter.FLAGGED -> FLAGGED_MASK
        ActivityFilter.TRACKERS -> ConnectionFlags.bit(ConnectionFlag.TRACKER)
        ActivityFilter.AI -> ConnectionFlags.bit(ConnectionFlag.AI_SERVICE)
        ActivityFilter.CLEARTEXT -> ConnectionFlags.bit(ConnectionFlag.CLEARTEXT)
        ActivityFilter.SYSTEM -> ConnectionFlags.SYSTEM_APP
        ActivityFilter.BLOCKED -> ConnectionFlags.bit(ConnectionFlag.BLOCKED)
    }

    /** Escapes LIKE wildcards; use with `ESCAPE '\'`. */
    fun likePattern(text: String): String =
        "%" + text.trim().lowercase()
            .replace("\\", "\\\\")
            .replace("%", "\\%")
            .replace("_", "\\_") + "%"

    /** True when [text] could be (part of) an IP address. */
    fun looksLikeIp(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        return t.all { it.isDigit() || it == '.' } ||
            (t.contains(':') && t.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' })
    }

    fun connections(query: ConnectionQuery, key: TimeKey?, newer: Boolean, inclusive: Boolean, limit: Int): SqlStatement {
        val where = ArrayList<String>()
        val args = ArrayList<Any>()
        keyset(where, args, column = "c.startTime", id = "c.id", key = key, newer = newer, inclusive = inclusive)
        val mask = flagMask(query.filter)
        if (mask != 0) {
            where += "(c.flags & ?) != 0"
            args += mask
        }
        query.appId?.let {
            where += "c.appId = ?"
            args += it
        }
        if (query.search.isNotBlank()) {
            val pattern = likePattern(query.search)
            if (looksLikeIp(query.search)) {
                where += "(c.domainId IN (SELECT id FROM domains WHERE name LIKE ? ESCAPE '\\') OR c.dstIp LIKE ? ESCAPE '\\')"
                args += pattern
                args += pattern
            } else {
                where += "c.domainId IN (SELECT id FROM domains WHERE name LIKE ? ESCAPE '\\')"
                args += pattern
            }
        }
        val order = if (newer) "ASC" else "DESC"
        val sql = buildString {
            append("SELECT c.id, c.appId, c.uid, a.packageName AS packageName, a.label AS appLabel, ")
            append("a.isSystem AS appIsSystem, c.host, c.dstIp, c.dstPort, c.transport, c.appProtocol, ")
            append("c.tlsVersion, c.category, d.organization AS organization, c.startTime, c.endTime, ")
            append("c.bytesOut, c.bytesIn, c.flags ")
            append("FROM connections c LEFT JOIN apps a ON a.id = c.appId LEFT JOIN domains d ON d.id = c.domainId")
            if (where.isNotEmpty()) append(" WHERE ").append(where.joinToString(" AND "))
            append(" ORDER BY c.startTime ").append(order).append(", c.id ").append(order)
            append(" LIMIT ?")
        }
        args += limit
        return SqlStatement(sql, args)
    }

    fun dns(query: DnsQuery, key: TimeKey?, newer: Boolean, inclusive: Boolean, limit: Int): SqlStatement {
        val where = ArrayList<String>()
        val args = ArrayList<Any>()
        keyset(where, args, column = "q.timestamp", id = "q.id", key = key, newer = newer, inclusive = inclusive)
        query.appId?.let {
            where += "q.appId = ?"
            args += it
        }
        if (query.search.isNotBlank()) {
            where += "q.domain LIKE ? ESCAPE '\\'"
            args += likePattern(query.search)
        }
        val order = if (newer) "ASC" else "DESC"
        val sql = buildString {
            append("SELECT q.id, q.appId, q.uid, a.packageName AS packageName, a.label AS appLabel, ")
            append("a.isSystem AS appIsSystem, q.domain, q.queryType, q.responseCode, q.answers, q.timestamp, ")
            append("q.latencyMs, q.blocked, q.category ")
            append("FROM dns_queries q LEFT JOIN apps a ON a.id = q.appId")
            if (where.isNotEmpty()) append(" WHERE ").append(where.joinToString(" AND "))
            append(" ORDER BY q.timestamp ").append(order).append(", q.id ").append(order)
            append(" LIMIT ?")
        }
        args += limit
        return SqlStatement(sql, args)
    }

    /** `time < t OR (time = t AND id < i)` written so the time index serves the range. */
    private fun keyset(
        where: MutableList<String>,
        args: MutableList<Any>,
        column: String,
        id: String,
        key: TimeKey?,
        newer: Boolean,
        inclusive: Boolean,
    ) {
        key ?: return
        val strict = if (newer) ">" else "<"
        val loose = if (newer) ">=" else "<="
        val idOp = if (inclusive) loose else strict
        where += "$column $loose ? AND ($column $strict ? OR $id $idOp ?)"
        args += key.time
        args += key.time
        args += key.id
    }
}

/**
 * Keyset [PagingSource] for newest-first lists. Invalidates itself when any of [tables] changes.
 * Refresh keeps the viewport: it restarts half a load above the last accessed item, or at the
 * top when the user is near it (so new rows appear).
 */
class KeysetPagingSource<V : Any>(
    private val db: RoomDatabase,
    tables: Array<String>,
    private val keyOf: (V) -> TimeKey,
    private val query: suspend (key: TimeKey?, newer: Boolean, inclusive: Boolean, limit: Int) -> List<V>,
) : PagingSource<TimeKey, V>() {

    private val registered = AtomicBoolean(false)
    private val observer = object : InvalidationTracker.Observer(tables) {
        override fun onInvalidated(tables: Set<String>) = invalidate()
    }

    override suspend fun load(params: LoadParams<TimeKey>): LoadResult<TimeKey, V> = withContext(Dispatchers.IO) {
        try {
            registerObserver()
            when (params) {
                is LoadParams.Refresh -> refresh(params.key, params.loadSize)
                is LoadParams.Append -> {
                    val rows = query(params.key, false, false, params.loadSize)
                    page(rows, prevKey = rows.firstOrNull()?.let(keyOf), full = rows.size >= params.loadSize)
                }
                is LoadParams.Prepend -> {
                    val rows = query(params.key, true, false, params.loadSize).asReversed()
                    LoadResult.Page(
                        data = rows,
                        prevKey = if (rows.size >= params.loadSize) keyOf(rows.first()) else null,
                        nextKey = rows.lastOrNull()?.let(keyOf),
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LoadResult.Error(e)
        }
    }

    private suspend fun refresh(key: TimeKey?, loadSize: Int): LoadResult<TimeKey, V> {
        if (key != null) {
            val rows = query(key, false, true, loadSize)
            if (rows.isNotEmpty()) return page(rows, prevKey = keyOf(rows.first()), full = rows.size >= loadSize)
        }
        val rows = query(null, false, false, loadSize)
        return page(rows, prevKey = null, full = rows.size >= loadSize)
    }

    private fun page(rows: List<V>, prevKey: TimeKey?, full: Boolean): LoadResult.Page<TimeKey, V> =
        LoadResult.Page(data = rows, prevKey = prevKey, nextKey = if (full) keyOf(rows.last()) else null)

    override fun getRefreshKey(state: PagingState<TimeKey, V>): TimeKey? {
        val anchor = state.anchorPosition ?: return null
        val target = anchor - state.config.initialLoadSize / 2
        if (target <= 0) return null
        return state.closestItemToPosition(target)?.let(keyOf)
    }

    private fun registerObserver() {
        if (!registered.compareAndSet(false, true)) return
        db.invalidationTracker.addObserver(observer)
        registerInvalidatedCallback { db.invalidationTracker.removeObserver(observer) }
    }
}

/** Paged Activity lists. */
@Singleton
class ActivityRepository @Inject constructor(
    private val db: NetFlowDatabase,
) {
    fun connections(query: ConnectionQuery): Flow<PagingData<ConnectionListRow>> =
        Pager(config = CONFIG) {
            KeysetPagingSource(
                db = db,
                tables = arrayOf("connections", "apps", "domains"),
                keyOf = { TimeKey(it.startTime, it.id) },
                query = { key, newer, inclusive, limit ->
                    val statement = ActivitySql.connections(query = query, key = key, newer = newer, inclusive = inclusive, limit = limit)
                    db.connectionDao().queryPage(SimpleSQLiteQuery(statement.sql, statement.args.toTypedArray()))
                },
            )
        }.flow

    fun dnsQueries(query: DnsQuery): Flow<PagingData<DnsListRow>> =
        Pager(config = CONFIG) {
            KeysetPagingSource(
                db = db,
                tables = arrayOf("dns_queries", "apps"),
                keyOf = { TimeKey(it.timestamp, it.id) },
                query = { key, newer, inclusive, limit ->
                    val statement = ActivitySql.dns(query = query, key = key, newer = newer, inclusive = inclusive, limit = limit)
                    db.dnsQueryDao().queryPage(SimpleSQLiteQuery(statement.sql, statement.args.toTypedArray()))
                },
            )
        }.flow

    private companion object {
        val CONFIG = PagingConfig(pageSize = 50, prefetchDistance = 50, enablePlaceholders = false, initialLoadSize = 100)
    }
}
