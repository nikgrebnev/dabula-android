package org.dabula.vpn.model

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

data class StatsDelta(
    val networkId: String,
    val exitIp: String,
    val uid: Int,
    val rxBytes: Long,
    val txBytes: Long
) {
    companion object {
        fun parseListJson(raw: String): List<StatsDelta> {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed == "null") {
                return emptyList()
            }
            val arr = if (trimmed.startsWith("[")) {
                JSONArray(trimmed)
            } else {
                JSONObject(trimmed).optJSONArray("deltas") ?: JSONArray()
            }
            return buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    add(
                        StatsDelta(
                            networkId = item.optString("network_id", "").trim(),
                            exitIp = item.optString("exit_ip", "").trim(),
                            uid = item.optInt("uid", -1),
                            rxBytes = item.optLong("rx_bytes", 0L).coerceAtLeast(0L),
                            txBytes = item.optLong("tx_bytes", 0L).coerceAtLeast(0L)
                        )
                    )
                }
            }
        }
    }
}

data class LiveSpeedPoint(
    val tsSec: Long,
    val rxBps: Long,
    val txBps: Long
)

data class LiveExitSummary(
    val networkId: String,
    val exitIp: String,
    val rxBps: Long,
    val txBps: Long,
    val rxBytes: Long,
    val txBytes: Long
)

data class LiveStatsSnapshot(
    val windowSec: Int,
    val points: List<LiveSpeedPoint>,
    val exits: List<LiveExitSummary>,
    val totalRxBps: Long,
    val totalTxBps: Long
) {
    companion object {
        fun fromJson(raw: String): LiveStatsSnapshot {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed == "null") {
                return LiveStatsSnapshot(
                    windowSec = 0,
                    points = emptyList(),
                    exits = emptyList(),
                    totalRxBps = 0L,
                    totalTxBps = 0L
                )
            }
            val obj = JSONObject(trimmed)
            val windowSec = obj.optInt("window_sec", 0)

            val pointsArr = obj.optJSONArray("points") ?: JSONArray()
            val points = buildList(pointsArr.length()) {
                for (i in 0 until pointsArr.length()) {
                    val item = pointsArr.optJSONObject(i) ?: continue
                    val tsSec = if (item.has("ts_sec")) {
                        item.optLong("ts_sec", 0L)
                    } else {
                        item.optLong("ts", 0L)
                    }
                    add(
                        LiveSpeedPoint(
                            tsSec = tsSec,
                            rxBps = item.optLong("rx_bps", 0L).coerceAtLeast(0L),
                            txBps = item.optLong("tx_bps", 0L).coerceAtLeast(0L)
                        )
                    )
                }
            }

            val exitsArr = obj.optJSONArray("exits") ?: JSONArray()
            val exits = buildList(exitsArr.length()) {
                for (i in 0 until exitsArr.length()) {
                    val item = exitsArr.optJSONObject(i) ?: continue
                    add(
                        LiveExitSummary(
                            networkId = item.optString("network_id", "").trim(),
                            exitIp = item.optString("exit_ip", "").trim(),
                            rxBps = item.optLong("rx_bps", 0L).coerceAtLeast(0L),
                            txBps = item.optLong("tx_bps", 0L).coerceAtLeast(0L),
                            rxBytes = item.optLong("rx_bytes", 0L).coerceAtLeast(0L),
                            txBytes = item.optLong("tx_bytes", 0L).coerceAtLeast(0L)
                        )
                    )
                }
            }

            val totalRxBps = if (obj.has("total_rx_bps")) {
                obj.optLong("total_rx_bps", 0L).coerceAtLeast(0L)
            } else if (exits.isNotEmpty()) {
                exits.sumOf { it.rxBps }
            } else {
                points.lastOrNull()?.rxBps ?: 0L
            }

            val totalTxBps = if (obj.has("total_tx_bps")) {
                obj.optLong("total_tx_bps", 0L).coerceAtLeast(0L)
            } else if (exits.isNotEmpty()) {
                exits.sumOf { it.txBps }
            } else {
                points.lastOrNull()?.txBps ?: 0L
            }

            return LiveStatsSnapshot(
                windowSec = windowSec,
                points = points,
                exits = exits,
                totalRxBps = totalRxBps,
                totalTxBps = totalTxBps
            )
        }
    }
}

data class VolumeBucket(
    val bucketStartSec: Long,
    val rxBytes: Long,
    val txBytes: Long
) {
    val totalBytes: Long get() = rxBytes + txBytes
}

data class ExitTrafficTotal(
    val networkId: String,
    val exitIp: String,
    val rxBytes: Long,
    val txBytes: Long
) {
    val totalBytes: Long get() = rxBytes + txBytes
}

data class AppTrafficTotal(
    val uid: Int,
    val primaryNetworkId: String,
    val primaryExitIp: String,
    val rxBytes: Long,
    val txBytes: Long
) {
    val totalBytes: Long get() = rxBytes + txBytes
}

object TrafficFormatter {
    const val SECONDS_PER_HOUR = 3600L
    const val SECONDS_PER_DAY = 86_400L

    private const val KB = 1024L
    private const val MB = KB * 1024L
    private const val GB = MB * 1024L
    private const val TB = GB * 1024L

    private const val KBPS = 1000L
    private const val MBPS = KBPS * 1000L
    private const val GBPS = MBPS * 1000L

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        if (bytes < KB) return "$bytes B"
        if (bytes < MB) return String.format(Locale.US, "%.1f KB", bytes / KB.toDouble())
        if (bytes < GB) return String.format(Locale.US, "%.2f MB", bytes / MB.toDouble())
        if (bytes < TB) return String.format(Locale.US, "%.2f GB", bytes / GB.toDouble())
        return String.format(Locale.US, "%.2f TB", bytes / TB.toDouble())
    }

    fun formatBps(bps: Long): String {
        if (bps <= 0L) return "0 bps"
        if (bps < KBPS) return "$bps bps"
        if (bps < MBPS) {
            val kbps = bps / KBPS.toDouble()
            return if (kbps >= 10.0) {
                String.format(Locale.US, "%.0f Kbps", kbps)
            } else {
                String.format(Locale.US, "%.1f Kbps", kbps)
            }
        }
        if (bps < GBPS) return String.format(Locale.US, "%.1f Mbps", bps / MBPS.toDouble())
        return String.format(Locale.US, "%.2f Gbps", bps / GBPS.toDouble())
    }

    fun hourBucketEpoch(nowSec: Long): Long {
        if (nowSec <= 0L) return 0L
        return nowSec - (nowSec % SECONDS_PER_HOUR)
    }

    fun dayBucketEpoch(nowSec: Long): Long {
        if (nowSec <= 0L) return 0L
        return nowSec - (nowSec % SECONDS_PER_DAY)
    }

    fun aggregateHourlyBuckets(
        buckets: List<VolumeBucket>,
        sinceEpochSec: Long,
        nowSec: Long
    ): List<VolumeBucket> {
        return aggregateBuckets(
            buckets = buckets,
            sinceEpochSec = sinceEpochSec,
            nowSec = nowSec,
            stepSec = SECONDS_PER_HOUR,
            align = ::hourBucketEpoch
        )
    }

    fun aggregateDailyBuckets(
        buckets: List<VolumeBucket>,
        sinceEpochSec: Long,
        nowSec: Long
    ): List<VolumeBucket> {
        return aggregateBuckets(
            buckets = buckets,
            sinceEpochSec = sinceEpochSec,
            nowSec = nowSec,
            stepSec = SECONDS_PER_DAY,
            align = ::dayBucketEpoch
        )
    }

    private inline fun aggregateBuckets(
        buckets: List<VolumeBucket>,
        sinceEpochSec: Long,
        nowSec: Long,
        stepSec: Long,
        align: (Long) -> Long
    ): List<VolumeBucket> {
        val startBucket = align(sinceEpochSec)
        val endBucket = align(nowSec)
        if (endBucket < startBucket) return emptyList()

        val totals = HashMap<Long, LongArray>()
        for (bucket in buckets) {
            val aligned = align(bucket.bucketStartSec)
            if (aligned < startBucket || aligned > endBucket) continue
            val pair = totals.getOrPut(aligned) { LongArray(2) }
            pair[0] += bucket.rxBytes.coerceAtLeast(0L)
            pair[1] += bucket.txBytes.coerceAtLeast(0L)
        }

        val count = (((endBucket - startBucket) / stepSec) + 1L).toInt().coerceAtLeast(0)
        return buildList(count) {
            var cursor = startBucket
            while (cursor <= endBucket) {
                val pair = totals[cursor]
                add(
                    VolumeBucket(
                        bucketStartSec = cursor,
                        rxBytes = pair?.get(0) ?: 0L,
                        txBytes = pair?.get(1) ?: 0L
                    )
                )
                cursor += stepSec
            }
        }
    }
}
