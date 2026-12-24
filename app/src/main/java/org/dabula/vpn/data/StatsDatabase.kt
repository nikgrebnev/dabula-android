package org.dabula.vpn.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.dabula.vpn.model.AppTrafficTotal
import org.dabula.vpn.model.ExitTrafficTotal
import org.dabula.vpn.model.StatsDelta
import org.dabula.vpn.model.TrafficFormatter
import org.dabula.vpn.model.VolumeBucket

class StatsDatabase private constructor(
    context: Context,
    dbName: String = DB_NAME
) : SQLiteOpenHelper(context.applicationContext, dbName, null, DB_VERSION) {

    private val writeLock = Any()

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE $TABLE_TRAFFIC_BUCKETS (
              hour_epoch INTEGER NOT NULL,
              network_id TEXT NOT NULL,
              exit_ip TEXT NOT NULL,
              uid INTEGER NOT NULL,
              rx_bytes INTEGER NOT NULL DEFAULT 0,
              tx_bytes INTEGER NOT NULL DEFAULT 0,
              PRIMARY KEY (hour_epoch, network_id, exit_ip, uid)
            )
            """.trimIndent()
        )
        db.execSQL(
            "CREATE INDEX $INDEX_TRAFFIC_HOUR ON $TABLE_TRAFFIC_BUCKETS(hour_epoch)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Version 1 schema. Add incremental migrations here in future versions.
    }

    fun recordDeltas(
        deltas: List<StatsDelta>,
        nowSec: Long = System.currentTimeMillis() / 1000L
    ) {
        val nonEmpty = deltas.filter { it.rxBytes > 0L || it.txBytes > 0L }
        if (nonEmpty.isEmpty()) return

        val hourEpoch = TrafficFormatter.hourBucketEpoch(nowSec)
        synchronized(writeLock) {
            val db = writableDatabase
            db.beginTransaction()
            try {
                // API 26-29 ships SQLite 3.19-3.22 which does not support ON CONFLICT DO UPDATE.
                val insertIgnoreStmt = db.compileStatement(
                    """
                    INSERT OR IGNORE INTO $TABLE_TRAFFIC_BUCKETS
                    (hour_epoch, network_id, exit_ip, uid, rx_bytes, tx_bytes)
                    VALUES (?, ?, ?, ?, 0, 0)
                    """.trimIndent()
                )
                val updateStmt = db.compileStatement(
                    """
                    UPDATE $TABLE_TRAFFIC_BUCKETS
                    SET rx_bytes = rx_bytes + ?, tx_bytes = tx_bytes + ?
                    WHERE hour_epoch = ? AND network_id = ? AND exit_ip = ? AND uid = ?
                    """.trimIndent()
                )
                try {
                    for (delta in nonEmpty) {
                        val rx = delta.rxBytes.coerceAtLeast(0L)
                        val tx = delta.txBytes.coerceAtLeast(0L)
                        if (rx == 0L && tx == 0L) continue

                        insertIgnoreStmt.clearBindings()
                        insertIgnoreStmt.bindLong(1, hourEpoch)
                        insertIgnoreStmt.bindString(2, delta.networkId)
                        insertIgnoreStmt.bindString(3, delta.exitIp)
                        insertIgnoreStmt.bindLong(4, delta.uid.toLong())
                        insertIgnoreStmt.executeInsert()

                        updateStmt.clearBindings()
                        updateStmt.bindLong(1, rx)
                        updateStmt.bindLong(2, tx)
                        updateStmt.bindLong(3, hourEpoch)
                        updateStmt.bindString(4, delta.networkId)
                        updateStmt.bindString(5, delta.exitIp)
                        updateStmt.bindLong(6, delta.uid.toLong())
                        updateStmt.executeUpdateDelete()
                    }
                    db.setTransactionSuccessful()
                } finally {
                    insertIgnoreStmt.close()
                    updateStmt.close()
                }
            } finally {
                db.endTransaction()
            }
        }
    }

    fun queryVolumeBuckets(
        sinceEpochSec: Long,
        nowSec: Long,
        daily: Boolean,
        networkId: String? = null,
        exitIp: String? = null
    ): List<VolumeBucket> {
        val querySince = if (daily) {
            TrafficFormatter.dayBucketEpoch(sinceEpochSec)
        } else {
            TrafficFormatter.hourBucketEpoch(sinceEpochSec)
        }
        val queryUntil = TrafficFormatter.hourBucketEpoch(nowSec)
        if (queryUntil < querySince) return emptyList()

        val whereParts = mutableListOf("hour_epoch >= ?", "hour_epoch <= ?")
        val args = mutableListOf(querySince.toString(), queryUntil.toString())

        val cleanNetwork = networkId?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanNetwork != null) {
            whereParts.add("network_id = ?")
            args.add(cleanNetwork)
        }
        val cleanExit = exitIp?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanExit != null) {
            whereParts.add("exit_ip = ?")
            args.add(cleanExit)
        }

        val sql = """
            SELECT hour_epoch, SUM(rx_bytes), SUM(tx_bytes)
            FROM $TABLE_TRAFFIC_BUCKETS
            WHERE ${whereParts.joinToString(" AND ")}
            GROUP BY hour_epoch
            ORDER BY hour_epoch ASC
        """.trimIndent()

        val rows = ArrayList<VolumeBucket>()
        readableDatabase.rawQuery(sql, args.toTypedArray()).use { cursor ->
            while (cursor.moveToNext()) {
                rows.add(
                    VolumeBucket(
                        bucketStartSec = cursor.getLong(0),
                        rxBytes = cursor.getLong(1),
                        txBytes = cursor.getLong(2)
                    )
                )
            }
        }

        return if (daily) {
            TrafficFormatter.aggregateDailyBuckets(rows, sinceEpochSec, nowSec)
        } else {
            TrafficFormatter.aggregateHourlyBuckets(rows, sinceEpochSec, nowSec)
        }
    }

    fun queryTotalsByExit(
        sinceEpochSec: Long,
        networkId: String? = null
    ): List<ExitTrafficTotal> {
        val querySince = TrafficFormatter.hourBucketEpoch(sinceEpochSec)
        val whereParts = mutableListOf("hour_epoch >= ?")
        val args = mutableListOf(querySince.toString())

        val cleanNetwork = networkId?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanNetwork != null) {
            whereParts.add("network_id = ?")
            args.add(cleanNetwork)
        }

        val sql = """
            SELECT network_id, exit_ip, SUM(rx_bytes) AS total_rx, SUM(tx_bytes) AS total_tx
            FROM $TABLE_TRAFFIC_BUCKETS
            WHERE ${whereParts.joinToString(" AND ")}
            GROUP BY network_id, exit_ip
            ORDER BY (total_rx + total_tx) DESC, network_id ASC, exit_ip ASC
        """.trimIndent()

        val result = ArrayList<ExitTrafficTotal>()
        readableDatabase.rawQuery(sql, args.toTypedArray()).use { cursor ->
            while (cursor.moveToNext()) {
                result.add(
                    ExitTrafficTotal(
                        networkId = cursor.getString(0),
                        exitIp = cursor.getString(1),
                        rxBytes = cursor.getLong(2),
                        txBytes = cursor.getLong(3)
                    )
                )
            }
        }
        return result
    }

    fun queryTotalsByApp(
        sinceEpochSec: Long,
        networkId: String? = null,
        limit: Int = 50
    ): List<AppTrafficTotal> {
        if (limit <= 0) return emptyList()

        val querySince = TrafficFormatter.hourBucketEpoch(sinceEpochSec)
        val whereParts = mutableListOf("hour_epoch >= ?")
        val args = mutableListOf(querySince.toString())

        val cleanNetwork = networkId?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanNetwork != null) {
            whereParts.add("network_id = ?")
            args.add(cleanNetwork)
        }

        val sql = """
            SELECT uid, network_id, exit_ip, SUM(rx_bytes), SUM(tx_bytes)
            FROM $TABLE_TRAFFIC_BUCKETS
            WHERE ${whereParts.joinToString(" AND ")}
            GROUP BY uid, network_id, exit_ip
        """.trimIndent()

        class AppAccumulator(
            var rxBytes: Long = 0L,
            var txBytes: Long = 0L,
            var dominantBytes: Long = -1L,
            var primaryNetworkId: String = "",
            var primaryExitIp: String = ""
        )

        val byUid = LinkedHashMap<Int, AppAccumulator>()
        readableDatabase.rawQuery(sql, args.toTypedArray()).use { cursor ->
            while (cursor.moveToNext()) {
                val uid = cursor.getInt(0)
                val rowNet = cursor.getString(1)
                val rowExit = cursor.getString(2)
                val rowRx = cursor.getLong(3)
                val rowTx = cursor.getLong(4)
                val rowTotal = rowRx + rowTx

                val acc = byUid.getOrPut(uid) { AppAccumulator() }
                acc.rxBytes += rowRx
                acc.txBytes += rowTx
                if (rowTotal > acc.dominantBytes ||
                    (rowTotal == acc.dominantBytes &&
                        (rowNet < acc.primaryNetworkId ||
                            (rowNet == acc.primaryNetworkId && rowExit < acc.primaryExitIp)))
                ) {
                    acc.dominantBytes = rowTotal
                    acc.primaryNetworkId = rowNet
                    acc.primaryExitIp = rowExit
                }
            }
        }

        return byUid.entries
            .map { (uid, acc) ->
                AppTrafficTotal(
                    uid = uid,
                    primaryNetworkId = acc.primaryNetworkId,
                    primaryExitIp = acc.primaryExitIp,
                    rxBytes = acc.rxBytes,
                    txBytes = acc.txBytes
                )
            }
            .sortedWith(
                compareByDescending<AppTrafficTotal> { it.totalBytes }
                    .thenBy { it.uid }
            )
            .take(limit)
    }

    fun pruneOlderThan(
        keepDays: Int = 365,
        nowSec: Long = System.currentTimeMillis() / 1000L
    ) {
        val cutoffRaw = (nowSec - keepDays.toLong().coerceAtLeast(0L) * TrafficFormatter.SECONDS_PER_DAY)
            .coerceAtLeast(0L)
        val cutoff = TrafficFormatter.hourBucketEpoch(cutoffRaw)
        synchronized(writeLock) {
            writableDatabase.delete(
                TABLE_TRAFFIC_BUCKETS,
                "hour_epoch < ?",
                arrayOf(cutoff.toString())
            )
        }
    }

    fun resetAll() {
        synchronized(writeLock) {
            writableDatabase.delete(TABLE_TRAFFIC_BUCKETS, null, null)
        }
    }

    companion object {
        private const val DB_NAME = "dabula_stats.db"
        private const val DB_VERSION = 1
        private const val TABLE_TRAFFIC_BUCKETS = "traffic_buckets"
        private const val INDEX_TRAFFIC_HOUR = "idx_traffic_hour"

        @Volatile
        private var instance: StatsDatabase? = null

        fun getInstance(context: Context): StatsDatabase {
            instance?.let { return it }
            return synchronized(this) {
                instance?.let { return@synchronized it }
                val created = StatsDatabase(context.applicationContext)
                instance = created
                created
            }
        }
    }
}
