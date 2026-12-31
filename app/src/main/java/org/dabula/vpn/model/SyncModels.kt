package org.dabula.vpn.model

import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.URI
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64

data class SyncedExitGroupPreset(
    val id: String,
    val label: String,
    val exits: List<String>
) {
    fun displayLabel(): String {
        val cleanLabel = label.trim()
        return cleanLabel.ifEmpty { id.trim() }
    }

    fun toJsonObject(): JSONObject {
        return JSONObject().apply {
            put("id", id.trim())
            put("label", label.trim())
            val arr = JSONArray()
            exits.asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .forEach { arr.put(it) }
            put("exits", arr)
        }
    }

    companion object {
        fun toControlPlaneMapJsonObject(presets: List<SyncedExitGroupPreset>): JSONObject {
            val root = JSONObject()
            for (preset in presets) {
                val cleanId = preset.id.trim()
                if (cleanId.isEmpty()) continue
                val arr = JSONArray()
                preset.exits.asSequence()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .distinct()
                    .forEach { arr.put(it) }
                root.put(
                    cleanId,
                    JSONObject().apply {
                        put("label", preset.label.trim())
                        put("exits", arr)
                    }
                )
            }
            return root
        }

        fun toCoreMapJson(presets: List<SyncedExitGroupPreset>): String {
            val root = JSONObject()
            for (preset in presets) {
                val cleanId = preset.id.trim()
                if (cleanId.isEmpty()) continue
                val arr = JSONArray()
                preset.exits.asSequence()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .distinct()
                    .forEach { arr.put(it) }
                root.put(cleanId, arr)
            }
            return root.toString()
        }

        fun listToJson(presets: List<SyncedExitGroupPreset>): String {
            return JSONArray().apply {
                for (preset in presets) {
                    if (preset.id.isNotBlank()) {
                        put(preset.toJsonObject())
                    }
                }
            }.toString()
        }

        fun listFromJson(rawJson: String?): List<SyncedExitGroupPreset> {
            val trimmed = rawJson?.trim().orEmpty()
            if (trimmed.isEmpty() || trimmed == "null") return emptyList()
            return runCatching {
                SyncJsonParser.parseExitGroupsArray(JSONArray(trimmed))
            }.getOrDefault(emptyList())
        }
    }
}

data class DomainRouteRule(
    val pattern: String,
    val exitGroup: String = "",
    val exitIp: String = "",
    val action: String = "",
    val synced: Boolean = false
) {
    fun normalizedPattern(): String = DomainRouteValidator.normalizePattern(pattern)

    fun normalizedAction(): String {
        val clean = action.trim().lowercase()
        return when {
            clean == ACTION_DIRECT -> ACTION_DIRECT
            exitGroup.isNotBlank() || exitIp.isNotBlank() -> ACTION_EXIT_DEFAULT
            clean == ACTION_EXIT -> ACTION_EXIT
            else -> ACTION_DIRECT
        }
    }

    fun toCoreJsonObject(): JSONObject {
        return JSONObject().apply {
            put("pattern", normalizedPattern())
            put("exit_group", exitGroup.trim())
            put("exit_ip", exitIp.trim())
            put("action", normalizedAction())
        }
    }

    fun toStorageJsonObject(): JSONObject {
        return toCoreJsonObject().apply {
            put("synced", synced)
        }
    }

    companion object {
        const val ACTION_DIRECT = "direct"
        const val ACTION_EXIT = "exit"
        const val ACTION_EXIT_DEFAULT = ""

        fun listToStorageJson(rules: List<DomainRouteRule>): String {
            return JSONArray().apply {
                for (rule in rules) {
                    if (rule.pattern.isNotBlank()) {
                        put(rule.toStorageJsonObject())
                    }
                }
            }.toString()
        }

        fun listFromStorageJson(rawJson: String?, syncedDefault: Boolean = false): List<DomainRouteRule> {
            val trimmed = rawJson?.trim().orEmpty()
            if (trimmed.isEmpty() || trimmed == "null") return emptyList()
            return runCatching {
                SyncJsonParser.parseDomainRoutesArray(JSONArray(trimmed), syncedDefault = syncedDefault)
            }.getOrDefault(emptyList())
        }
    }
}

object DomainRouteValidator {
    private val LABEL_REGEX = Regex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$")

    fun normalizePattern(raw: String): String {
        return raw.trim().lowercase().trimEnd('.')
    }

    fun isValidPattern(rawPattern: String): Boolean {
        val clean = normalizePattern(rawPattern)
        if (clean.isEmpty() || clean.length > 253) return false
        if (clean.any { it.isWhitespace() } ||
            clean.contains("://") ||
            clean.contains('/') ||
            clean.contains(':') ||
            clean.contains('?') ||
            clean.contains('#')
        ) {
            return false
        }

        val domainBody = when {
            clean.startsWith("*.") -> clean.substring(2)
            clean.startsWith(".") -> clean.substring(1)
            else -> clean
        }
        if (domainBody.isEmpty() || domainBody.contains('*')) return false

        val labels = domainBody.split('.')
        if (labels.any { it.isEmpty() }) return false
        if (labels.size == 1 && !clean.startsWith("*.") && !clean.startsWith(".")) {
            return LABEL_REGEX.matches(labels[0])
        }
        return labels.all { LABEL_REGEX.matches(it) }
    }

    fun isValidIpAddress(rawIp: String): Boolean {
        val clean = rawIp.trim()
        if (clean.isEmpty() || clean.any { it.isWhitespace() } || clean.contains('/')) {
            return false
        }
        val isLiteralV4 = Regex("""^\d{1,3}(?:\.\d{1,3}){3}$""").matches(clean)
        val hasColon = clean.contains(':')
        if (!isLiteralV4 && !hasColon) return false
        return runCatching {
            InetAddress.getByName(clean)
            true
        }.getOrDefault(false)
    }
}

object SyncConfigValidator {
    fun isValidControlPlaneUrl(rawUrl: String): Boolean {
        val clean = rawUrl.trim()
        if (clean.isEmpty()) return false
        return runCatching {
            val uri = URI(clean)
            val scheme = uri.scheme?.lowercase().orEmpty()
            val host = uri.host.orEmpty()
            (scheme == "https" || scheme == "http") && host.isNotBlank()
        }.getOrDefault(false)
    }

    fun isValidEd25519PublicKeyBase64(rawKey: String): Boolean {
        val clean = rawKey.trim()
        if (clean.isEmpty()) return false
        return runCatching {
            val decoded = Base64.getDecoder().decode(clean)
            decoded.size == 32
        }.getOrDefault(false)
    }
}

object DomainRouteMerger {
    fun mergeForCore(
        synced: List<DomainRouteRule>,
        local: List<DomainRouteRule>
    ): List<DomainRouteRule> {
        val localByPattern = linkedMapOf<String, DomainRouteRule>()
        for (rule in local) {
            val pat = rule.normalizedPattern()
            if (pat.isEmpty() || !DomainRouteValidator.isValidPattern(pat)) continue
            localByPattern[pat] = rule.copy(
                pattern = pat,
                exitGroup = rule.exitGroup.trim(),
                exitIp = rule.exitIp.trim(),
                action = rule.normalizedAction(),
                synced = false
            )
        }

        val merged = linkedMapOf<String, DomainRouteRule>()
        for (rule in synced) {
            val pat = rule.normalizedPattern()
            if (pat.isEmpty() || !DomainRouteValidator.isValidPattern(pat)) continue
            val override = localByPattern[pat]
            merged[pat] = override ?: rule.copy(
                pattern = pat,
                exitGroup = rule.exitGroup.trim(),
                exitIp = rule.exitIp.trim(),
                action = rule.normalizedAction(),
                synced = true
            )
        }
        for ((pat, rule) in localByPattern) {
            if (pat !in merged) {
                merged[pat] = rule
            }
        }
        return merged.values.toList()
    }

    fun toCoreJson(rules: List<DomainRouteRule>): String {
        val arr = JSONArray()
        for (rule in rules) {
            val pat = rule.normalizedPattern()
            if (pat.isEmpty()) continue
            arr.put(rule.toCoreJsonObject())
        }
        return arr.toString()
    }

    fun toCoreJson(
        synced: List<DomainRouteRule>,
        local: List<DomainRouteRule>
    ): String {
        return toCoreJson(mergeForCore(synced, local))
    }
}

data class NetworkSyncConfig(
    val controlPlaneUrl: String = "",
    val controlPlanePublicKey: String = "",
    val cpNetworkId: String = "",
    val cpNodeId: String = ""
) {
    fun isConfigured(): Boolean {
        return controlPlaneUrl.isNotBlank() && controlPlanePublicKey.isNotBlank()
    }

    fun toConfigureJson(
        autoApply: Boolean,
        stateDir: String,
        qrPayload: String,
        binaryVersion: String,
        enabled: Boolean = true
    ): String {
        return JSONObject().apply {
            put("enabled", enabled)
            put("control_plane_url", controlPlaneUrl.trim())
            put("control_plane_public_key", controlPlanePublicKey.trim())
            put("network_id", cpNetworkId.trim())
            put("node_id", cpNodeId.trim())
            put("auto_apply", autoApply)
            put("state_dir", stateDir.trim())
            put("qr_payload", qrPayload.trim())
            put("binary_version", binaryVersion.trim())
        }.toString()
    }

    fun toJson(): String {
        return JSONObject().apply {
            put("control_plane_url", controlPlaneUrl.trim())
            put("control_plane_public_key", controlPlanePublicKey.trim())
            put("cp_network_id", cpNetworkId.trim())
            put("cp_node_id", cpNodeId.trim())
        }.toString()
    }

    companion object {
        fun fromJson(rawJson: String?): NetworkSyncConfig {
            val trimmed = rawJson?.trim().orEmpty()
            if (trimmed.isEmpty() || trimmed == "null") return NetworkSyncConfig()
            return runCatching {
                val obj = JSONObject(trimmed)
                NetworkSyncConfig(
                    controlPlaneUrl = obj.optString("control_plane_url", "").trim(),
                    controlPlanePublicKey = obj.optString("control_plane_public_key", "").trim(),
                    cpNetworkId = obj.optString("cp_network_id", "").trim(),
                    cpNodeId = obj.optString("cp_node_id", "").trim()
                )
            }.getOrDefault(NetworkSyncConfig())
        }
    }
}

data class SyncedRouteSetRef(
    val name: String,
    val type: String = "",
    val action: String = "",
    val path: String = "",
    val asset: String = "",
    val countries: List<String> = emptyList(),
    val via: List<String> = emptyList(),
    val exitGroup: String = "",
    val watchInterval: String = "",
    val optional: Boolean = false
) {
    fun toJsonObject(): JSONObject {
        return JSONObject().apply {
            put("name", name.trim())
            if (type.isNotBlank()) put("type", type.trim())
            if (action.isNotBlank()) put("action", action.trim())
            if (path.isNotBlank()) put("path", path.trim())
            if (asset.isNotBlank()) put("asset", asset.trim())
            if (countries.isNotEmpty()) {
                put("countries", JSONArray().apply { countries.map { it.trim() }.filter { it.isNotEmpty() }.forEach { put(it) } })
            }
            if (via.isNotEmpty()) {
                put("via", JSONArray().apply { via.map { it.trim() }.filter { it.isNotEmpty() }.forEach { put(it) } })
            }
            if (exitGroup.isNotBlank()) put("exit_group", exitGroup.trim())
            if (watchInterval.isNotBlank()) put("watch_interval", watchInterval.trim())
            if (optional) put("optional", true)
        }
    }

    companion object {
        fun listToJson(refs: List<SyncedRouteSetRef>): String {
            return JSONArray().apply {
                for (ref in refs) {
                    if (ref.name.isNotBlank()) {
                        put(ref.toJsonObject())
                    }
                }
            }.toString()
        }

        fun listFromJson(rawJson: String?): List<SyncedRouteSetRef> {
            val trimmed = rawJson?.trim().orEmpty()
            if (trimmed.isEmpty() || trimmed == "null") return emptyList()
            return runCatching {
                SyncJsonParser.parseRouteSetsArray(JSONArray(trimmed))
            }.getOrDefault(emptyList())
        }
    }
}

object RouteSetPayloadEncoder {
    fun toSeedJson(
        routeSets: List<SyncedRouteSetRef>,
        defaultAction: String,
        exitGroups: List<SyncedExitGroupPreset>? = null
    ): String {
        return JSONObject().apply {
            put("route_sets", JSONArray().apply {
                routeSets.filter { it.name.isNotBlank() }.forEach { put(it.toJsonObject()) }
            })
            put("default_action", defaultAction.trim())
            if (exitGroups != null) {
                put("exit_groups", SyncedExitGroupPreset.toControlPlaneMapJsonObject(exitGroups))
            }
        }.toString()
    }

    fun toLocalOverridesJson(
        routeSets: List<SyncedRouteSetRef>,
        defaultAction: String
    ): String {
        return JSONObject().apply {
            put("route_sets", JSONArray().apply {
                routeSets.filter { it.name.isNotBlank() }.forEach { put(it.toJsonObject()) }
            })
            put("default_action", defaultAction.trim())
        }.toString()
    }
}

data class RouteSetRuntimeStatus(
    val networkId: String = "",
    val pendingSync: Boolean = false,
    val directSuppressed: Boolean = false,
    val blockingRouteSets: List<String> = emptyList(),
    val defaultAction: String = "",
    val routeSets: List<SyncedRouteSetRef> = emptyList(),
    val manifestRev: Long = 0L,
    val stale: Boolean = false,
    val lastSyncAt: String = "",
    val lastError: String = "",
    val verifiedAssets: List<String> = emptyList()
)

data class NetworkSyncRuntimeStatus(
    val networkId: String,
    val enabled: Boolean = false,
    val running: Boolean = false,
    val revoked: Boolean = false,
    val currentRev: Long = 0L,
    val lastGoodRev: Long = 0L,
    val pendingApproval: Boolean = false,
    val pendingRev: Long = 0L,
    val certNotAfterEpochSec: Long = 0L,
    val lastAckEpochSec: Long = 0L,
    val lastRollbackReason: String = "",
    val lastError: String = "",
    val defaultExitGroup: String = "",
    val syncedDefaultAction: String = "",
    val syncedPresets: List<SyncedExitGroupPreset> = emptyList(),
    val syncedDomainRoutes: List<DomainRouteRule> = emptyList(),
    val syncedRouteSets: List<SyncedRouteSetRef> = emptyList(),
    val routeSetStatus: RouteSetRuntimeStatus? = null
)

data class SyncedBundleSummary(
    val rev: Long = 0L,
    val exitGroups: List<SyncedExitGroupPreset> = emptyList(),
    val defaultExitGroup: String = "",
    val defaultAction: String = "",
    val exits: List<ExitEntry> = emptyList(),
    val domainRoutes: List<DomainRouteRule> = emptyList(),
    val routeSets: List<SyncedRouteSetRef> = emptyList(),
    val dnsHostCount: Int = 0,
    val restartRecommended: Boolean = false
)

object SyncJsonParser {
    fun parseBundleSummary(rawJson: String?): SyncedBundleSummary? {
        val trimmed = rawJson?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed == "null") return null
        return runCatching {
            val obj = JSONObject(trimmed)
            val exitGroups = parseExitGroupsAny(obj.opt("exit_groups"))
            val exits = parseBundleExitsArray(obj.optJSONArray("exits"))
            val domainRoutes = parseDomainRoutesArray(
                obj.optJSONArray("domain_routes"),
                syncedDefault = true
            )
            val routeSets = parseRouteSetsArray(obj.optJSONArray("route_sets"))
            SyncedBundleSummary(
                rev = obj.optLong("rev", 0L).coerceAtLeast(0L),
                exitGroups = exitGroups,
                defaultExitGroup = optCleanString(obj, "default_exit_group"),
                defaultAction = optCleanString(obj, "default_action"),
                exits = exits,
                domainRoutes = domainRoutes,
                routeSets = routeSets,
                dnsHostCount = obj.optInt("dns_host_count", 0).coerceAtLeast(0),
                restartRecommended = obj.optBoolean("restart_recommended", false)
            )
        }.getOrNull()
    }

    fun parseRouteSetStatus(networkId: String, rawJson: String?): RouteSetRuntimeStatus? {
        val cleanNetId = networkId.trim()
        val trimmed = rawJson?.trim().orEmpty()
        if (cleanNetId.isEmpty() || trimmed.isEmpty() || trimmed == "null") return null
        return runCatching {
            val obj = JSONObject(trimmed)
            RouteSetRuntimeStatus(
                networkId = optCleanString(obj, "network_id").ifEmpty { cleanNetId },
                pendingSync = obj.optBoolean("pending_sync", false),
                directSuppressed = obj.optBoolean("direct_suppressed", false),
                blockingRouteSets = parseStringArray(obj.optJSONArray("blocking_route_sets")),
                defaultAction = optCleanString(obj, "default_action"),
                routeSets = parseRouteSetsArray(obj.optJSONArray("route_sets")),
                manifestRev = obj.optLong("manifest_rev", 0L).coerceAtLeast(0L),
                stale = obj.optBoolean("stale", false),
                lastSyncAt = optCleanString(obj, "last_sync_at"),
                lastError = optCleanString(obj, "last_error"),
                verifiedAssets = parseStringArray(obj.optJSONArray("verified_assets"))
            )
        }.getOrNull()
    }

    fun parseSyncStatus(networkId: String, rawJson: String?): NetworkSyncRuntimeStatus? {
        val cleanNetId = networkId.trim()
        val trimmed = rawJson?.trim().orEmpty()
        if (cleanNetId.isEmpty() || trimmed.isEmpty() || trimmed == "null") return null
        return runCatching {
            val obj = JSONObject(trimmed)
            val presetsAny = obj.opt("synced_presets") ?: obj.opt("exit_groups")
            val routesArr = obj.optJSONArray("synced_domain_routes") ?: obj.optJSONArray("domain_routes")
            val certNotAfter = when {
                obj.has("cert_not_after_epoch") -> obj.optLong("cert_not_after_epoch", 0L)
                obj.has("cert_not_after_epoch_sec") -> obj.optLong("cert_not_after_epoch_sec", 0L)
                obj.has("cert_not_after") -> obj.optLong("cert_not_after", 0L)
                else -> 0L
            }.coerceAtLeast(0L)
            val lastAck = when {
                obj.has("last_ack_epoch") -> obj.optLong("last_ack_epoch", 0L)
                obj.has("last_ack_epoch_sec") -> obj.optLong("last_ack_epoch_sec", 0L)
                else -> 0L
            }.coerceAtLeast(0L)
            NetworkSyncRuntimeStatus(
                networkId = cleanNetId,
                enabled = obj.optBoolean("enabled", false),
                running = obj.optBoolean("running", false),
                revoked = obj.optBoolean("revoked", false),
                currentRev = obj.optLong("current_rev", 0L).coerceAtLeast(0L),
                lastGoodRev = obj.optLong("last_good_rev", 0L).coerceAtLeast(0L),
                pendingApproval = obj.optBoolean("pending_approval", false),
                pendingRev = obj.optLong("pending_rev", 0L).coerceAtLeast(0L),
                certNotAfterEpochSec = certNotAfter,
                lastAckEpochSec = lastAck,
                lastRollbackReason = optCleanString(obj, "last_rollback_reason"),
                lastError = optCleanString(obj, "last_error"),
                defaultExitGroup = optCleanString(obj, "default_exit_group"),
                syncedPresets = parseExitGroupsAny(presetsAny),
                syncedDomainRoutes = parseDomainRoutesArray(routesArr, syncedDefault = true)
            )
        }.getOrNull()
    }

    internal fun parseBundleExitsArray(arr: JSONArray?): List<ExitEntry> {
        if (arr == null || arr.length() == 0) return emptyList()
        val seen = hashSetOf<String>()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                when (val item = arr.opt(i)) {
                    is String -> {
                        val ip = item.trim()
                        if (ip.isNotEmpty() && seen.add(ip)) {
                            add(ExitEntry(ip = ip))
                        }
                    }
                    is JSONObject -> {
                        val ip = optCleanString(item, "ip")
                        if (ip.isNotEmpty() && seen.add(ip)) {
                            val parsed = parseExitsArray(JSONArray().put(item)).firstOrNull()
                            if (parsed != null) add(parsed)
                        }
                    }
                }
            }
        }
    }

    internal fun parseExitGroupsAny(raw: Any?): List<SyncedExitGroupPreset> {
        return when (raw) {
            is JSONArray -> parseExitGroupsArray(raw)
            is JSONObject -> buildList {
                val sortedKeys = raw.keys().asSequence().toList().sorted()
                for (rawKey in sortedKeys) {
                    val key = rawKey.trim()
                    if (key.isEmpty()) continue
                    when (val value = raw.opt(rawKey)) {
                        is JSONObject -> {
                            val label = optCleanString(value, "label").ifEmpty { key }
                            val exits = parseStringArray(value.optJSONArray("exits"))
                            add(SyncedExitGroupPreset(id = key, label = label, exits = exits))
                        }
                        is JSONArray -> {
                            val exits = parseStringArray(value)
                            add(SyncedExitGroupPreset(id = key, label = key, exits = exits))
                        }
                    }
                }
            }
            else -> emptyList()
        }
    }

    internal fun parseExitGroupsArray(arr: JSONArray?): List<SyncedExitGroupPreset> {
        if (arr == null || arr.length() == 0) return emptyList()
        val seenIds = hashSetOf<String>()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val id = optCleanString(item, "id")
                    .ifEmpty { optCleanString(item, "name") }
                if (id.isEmpty() || !seenIds.add(id)) continue
                val label = optCleanString(item, "label").ifEmpty { id }
                val exits = parseStringArray(item.optJSONArray("exits"))
                    .distinct()
                add(SyncedExitGroupPreset(id = id, label = label, exits = exits))
            }
        }
    }

    internal fun parseDomainRoutesArray(
        arr: JSONArray?,
        syncedDefault: Boolean
    ): List<DomainRouteRule> {
        if (arr == null || arr.length() == 0) return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val pattern = DomainRouteValidator.normalizePattern(optCleanString(item, "pattern"))
                if (pattern.isEmpty()) continue
                val exitGroup = optCleanString(item, "exit_group")
                val exitIp = optCleanString(item, "exit_ip")
                val action = optCleanString(item, "action")
                val synced = if (item.has("synced")) item.optBoolean("synced", syncedDefault) else syncedDefault
                add(
                    DomainRouteRule(
                        pattern = pattern,
                        exitGroup = exitGroup,
                        exitIp = exitIp,
                        action = action,
                        synced = synced
                    )
                )
            }
        }
    }

    internal fun parseRouteSetsArray(arr: JSONArray?): List<SyncedRouteSetRef> {
        if (arr == null || arr.length() == 0) return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val name = optCleanString(item, "name")
                if (name.isEmpty()) continue
                add(
                    SyncedRouteSetRef(
                        name = name,
                        type = optCleanString(item, "type"),
                        action = optCleanString(item, "action"),
                        path = optCleanString(item, "path"),
                        asset = optCleanString(item, "asset"),
                        countries = parseStringArray(item.optJSONArray("countries")),
                        via = parseStringArray(item.optJSONArray("via")),
                        exitGroup = optCleanString(item, "exit_group"),
                        watchInterval = optCleanString(item, "watch_interval"),
                        optional = item.optBoolean("optional", false)
                    )
                )
            }
        }
    }

    private fun optCleanString(obj: JSONObject, key: String): String {
        if (obj.isNull(key)) return ""
        return obj.optString(key, "").trim()
    }
}

object SyncStatusFormatter {
    private val DATE_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ISO_LOCAL_DATE.withZone(ZoneOffset.UTC)

    fun formatCertDate(epochSec: Long): String {
        if (epochSec <= 0L) return ""
        return runCatching {
            DATE_FORMATTER.format(Instant.ofEpochSecond(epochSec))
        }.getOrDefault("")
    }
}
