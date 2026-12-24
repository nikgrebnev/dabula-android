package org.dabula.vpn.model

import org.dabula.vpn.vpn.LoopbackUrlValidator
import org.json.JSONArray
import org.json.JSONObject

data class StoredNetworkProfile(
    val id: String,
    val name: String,
    val qr: String,
    val enabled: Boolean = true,
    val vpnIp: String = "",
    val certName: String = "",
    val expiresAtEpochSec: Long = 0L,
    val addedAtEpochMs: Long = 0L,
    val cachedExits: List<ExitEntry> = emptyList(),
    val preferredExitIp: String = "",
    val exitPool: List<String> = emptyList()
) {
    fun toJsonObject(): JSONObject {
        return JSONObject().apply {
            put("id", id.trim())
            put("name", name.trim())
            put("qr", qr.trim())
            put("enabled", enabled)
            put("vpn_ip", vpnIp.trim())
            put("cert_name", certName.trim())
            put("expires_at_epoch_sec", expiresAtEpochSec)
            put("added_at_epoch_ms", addedAtEpochMs)
            val exitsArr = JSONArray()
            for (exit in cachedExits) {
                val cleanIp = exit.ip.trim()
                if (cleanIp.isEmpty()) continue
                exitsArr.put(
                    JSONObject().apply {
                        put("ip", cleanIp)
                        put("name", exit.name.trim())
                    }
                )
            }
            put("cached_exits", exitsArr)
            put("preferred_exit", preferredExitIp.trim())
            val poolArr = JSONArray()
            exitPool.asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .forEach { poolArr.put(it) }
            put("exit_pool", poolArr)
        }
    }

    fun toJson(): String = toJsonObject().toString()

    companion object {
        fun fromJson(obj: JSONObject): StoredNetworkProfile {
            val cachedExitsArr = obj.optJSONArray("cached_exits")
            val cachedExits = if (cachedExitsArr != null) {
                buildList(cachedExitsArr.length()) {
                    for (i in 0 until cachedExitsArr.length()) {
                        val item = cachedExitsArr.optJSONObject(i) ?: continue
                        val ip = item.optString("ip", "").trim()
                        if (ip.isEmpty()) continue
                        add(
                            ExitEntry(
                                ip = ip,
                                name = item.optString("name", "").trim()
                            )
                        )
                    }
                }
            } else {
                emptyList()
            }
            val exitPoolArr = obj.optJSONArray("exit_pool")
            val exitPool = if (exitPoolArr != null) {
                val seen = hashSetOf<String>()
                buildList(exitPoolArr.length()) {
                    for (i in 0 until exitPoolArr.length()) {
                        val ip = exitPoolArr.optString(i, "").trim()
                        if (ip.isNotEmpty() && seen.add(ip)) {
                            add(ip)
                        }
                    }
                }
            } else {
                emptyList()
            }
            return StoredNetworkProfile(
                id = obj.optString("id", "").trim(),
                name = obj.optString("name", "").trim(),
                qr = obj.optString("qr", "").trim(),
                enabled = obj.optBoolean("enabled", true),
                vpnIp = obj.optString("vpn_ip", "").trim(),
                certName = obj.optString("cert_name", "").trim(),
                expiresAtEpochSec = obj.optLong("expires_at_epoch_sec", 0L),
                addedAtEpochMs = obj.optLong("added_at_epoch_ms", 0L),
                cachedExits = cachedExits,
                preferredExitIp = obj.optString("preferred_exit", "").trim(),
                exitPool = exitPool
            )
        }

        fun fromJson(rawJson: String): StoredNetworkProfile {
            return fromJson(JSONObject(rawJson))
        }

        fun listToJsonArray(profiles: List<StoredNetworkProfile>): JSONArray {
            return JSONArray().apply {
                for (profile in profiles) {
                    put(profile.toJsonObject())
                }
            }
        }

        fun listToJson(profiles: List<StoredNetworkProfile>): String {
            return listToJsonArray(profiles).toString()
        }

        fun listFromJson(rawJson: String?): List<StoredNetworkProfile> {
            val trimmed = rawJson?.trim().orEmpty()
            if (trimmed.isEmpty() || trimmed == "null") return emptyList()
            val arr = JSONArray(trimmed)
            return buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val parsed = fromJson(obj)
                    if (parsed.id.isNotEmpty() && parsed.qr.isNotEmpty()) {
                        add(parsed)
                    }
                }
            }
        }
    }
}

data class AppNetworkRoute(
    val networkId: String = "",
    val exits: List<String> = emptyList()
) {
    val isDefault: Boolean
        get() = networkId.isBlank() && exits.isEmpty()

    fun normalized(): AppNetworkRoute {
        val cleanNetworkId = networkId.trim()
        val cleanExits = exits
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .sorted()
            .toList()
        return AppNetworkRoute(
            networkId = cleanNetworkId,
            exits = cleanExits
        )
    }

    fun toJsonObject(): JSONObject {
        val norm = normalized()
        return JSONObject().apply {
            put("network_id", norm.networkId)
            val arr = JSONArray()
            for (ip in norm.exits) {
                arr.put(ip)
            }
            put("exits", arr)
        }
    }

    fun toJson(): String = toJsonObject().toString()

    companion object {
        fun fromJson(obj: JSONObject): AppNetworkRoute {
            val networkId = obj.optString("network_id", "").trim()
            val arr = obj.optJSONArray("exits") ?: JSONArray()
            val exits = buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val ip = arr.optString(i, "").trim()
                    if (ip.isNotEmpty()) add(ip)
                }
            }
            return AppNetworkRoute(networkId = networkId, exits = exits).normalized()
        }

        fun fromJson(rawJson: String): AppNetworkRoute {
            return fromJson(JSONObject(rawJson))
        }

        fun mapToJson(routes: Map<String, AppNetworkRoute>): String {
            val root = JSONObject()
            for (pkg in routes.keys.sorted()) {
                val cleanPkg = pkg.trim()
                if (cleanPkg.isEmpty()) continue
                val norm = routes.getValue(pkg).normalized()
                if (norm.isDefault) continue
                root.put(cleanPkg, norm.toJsonObject())
            }
            return root.toString()
        }

        fun mapFromJson(rawJson: String?): Map<String, AppNetworkRoute> {
            val trimmed = rawJson?.trim().orEmpty()
            if (trimmed.isEmpty() || trimmed == "null") return emptyMap()
            val root = JSONObject(trimmed)
            val result = linkedMapOf<String, AppNetworkRoute>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val pkg = keys.next().trim()
                if (pkg.isEmpty()) continue
                val obj = root.optJSONObject(pkg) ?: continue
                val norm = fromJson(obj)
                if (!norm.isDefault) {
                    result[pkg] = norm
                }
            }
            return result.toMap()
        }
    }
}

data class NetworkRuntimeStatus(
    val id: String,
    val name: String = "",
    val primary: Boolean = false,
    val vpnIp: String = "",
    val panelAddr: String = "",
    val statusAddr: String = "",
    val activeExit: String = "",
    val activeExitName: String = "",
    val exits: List<ExitEntry> = emptyList()
) {
    fun panelPort(): Int? = parseLoopbackPort(panelAddr)

    fun statusPort(): Int? = parseLoopbackPort(statusAddr)

    fun panelUrl(): String? = panelPort()?.let { "http://127.0.0.1:$it" }

    fun mapUrl(): String? = statusPort()?.let { "http://127.0.0.1:$it/map" }

    companion object {
        fun parseLoopbackPort(addr: String?): Int? {
            val clean = addr?.trim().orEmpty()
            if (clean.isEmpty()) return null
            val noScheme = clean.removePrefix("http://")
            if (noScheme.contains("://") || noScheme.contains('/') || noScheme.contains('@')) {
                return null
            }
            val colonIdx = noScheme.lastIndexOf(':')
            if (colonIdx < 0) return null
            val host = noScheme.substring(0, colonIdx)
            if (host != "127.0.0.1") return null
            val port = noScheme.substring(colonIdx + 1).toIntOrNull() ?: return null
            return port.takeIf { it in 1..65535 }
        }

        fun fromJson(obj: JSONObject): NetworkRuntimeStatus {
            val statusObj = obj.optJSONObject("status")

            fun firstNonBlank(vararg candidates: String?): String {
                for (candidate in candidates) {
                    val trimmed = candidate?.trim().orEmpty()
                    if (trimmed.isNotEmpty()) return trimmed
                }
                return ""
            }

            val exitsArray = obj.optJSONArray("exits")
                ?: statusObj?.optJSONArray("exits")
                ?: JSONArray()
            val exits = parseExitsArray(exitsArray)

            val activeExit = firstNonBlank(
                obj.optString("active_exit", ""),
                statusObj?.optString("active_exit", "")
            )
            val activeExitName = firstNonBlank(
                obj.optString("active_exit_name", ""),
                statusObj?.optString("active_exit_name", ""),
                exits.firstOrNull { it.ip == activeExit }?.name
            )

            return NetworkRuntimeStatus(
                id = obj.optString("id", "").trim(),
                name = obj.optString("name", "").trim(),
                primary = obj.optBoolean("primary", false),
                vpnIp = firstNonBlank(
                    obj.optString("vpn_ip", ""),
                    statusObj?.optString("vpn_ip", "")
                ),
                panelAddr = firstNonBlank(
                    obj.optString("panel_addr", ""),
                    obj.optString("panel_listen", ""),
                    statusObj?.optString("panel_addr", ""),
                    statusObj?.optString("panel_listen", "")
                ),
                statusAddr = firstNonBlank(
                    obj.optString("status_addr", ""),
                    obj.optString("status_listen", ""),
                    statusObj?.optString("status_addr", ""),
                    statusObj?.optString("status_listen", "")
                ),
                activeExit = activeExit,
                activeExitName = activeExitName,
                exits = exits
            )
        }
    }
}

data class MultiNodeStatus(
    val running: Boolean = false,
    val tunIp: String = "",
    val defaultNetworkId: String = "",
    val networks: List<NetworkRuntimeStatus> = emptyList()
) {
    fun allowedLoopbackPorts(): Set<Int> = buildSet {
        addAll(LoopbackUrlValidator.BASELINE_PORTS)
        for (network in networks) {
            network.panelPort()?.let { add(it) }
            network.statusPort()?.let { add(it) }
        }
    }

    fun findNetwork(networkId: String?): NetworkRuntimeStatus? {
        val clean = networkId?.trim().orEmpty()
        if (clean.isEmpty()) return null
        return networks.firstOrNull { it.id == clean }
    }

    fun defaultOrPrimaryNetwork(): NetworkRuntimeStatus? {
        return findNetwork(defaultNetworkId)
            ?: networks.firstOrNull { it.primary }
            ?: networks.firstOrNull()
    }

    companion object {
        fun fromJson(rawJson: String?): MultiNodeStatus {
            val trimmed = rawJson?.trim().orEmpty()
            if (trimmed.isEmpty() || trimmed == "null") {
                return MultiNodeStatus()
            }
            val obj = JSONObject(trimmed)
            val networksArr = obj.optJSONArray("networks") ?: JSONArray()
            val networks = buildList(networksArr.length()) {
                for (i in 0 until networksArr.length()) {
                    val item = networksArr.optJSONObject(i) ?: continue
                    val parsed = NetworkRuntimeStatus.fromJson(item)
                    if (parsed.id.isNotEmpty()) {
                        add(parsed)
                    }
                }
            }
            return MultiNodeStatus(
                running = obj.optBoolean("running", false),
                tunIp = obj.optString("tun_ip", "").trim(),
                defaultNetworkId = obj.optString("default_network_id", "").trim(),
                networks = networks
            )
        }
    }
}

data class ResolvedAppRoute(
    val uid: Int,
    val networkId: String,
    val exits: List<String> = emptyList()
)

object MultiNodeConfigBuilder {
    const val MAX_ACTIVE_NETWORKS = 8
    const val DEFAULT_TUN_IP = "100.64.250.2"

    fun buildStartConfigJson(
        tunIp: String = DEFAULT_TUN_IP,
        defaultNetworkId: String,
        networks: List<StoredNetworkProfile>,
        appRoutes: List<ResolvedAppRoute> = emptyList()
    ): String {
        val seenIds = hashSetOf<String>()
        val activeNetworks = networks
            .asSequence()
            .filter { it.enabled && it.id.isNotBlank() && it.qr.isNotBlank() }
            .filter { seenIds.add(it.id.trim()) }
            .take(MAX_ACTIVE_NETWORKS)
            .toList()

        val activeIds = activeNetworks.map { it.id.trim() }.toSet()
        val requestedDefault = defaultNetworkId.trim()
        val effectiveDefaultId = if (requestedDefault in activeIds) {
            requestedDefault
        } else {
            activeNetworks.firstOrNull()?.id?.trim().orEmpty()
        }

        val networksArray = JSONArray()
        for (network in activeNetworks) {
            val id = network.id.trim()
            val name = network.name.trim().ifEmpty { id }
            val preferredExit = network.preferredExitIp.trim()
            val allowedExits = network.exitPool
                .asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .toList()
            networksArray.put(
                JSONObject().apply {
                    put("id", id)
                    put("name", name)
                    put("qr", network.qr.trim())
                    put("primary", id == effectiveDefaultId)
                    if (preferredExit.isNotEmpty()) {
                        put("preferred_exit", preferredExit)
                    }
                    if (allowedExits.isNotEmpty()) {
                        val allowedArr = JSONArray()
                        allowedExits.forEach { allowedArr.put(it) }
                        put("allowed_exits", allowedArr)
                    }
                }
            )
        }

        val routesArray = buildRoutesJsonArray(
            appRoutes = appRoutes,
            defaultNetworkId = effectiveDefaultId,
            allowedNetworkIds = activeIds
        )

        val root = JSONObject().apply {
            put("tun_ip", tunIp.trim().ifEmpty { DEFAULT_TUN_IP })
            put("default_network_id", effectiveDefaultId)
            put("networks", networksArray)
            put("app_routes", routesArray)
        }
        return root.toString()
    }

    fun buildAppRoutesJson(appRoutes: List<ResolvedAppRoute>): String {
        val routesArray = buildRoutesJsonArray(
            appRoutes = appRoutes,
            defaultNetworkId = "",
            allowedNetworkIds = null
        )
        return JSONObject().apply {
            put("routes", routesArray)
        }.toString()
    }

    private fun buildRoutesJsonArray(
        appRoutes: List<ResolvedAppRoute>,
        defaultNetworkId: String,
        allowedNetworkIds: Set<String>?
    ): JSONArray {
        val deduped = linkedMapOf<Int, ResolvedAppRoute>()
        for (route in appRoutes) {
            if (route.uid < 0) continue
            val targetNetworkId = route.networkId.trim().ifEmpty { defaultNetworkId }
            if (allowedNetworkIds != null &&
                (targetNetworkId.isEmpty() || targetNetworkId !in allowedNetworkIds)
            ) {
                continue
            }
            deduped[route.uid] = route.copy(networkId = targetNetworkId)
        }

        val arr = JSONArray()
        for (route in deduped.values) {
            val exitsArr = JSONArray()
            route.exits
                .asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .forEach { exitsArr.put(it) }
            arr.put(
                JSONObject().apply {
                    put("uid", route.uid)
                    put("network_id", route.networkId)
                    put("exits", exitsArr)
                }
            )
        }
        return arr
    }
}

object NetworkIdGenerator {
    const val MAX_ID_LENGTH = 32
    private val VALID_ID_REGEX = Regex("^[A-Za-z0-9_-]{1,$MAX_ID_LENGTH}$")

    fun isValid(id: String?): Boolean {
        val clean = id?.trim().orEmpty()
        return VALID_ID_REGEX.matches(clean)
    }

    fun sanitize(rawId: String?): String {
        val cleaned = rawId?.trim().orEmpty()
            .replace(Regex("[^A-Za-z0-9_-]"), "-")
            .trim('-')
            .take(MAX_ID_LENGTH)
        return if (VALID_ID_REGEX.matches(cleaned)) cleaned else ""
    }

    fun nextId(existingIds: Collection<String>): String {
        val used = existingIds.asSequence().map { it.trim() }.toHashSet()
        var index = 1
        while (true) {
            val candidate = "net-$index"
            if (candidate !in used) {
                return candidate
            }
            index++
        }
    }
}
