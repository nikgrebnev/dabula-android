package org.dabula.vpn.model

import org.json.JSONArray
import org.json.JSONObject

enum class SplitMode {
    ALL,
    EXCLUDE_SELECTED,
    INCLUDE_ONLY
}

data class ExitEntry(
    val ip: String,
    val name: String = "",
    val healthy: Boolean = true,
    val rttMs: Double = 0.0,
    val selected: Boolean = false,
    val hasTunnel: Boolean = false,
    val direct: Boolean = false,
    val via: String = "",
    val viaName: String = "",
    val chain: List<String> = emptyList(),
    val lossPct: Double = 0.0
) {
    fun displayLabel(): String {
        val cleanName = name.trim()
        return if (cleanName.isNotEmpty()) "$cleanName ($ip)" else ip
    }
}

data class ProfileSummary(
    val version: Int,
    val name: String,
    val vpnIp: String,
    val issuer: String,
    val notBefore: Long,
    val notAfter: Long,
    val lighthouses: List<String>,
    val exits: List<ExitEntry>
) {
    companion object {
        fun fromJson(rawJson: String): ProfileSummary {
            val obj = JSONObject(rawJson)
            val version = obj.optInt("version", 1)
            val name = obj.optString("name", "")
            val vpnIp = obj.optString("vpn_ip", "")
            val issuer = obj.optString("issuer", "")
            val notBefore = obj.optLong("not_before", 0L)
            val notAfter = obj.optLong("not_after", 0L)

            val lhsArray = obj.optJSONArray("lighthouses") ?: JSONArray()
            val lighthouses = buildList(lhsArray.length()) {
                for (i in 0 until lhsArray.length()) {
                    val item = lhsArray.optString(i, "").trim()
                    if (item.isNotEmpty()) add(item)
                }
            }

            val exitsArray = obj.optJSONArray("exits") ?: JSONArray()
            val exits = parseExitsArray(exitsArray)

            return ProfileSummary(
                version = version,
                name = name,
                vpnIp = vpnIp,
                issuer = issuer,
                notBefore = notBefore,
                notAfter = notAfter,
                lighthouses = lighthouses,
                exits = exits
            )
        }
    }
}

data class NodeStatusSnapshot(
    val running: Boolean,
    val vpnIp: String,
    val activeExit: String,
    val exits: List<ExitEntry>,
    val panelUrl: String,
    val mapUrl: String
) {
    companion object {
        const val DEFAULT_PANEL_URL = "http://127.0.0.1:4288"
        const val DEFAULT_MAP_URL = "http://127.0.0.1:4280/map"

        fun fromJson(rawJson: String): NodeStatusSnapshot {
            val obj = JSONObject(rawJson)
            val running = obj.optBoolean("running", false)
            val vpnIp = obj.optString("vpn_ip", "")
            val activeExit = obj.optString("active_exit", "")
            val panelListen = obj.optString("panel_listen", "").trim()
            val statusListen = obj.optString("status_listen", "").trim()
            val panelUrl = if (panelListen.isNotEmpty()) "http://$panelListen" else DEFAULT_PANEL_URL
            val mapUrl = if (statusListen.isNotEmpty()) "http://$statusListen/map" else DEFAULT_MAP_URL
            val exits = parseExitsArray(obj.optJSONArray("exits") ?: JSONArray())
            return NodeStatusSnapshot(
                running = running,
                vpnIp = vpnIp,
                activeExit = activeExit,
                exits = exits,
                panelUrl = panelUrl,
                mapUrl = mapUrl
            )
        }
    }
}

internal fun parseExitsArray(exitsArray: JSONArray): List<ExitEntry> {
    return buildList(exitsArray.length()) {
        for (i in 0 until exitsArray.length()) {
            val item = exitsArray.optJSONObject(i) ?: continue
            val ip = optTrimmedString(item, "ip")
            if (ip.isEmpty()) continue
            val lossPct = item.optDouble("loss_pct", 0.0)
                .takeIf { !it.isNaN() && !it.isInfinite() && it >= 0.0 }
                ?: 0.0
            add(
                ExitEntry(
                    ip = ip,
                    name = optTrimmedString(item, "name"),
                    healthy = item.optBoolean("healthy", true),
                    rttMs = item.optDouble("rtt_ms", 0.0),
                    selected = item.optBoolean("selected", false),
                    hasTunnel = item.optBoolean("has_tunnel", false),
                    direct = item.optBoolean("direct", false),
                    via = optTrimmedString(item, "via"),
                    viaName = optTrimmedString(item, "via_name"),
                    chain = parseStringArray(item.optJSONArray("chain")),
                    lossPct = lossPct
                )
            )
        }
    }
}

internal fun parseStringArray(array: JSONArray?): List<String> {
    if (array == null || array.length() == 0) return emptyList()
    return buildList(array.length()) {
        for (i in 0 until array.length()) {
            if (array.isNull(i)) continue
            val item = array.optString(i, "").trim()
            if (item.isNotEmpty()) add(item)
        }
    }
}

private fun optTrimmedString(obj: JSONObject, key: String): String {
    if (obj.isNull(key)) return ""
    return obj.optString(key, "").trim()
}

data class VpnRuntimeState(
    val running: Boolean = false,
    val connecting: Boolean = false,
    val statusText: String = "",
    val vpnIp: String = "",
    val activeExit: String = "",
    val activeExitName: String = "",
    val panelUrl: String = NodeStatusSnapshot.DEFAULT_PANEL_URL,
    val mapUrl: String = NodeStatusSnapshot.DEFAULT_MAP_URL,
    val exits: List<ExitEntry> = emptyList(),
    val lastError: String? = null
)

data class AppEntry(
    val packageName: String,
    val label: String,
    val uid: Int,
    val isSystem: Boolean,
    val labelLower: String = label.lowercase()
)
