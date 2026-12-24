package org.dabula.vpn

import org.dabula.vpn.model.LiveStatsSnapshot
import org.dabula.vpn.model.StatsDelta
import org.dabula.vpn.model.TrafficFormatter
import org.dabula.vpn.model.VolumeBucket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToLong

class StatsModelsTest {

    @Test
    fun parsesStatsDeltaListJson() {
        val raw = """
            {
              "deltas": [
                {"network_id": "net-eu", "exit_ip": "10.99.0.10", "uid": 10245, "rx_bytes": 12345, "tx_bytes": 6789},
                {"network_id": "net-us", "exit_ip": "10.99.0.11", "uid": 10280, "rx_bytes": 0, "tx_bytes": 512}
              ]
            }
        """.trimIndent()

        val deltas = StatsDelta.parseListJson(raw)

        assertEquals(2, deltas.size)
        assertEquals(StatsDelta("net-eu", "10.99.0.10", 10245, 12345L, 6789L), deltas[0])
        assertEquals(StatsDelta("net-us", "10.99.0.11", 10280, 0L, 512L), deltas[1])
    }

    @Test
    fun defaultsMissingUidInStatsDeltaToMinusOne() {
        val raw = """{"deltas":[{"network_id":"net-eu","exit_ip":"10.99.0.10","rx_bytes":100,"tx_bytes":50}]}"""
        val deltas = StatsDelta.parseListJson(raw)
        assertEquals(1, deltas.size)
        assertEquals(-1, deltas[0].uid)
    }

    @Test
    fun parsesEmptyOrBlankStatsDeltaListJson() {
        assertTrue(StatsDelta.parseListJson("").isEmpty())
        assertTrue(StatsDelta.parseListJson("null").isEmpty())
        assertTrue(StatsDelta.parseListJson("""{"deltas":[]}""").isEmpty())
    }

    @Test
    fun parsesLiveStatsSnapshotJson() {
        val raw = """
            {
              "window_sec": 60,
              "total_rx_bps": 1536000,
              "total_tx_bps": 256000,
              "points": [
                {"ts_sec": 1700000001, "rx_bps": 1024000, "tx_bps": 128000},
                {"ts_sec": 1700000002, "rx_bps": 1536000, "tx_bps": 256000}
              ],
              "exits": [
                {"network_id": "net-eu", "exit_ip": "10.99.0.10", "rx_bps": 1536000, "tx_bps": 256000, "rx_bytes": 9000000, "tx_bytes": 1200000}
              ]
            }
        """.trimIndent()

        val snap = LiveStatsSnapshot.fromJson(raw)

        assertEquals(60, snap.windowSec)
        assertEquals(1536000L, snap.totalRxBps)
        assertEquals(256000L, snap.totalTxBps)
        assertEquals(2, snap.points.size)
        assertEquals(1700000001L, snap.points[0].tsSec)
        assertEquals(1024000L, snap.points[0].rxBps)
        assertEquals(128000L, snap.points[0].txBps)
        assertEquals(1, snap.exits.size)
        assertEquals("net-eu", snap.exits[0].networkId)
        assertEquals("10.99.0.10", snap.exits[0].exitIp)
        assertEquals(9000000L, snap.exits[0].rxBytes)
        assertEquals(1200000L, snap.exits[0].txBytes)
    }

    @Test
    fun fallsBackTotalSpeedFromExitsWhenOmitted() {
        val raw = """
            {
              "window_sec": 60,
              "points": [],
              "exits": [
                {"network_id": "net-1", "exit_ip": "10.99.0.10", "rx_bps": 300, "tx_bps": 100, "rx_bytes": 10, "tx_bytes": 5},
                {"network_id": "net-1", "exit_ip": "10.99.0.11", "rx_bps": 700, "tx_bps": 200, "rx_bytes": 20, "tx_bytes": 10}
              ]
            }
        """.trimIndent()

        val snap = LiveStatsSnapshot.fromJson(raw)

        assertEquals(1000L, snap.totalRxBps)
        assertEquals(300L, snap.totalTxBps)
    }

    @Test
    fun formatsBytesCorrectly() {
        assertEquals("0 B", TrafficFormatter.formatBytes(0L))
        assertEquals("0 B", TrafficFormatter.formatBytes(-10L))
        assertEquals("512 B", TrafficFormatter.formatBytes(512L))
        assertEquals("12.4 KB", TrafficFormatter.formatBytes((12.4 * 1024).roundToLong()))
        assertEquals("1.25 MB", TrafficFormatter.formatBytes((1.25 * 1024 * 1024).roundToLong()))
        assertEquals("2.40 GB", TrafficFormatter.formatBytes((2.40 * 1024 * 1024 * 1024).roundToLong()))
    }

    @Test
    fun formatsBpsCorrectly() {
        assertEquals("0 bps", TrafficFormatter.formatBps(0L))
        assertEquals("0 bps", TrafficFormatter.formatBps(-5L))
        assertEquals("500 bps", TrafficFormatter.formatBps(500L))
        assertEquals("1.5 Kbps", TrafficFormatter.formatBps(1_500L))
        assertEquals("450 Kbps", TrafficFormatter.formatBps(450_000L))
        assertEquals("12.4 Mbps", TrafficFormatter.formatBps(12_400_000L))
        assertEquals("1.20 Gbps", TrafficFormatter.formatBps(1_200_000_000L))
    }

    @Test
    fun alignsHourAndDayBucketEpochs() {
        assertEquals(1700002800L, TrafficFormatter.hourBucketEpoch(1700002800L))
        assertEquals(1700002800L, TrafficFormatter.hourBucketEpoch(1700002800L + 1845L))
        assertEquals(0L, TrafficFormatter.hourBucketEpoch(-100L))

        val dayAligned = 1700006400L // 2023-11-15T00:00:00Z
        assertEquals(dayAligned, TrafficFormatter.dayBucketEpoch(dayAligned))
        assertEquals(dayAligned, TrafficFormatter.dayBucketEpoch(dayAligned + 43_210L))
    }

    @Test
    fun aggregatesHourlyBuckets24hWithZeroFilledGaps() {
        val startHour = 1700002800L
        val endHour = startHour + 23 * TrafficFormatter.SECONDS_PER_HOUR

        val sparse = listOf(
            VolumeBucket(startHour - 3600L, 999L, 999L), // before window -> ignored
            VolumeBucket(startHour, 100L, 50L),
            VolumeBucket(startHour + 120L, 25L, 10L), // same hour -> summed
            VolumeBucket(startHour + 5 * TrafficFormatter.SECONDS_PER_HOUR, 500L, 200L),
            VolumeBucket(endHour, 800L, 300L),
            VolumeBucket(endHour + 3600L, 999L, 999L) // after window -> ignored
        )

        val result = TrafficFormatter.aggregateHourlyBuckets(sparse, startHour, endHour + 500L)

        assertEquals(24, result.size)
        assertEquals(VolumeBucket(startHour, 125L, 60L), result[0])
        assertEquals(VolumeBucket(startHour + TrafficFormatter.SECONDS_PER_HOUR, 0L, 0L), result[1])
        assertEquals(VolumeBucket(startHour + 5 * TrafficFormatter.SECONDS_PER_HOUR, 500L, 200L), result[5])
        assertEquals(VolumeBucket(endHour, 800L, 300L), result[23])
    }

    @Test
    fun aggregatesDailyBuckets7dWithZeroFilledGaps() {
        val day0 = 1700006400L // 2023-11-15T00:00:00Z
        val day6 = day0 + 6 * TrafficFormatter.SECONDS_PER_DAY

        val sparse = listOf(
            VolumeBucket(day0 + 3600L, 1000L, 200L),
            VolumeBucket(day0 + 7200L, 500L, 100L),
            VolumeBucket(day0 + 3 * TrafficFormatter.SECONDS_PER_DAY + 18000L, 4000L, 800L),
            VolumeBucket(day6 + 43200L, 2000L, 400L)
        )

        val result = TrafficFormatter.aggregateDailyBuckets(sparse, day0, day6 + 1000L)

        assertEquals(7, result.size)
        assertEquals(VolumeBucket(day0, 1500L, 300L), result[0])
        assertEquals(VolumeBucket(day0 + TrafficFormatter.SECONDS_PER_DAY, 0L, 0L), result[1])
        assertEquals(VolumeBucket(day0 + 2 * TrafficFormatter.SECONDS_PER_DAY, 0L, 0L), result[2])
        assertEquals(VolumeBucket(day0 + 3 * TrafficFormatter.SECONDS_PER_DAY, 4000L, 800L), result[3])
        assertEquals(VolumeBucket(day6, 2000L, 400L), result[6])
    }

    @Test
    fun aggregatesDailyBuckets30dWithZeroFilledGaps() {
        val day0 = 1700006400L
        val day29 = day0 + 29 * TrafficFormatter.SECONDS_PER_DAY

        val sparse = listOf(
            VolumeBucket(day0, 100L, 50L),
            VolumeBucket(day29, 300L, 150L)
        )

        val result = TrafficFormatter.aggregateDailyBuckets(sparse, day0, day29)

        assertEquals(30, result.size)
        assertEquals(VolumeBucket(day0, 100L, 50L), result.first())
        assertEquals(VolumeBucket(day29, 300L, 150L), result.last())
        assertTrue(result.subList(1, 29).all { it.rxBytes == 0L && it.txBytes == 0L })
    }
}
