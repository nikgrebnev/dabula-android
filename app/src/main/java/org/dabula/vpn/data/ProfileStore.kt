package org.dabula.vpn.data

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.dabula.vpn.model.AppNetworkRoute
import org.dabula.vpn.model.DomainRouteRule
import org.dabula.vpn.model.DomainRouteValidator
import org.dabula.vpn.model.ExitEntry
import org.dabula.vpn.model.NetworkIdGenerator
import org.dabula.vpn.model.NetworkSyncConfig
import org.dabula.vpn.model.NetworkSyncRuntimeStatus
import org.dabula.vpn.model.ProfileSummary
import org.dabula.vpn.model.ResolvedAppRoute
import org.dabula.vpn.model.SplitMode
import org.dabula.vpn.model.StoredNetworkProfile
import org.dabula.vpn.model.SyncedExitGroupPreset
import org.dabula.vpn.model.SyncedRouteSetRef
import org.json.JSONArray
import org.json.JSONObject
import java.security.GeneralSecurityException
import java.security.InvalidKeyException
import java.security.KeyStore
import javax.crypto.AEADBadTagException

object AppExitRuleEncoder {
    fun encodeJson(
        perAppExits: Map<String, Set<String>>,
        knownExits: Set<String>?,
        selfVpnIp: String = "",
        resolveUid: (String) -> Int?
    ): String? {
        if (knownExits == null) {
            return null
        }
        if (knownExits.isEmpty()) {
            return "[]"
        }
        val selfIpClean = selfVpnIp.trim()
        val rulesByUid = linkedMapOf<Int, LinkedHashSet<String>>()
        val sortedEntries = perAppExits.entries.sortedBy { it.key }
        for ((pkg, exits) in sortedEntries) {
            val uid = resolveUid(pkg) ?: continue
            if (uid < 0) continue
            val filtered = exits
                .asSequence()
                .map { it.trim() }
                .filter {
                    it.isNotEmpty() &&
                        it in knownExits &&
                        (selfIpClean.isEmpty() || it != selfIpClean)
                }
                .toList()
            if (filtered.isEmpty()) continue
            val target = rulesByUid.getOrPut(uid) { linkedSetOf() }
            target.addAll(filtered)
        }

        val root = JSONArray()
        for ((uid, exitSet) in rulesByUid.entries.sortedBy { it.key }) {
            val obj = JSONObject()
            obj.put("uid", uid)
            val exitsArr = JSONArray()
            for (ip in exitSet.sorted()) {
                exitsArr.put(ip)
            }
            obj.put("exits", exitsArr)
            root.put(obj)
        }
        return root.toString()
    }
}

data class MultiNetworkState(
    val networks: List<StoredNetworkProfile>,
    val defaultNetworkId: String?,
    val appRoutes: Map<String, AppNetworkRoute>
)

data class MigrationOutcome(
    val state: MultiNetworkState,
    val migratedNetworks: Boolean,
    val migratedRoutes: Boolean
)

object MultiNetworkStorage {
    fun normalizeDefaultNetworkId(
        networks: List<StoredNetworkProfile>,
        currentDefaultId: String?
    ): String? {
        if (networks.isEmpty()) return null
        val requested = currentDefaultId?.trim().orEmpty()
        if (requested.isNotEmpty() && networks.any { it.id == requested && it.enabled }) {
            return requested
        }
        return networks.firstOrNull { it.enabled }?.id ?: networks.first().id
    }

    fun migrateLegacyIfNeeded(
        existingNetworksJson: String?,
        existingDefaultId: String?,
        existingRoutesJson: String?,
        legacyQr: String?,
        legacySummaryJson: String?,
        legacyPerAppExits: Map<String, Set<String>>,
        nowMs: Long = System.currentTimeMillis()
    ): MigrationOutcome {
        var migratedNetworks = false
        val networks: List<StoredNetworkProfile>
        if (existingNetworksJson == null) {
            val cleanLegacyQr = legacyQr?.trim().orEmpty()
            if (cleanLegacyQr.isNotEmpty()) {
                val summary = legacySummaryJson?.let {
                    runCatching { ProfileSummary.fromJson(it) }.getOrNull()
                }
                val certName = summary?.name?.trim().orEmpty()
                val migrated = StoredNetworkProfile(
                    id = "net-1",
                    name = certName.ifBlank { "Default" },
                    qr = cleanLegacyQr,
                    enabled = true,
                    vpnIp = summary?.vpnIp?.trim().orEmpty(),
                    certName = certName,
                    expiresAtEpochSec = summary?.notAfter ?: 0L,
                    addedAtEpochMs = nowMs
                )
                networks = listOf(migrated)
                migratedNetworks = true
            } else {
                networks = emptyList()
            }
        } else {
            networks = StoredNetworkProfile.listFromJson(existingNetworksJson)
        }

        val defaultNetworkId = if (migratedNetworks) {
            "net-1"
        } else {
            normalizeDefaultNetworkId(networks, existingDefaultId)
        }

        var migratedRoutes = false
        val appRoutes: Map<String, AppNetworkRoute>
        if (existingRoutesJson == null) {
            val converted = linkedMapOf<String, AppNetworkRoute>()
            for ((pkg, exits) in legacyPerAppExits.entries.sortedBy { it.key }) {
                val cleanPkg = pkg.trim()
                if (cleanPkg.isEmpty()) continue
                val cleanExits = exits
                    .asSequence()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .distinct()
                    .sorted()
                    .toList()
                if (cleanExits.isNotEmpty()) {
                    converted[cleanPkg] = AppNetworkRoute(networkId = "", exits = cleanExits)
                }
            }
            appRoutes = converted.toMap()
            migratedRoutes = appRoutes.isNotEmpty()
        } else {
            appRoutes = AppNetworkRoute.mapFromJson(existingRoutesJson)
        }

        return MigrationOutcome(
            state = MultiNetworkState(
                networks = networks,
                defaultNetworkId = defaultNetworkId,
                appRoutes = appRoutes
            ),
            migratedNetworks = migratedNetworks,
            migratedRoutes = migratedRoutes
        )
    }

    fun addOrUpdateNetwork(
        networks: List<StoredNetworkProfile>,
        defaultNetworkId: String?,
        profile: StoredNetworkProfile,
        nowMs: Long = System.currentTimeMillis()
    ): Pair<List<StoredNetworkProfile>, String?> {
        val cleanQr = profile.qr.trim()
        require(cleanQr.isNotEmpty()) { "Network QR payload cannot be empty" }

        val existingIds = networks.map { it.id }
        val sanitizedId = NetworkIdGenerator.sanitize(profile.id)
        val resolvedId = sanitizedId.ifEmpty { NetworkIdGenerator.nextId(existingIds) }
        val existingIdx = networks.indexOfFirst { it.id == resolvedId }
        val existing = if (existingIdx >= 0) networks[existingIdx] else null

        val normalized = profile.copy(
            id = resolvedId,
            name = profile.name.trim().ifEmpty {
                profile.certName.trim().ifEmpty { resolvedId }
            },
            qr = cleanQr,
            vpnIp = profile.vpnIp.trim(),
            certName = profile.certName.trim(),
            addedAtEpochMs = when {
                profile.addedAtEpochMs > 0L -> profile.addedAtEpochMs
                existing != null && existing.addedAtEpochMs > 0L -> existing.addedAtEpochMs
                else -> nowMs
            }
        )

        val updated = networks.toMutableList()
        if (existingIdx >= 0) {
            updated[existingIdx] = normalized
        } else {
            updated.add(normalized)
        }

        val nextDefault = normalizeDefaultNetworkId(updated, defaultNetworkId)
        return updated.toList() to nextDefault
    }

    fun normalizeCachedExits(exits: List<ExitEntry>): List<ExitEntry> {
        val seenIps = hashSetOf<String>()
        return buildList {
            for (exit in exits) {
                val cleanIp = exit.ip.trim()
                if (cleanIp.isEmpty() || !seenIps.add(cleanIp)) continue
                add(ExitEntry(ip = cleanIp, name = exit.name.trim()))
            }
        }
    }

    fun replaceNetworkQr(
        networks: List<StoredNetworkProfile>,
        networkId: String,
        newQr: String,
        summary: ProfileSummary?
    ): Pair<List<StoredNetworkProfile>, StoredNetworkProfile?> {
        val cleanId = networkId.trim()
        val cleanQr = newQr.trim()
        if (cleanId.isEmpty() || cleanQr.isEmpty()) {
            return networks to null
        }
        val idx = networks.indexOfFirst { it.id == cleanId }
        if (idx < 0) {
            return networks to null
        }
        val existing = networks[idx]
        val updatedProfile = if (summary != null) {
            val summaryExits = normalizeCachedExits(summary.exits)
            existing.copy(
                qr = cleanQr,
                vpnIp = summary.vpnIp.trim(),
                certName = summary.name.trim(),
                expiresAtEpochSec = summary.notAfter,
                cachedExits = summaryExits.ifEmpty { existing.cachedExits }
            )
        } else {
            existing.copy(qr = cleanQr)
        }
        val updated = networks.toMutableList()
        updated[idx] = updatedProfile
        return updated.toList() to updatedProfile
    }

    fun replaceNetworkQr(
        state: MultiNetworkState,
        networkId: String,
        newQr: String,
        summary: ProfileSummary?
    ): Pair<MultiNetworkState, StoredNetworkProfile?> {
        val (updatedNetworks, replaced) = replaceNetworkQr(
            networks = state.networks,
            networkId = networkId,
            newQr = newQr,
            summary = summary
        )
        return state.copy(networks = updatedNetworks) to replaced
    }

    fun updateCachedExits(
        networks: List<StoredNetworkProfile>,
        networkId: String,
        exits: List<ExitEntry>
    ): Pair<List<StoredNetworkProfile>, Boolean> {
        val cleanId = networkId.trim()
        if (cleanId.isEmpty()) return networks to false
        val idx = networks.indexOfFirst { it.id == cleanId }
        if (idx < 0) return networks to false
        val existing = networks[idx]
        val normalized = normalizeCachedExits(exits)
        val existingPairs = existing.cachedExits.map { it.ip.trim() to it.name.trim() }
        val nextPairs = normalized.map { it.ip to it.name }
        if (existingPairs == nextPairs) {
            return networks to false
        }
        val updated = networks.toMutableList()
        updated[idx] = existing.copy(cachedExits = normalized)
        return updated.toList() to true
    }

    fun normalizeExitPool(exits: List<String>): List<String> {
        return exits.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .toList()
    }

    fun setPreferredExit(
        networks: List<StoredNetworkProfile>,
        networkId: String,
        exitIp: String
    ): Pair<List<StoredNetworkProfile>, Boolean> {
        val cleanId = networkId.trim()
        if (cleanId.isEmpty()) return networks to false
        val idx = networks.indexOfFirst { it.id == cleanId }
        if (idx < 0) return networks to false
        val cleanExit = exitIp.trim()
        val existing = networks[idx]
        if (existing.preferredExitIp == cleanExit) {
            return networks to true
        }
        val updated = networks.toMutableList()
        updated[idx] = existing.copy(preferredExitIp = cleanExit)
        return updated.toList() to true
    }

    fun setExitPool(
        networks: List<StoredNetworkProfile>,
        networkId: String,
        exits: List<String>
    ): Pair<List<StoredNetworkProfile>, Boolean> {
        val cleanId = networkId.trim()
        if (cleanId.isEmpty()) return networks to false
        val idx = networks.indexOfFirst { it.id == cleanId }
        if (idx < 0) return networks to false
        val normalized = normalizeExitPool(exits)
        val existing = networks[idx]
        if (existing.exitPool == normalized) {
            return networks to true
        }
        val updated = networks.toMutableList()
        updated[idx] = existing.copy(exitPool = normalized)
        return updated.toList() to true
    }

    fun remapRouteOnNetworkRemoved(
        route: AppNetworkRoute,
        removedNetworkId: String,
        wasDefaultRemoved: Boolean = false
    ): AppNetworkRoute {
        val cleanRemovedId = removedNetworkId.trim()
        val norm = route.normalized()
        return if (norm.networkId == cleanRemovedId || (wasDefaultRemoved && norm.networkId.isEmpty())) {
            AppNetworkRoute(networkId = "", exits = emptyList())
        } else {
            norm
        }
    }

    fun removeNetwork(
        networks: List<StoredNetworkProfile>,
        defaultNetworkId: String?,
        appRoutes: Map<String, AppNetworkRoute>,
        removeNetworkId: String
    ): MultiNetworkState {
        val cleanRemoveId = removeNetworkId.trim()
        val remaining = networks.filterNot { it.id == cleanRemoveId }
        val wasDefaultRemoved = defaultNetworkId?.trim() == cleanRemoveId

        val nextDefault = normalizeDefaultNetworkId(
            remaining,
            if (wasDefaultRemoved) null else defaultNetworkId
        )

        val updatedRoutes = linkedMapOf<String, AppNetworkRoute>()
        for ((pkg, route) in appRoutes) {
            val cleanPkg = pkg.trim()
            if (cleanPkg.isEmpty()) continue
            val remapped = remapRouteOnNetworkRemoved(
                route = route,
                removedNetworkId = cleanRemoveId,
                wasDefaultRemoved = wasDefaultRemoved
            )
            if (!remapped.isDefault) {
                updatedRoutes[cleanPkg] = remapped
            }
        }

        return MultiNetworkState(
            networks = remaining,
            defaultNetworkId = nextDefault,
            appRoutes = updatedRoutes.toMap()
        )
    }

    fun resolveAppRoutes(
        appRoutes: Map<String, AppNetworkRoute>,
        defaultNetworkId: String,
        activeNetworkIds: Set<String> = emptySet(),
        resolveUid: (String) -> Int?
    ): List<ResolvedAppRoute> {
        val cleanDefault = defaultNetworkId.trim()
        val byUid = linkedMapOf<Int, Pair<String, LinkedHashSet<String>>>()
        for ((pkg, route) in appRoutes.entries.sortedBy { it.key }) {
            val uid = resolveUid(pkg) ?: continue
            if (uid < 0) continue
            val norm = route.normalized()
            val targetNetId = norm.networkId.ifEmpty { cleanDefault }
            if (targetNetId.isEmpty()) continue
            if (activeNetworkIds.isNotEmpty() && targetNetId !in activeNetworkIds) continue

            val existing = byUid[uid]
            if (existing == null) {
                val exits = linkedSetOf<String>().apply { addAll(norm.exits) }
                byUid[uid] = targetNetId to exits
            } else if (existing.first == targetNetId) {
                existing.second.addAll(norm.exits)
            }
        }
        return byUid.entries
            .sortedBy { it.key }
            .map { (uid, pair) ->
                ResolvedAppRoute(
                    uid = uid,
                    networkId = pair.first,
                    exits = pair.second.sorted()
                )
            }
    }
}

data class SplitTunnelMemoryState(
    val mode: SplitMode,
    val selectedPackages: Set<String>,
    val excludedPackages: Set<String>?,
    val includedPackages: Set<String>?
)

object SplitModeMemory {
    fun resolveExcluded(state: SplitTunnelMemoryState): Set<String> {
        state.excludedPackages?.let { return it }
        return if (state.mode == SplitMode.EXCLUDE_SELECTED) state.selectedPackages else emptySet()
    }

    fun resolveIncluded(state: SplitTunnelMemoryState): Set<String> {
        state.includedPackages?.let { return it }
        return if (state.mode == SplitMode.INCLUDE_ONLY) state.selectedPackages else emptySet()
    }

    fun withSelectedPackages(
        state: SplitTunnelMemoryState,
        packages: Set<String>
    ): SplitTunnelMemoryState {
        val clean = packages.toSet()
        val excluded = resolveExcluded(state)
        val included = resolveIncluded(state)
        return if (state.mode == SplitMode.INCLUDE_ONLY) {
            state.copy(
                selectedPackages = clean,
                excludedPackages = excluded,
                includedPackages = clean
            )
        } else {
            state.copy(
                selectedPackages = clean,
                excludedPackages = clean,
                includedPackages = included
            )
        }
    }

    fun switchMode(
        state: SplitTunnelMemoryState,
        includeOnly: Boolean
    ): Pair<SplitTunnelMemoryState, Set<String>> {
        val baseExcluded = resolveExcluded(state)
        val baseIncluded = resolveIncluded(state)
        val savedExcluded = when (state.mode) {
            SplitMode.INCLUDE_ONLY -> baseExcluded
            SplitMode.EXCLUDE_SELECTED -> state.selectedPackages.toSet()
            SplitMode.ALL -> emptySet()
        }
        val savedIncluded = when (state.mode) {
            SplitMode.INCLUDE_ONLY -> state.selectedPackages.toSet()
            else -> baseIncluded
        }

        val target = if (includeOnly) savedIncluded else savedExcluded
        val nextMode = when {
            includeOnly -> SplitMode.INCLUDE_ONLY
            target.isEmpty() -> SplitMode.ALL
            else -> SplitMode.EXCLUDE_SELECTED
        }
        val nextState = SplitTunnelMemoryState(
            mode = nextMode,
            selectedPackages = target,
            excludedPackages = savedExcluded,
            includedPackages = savedIncluded
        )
        return nextState to target
    }
}

class ProfileStore internal constructor(
    private val prefs: SharedPreferences?,
    val storageError: String? = null
) {
    init {
        if (prefs != null) {
            ensureMigratedLocked()
        }
    }

    private fun requirePrefs(): SharedPreferences {
        return prefs ?: throw IllegalStateException(
            storageError ?: "Encrypted profile storage unavailable"
        )
    }

    @Synchronized
    private fun ensureMigratedLocked() {
        val storePrefs = prefs ?: return
        val existingNetworksJson = storePrefs.getString(KEY_NETWORKS_JSON, null)
        val existingRoutesJson = storePrefs.getString(KEY_APP_NETWORK_ROUTES, null)
        if (existingNetworksJson != null && existingRoutesJson != null) {
            return
        }

        val outcome = MultiNetworkStorage.migrateLegacyIfNeeded(
            existingNetworksJson = existingNetworksJson,
            existingDefaultId = storePrefs.getString(KEY_DEFAULT_NETWORK_ID, null),
            existingRoutesJson = existingRoutesJson,
            legacyQr = storePrefs.getString(KEY_QR, null),
            legacySummaryJson = storePrefs.getString(KEY_PROFILE_SUMMARY_JSON, null),
            legacyPerAppExits = readLegacyPerAppExitsRaw(storePrefs)
        )

        val editor = storePrefs.edit()
        var changed = false
        if (existingNetworksJson == null && outcome.migratedNetworks) {
            editor.putString(
                KEY_NETWORKS_JSON,
                StoredNetworkProfile.listToJson(outcome.state.networks)
            )
            val defId = outcome.state.defaultNetworkId
            if (defId != null) {
                editor.putString(KEY_DEFAULT_NETWORK_ID, defId)
            }
            changed = true
        }
        if (existingRoutesJson == null && outcome.migratedRoutes) {
            editor.putString(
                KEY_APP_NETWORK_ROUTES,
                AppNetworkRoute.mapToJson(outcome.state.appRoutes)
            )
            changed = true
        }
        if (changed) {
            editor.apply()
        }
    }

    private fun readLegacyPerAppExitsRaw(storePrefs: SharedPreferences): Map<String, Set<String>> {
        val raw = storePrefs.getString(KEY_PER_APP_EXITS, null) ?: return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            val result = linkedMapOf<String, Set<String>>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val pkg = keys.next()
                val arr = obj.optJSONArray(pkg) ?: continue
                val set = linkedSetOf<String>()
                for (i in 0 until arr.length()) {
                    val ip = arr.optString(i, "").trim()
                    if (ip.isNotEmpty()) set.add(ip)
                }
                if (set.isNotEmpty()) {
                    result[pkg] = set
                }
            }
            result.toMap()
        }.getOrDefault(emptyMap())
    }

    @Synchronized
    fun loadNetworks(): List<StoredNetworkProfile> {
        val storePrefs = prefs ?: return emptyList()
        ensureMigratedLocked()
        val raw = storePrefs.getString(KEY_NETWORKS_JSON, null) ?: return emptyList()
        return runCatching { StoredNetworkProfile.listFromJson(raw) }.getOrDefault(emptyList())
    }

    @Synchronized
    fun saveNetworks(networks: List<StoredNetworkProfile>) {
        val storePrefs = requirePrefs()
        val seenIds = hashSetOf<String>()
        val normalized = buildList {
            for (item in networks) {
                val cleanQr = item.qr.trim()
                if (cleanQr.isEmpty()) continue
                val sanitizedId = NetworkIdGenerator.sanitize(item.id)
                val resolvedId = sanitizedId.ifEmpty { NetworkIdGenerator.nextId(seenIds) }
                if (!seenIds.add(resolvedId)) continue
                add(
                    item.copy(
                        id = resolvedId,
                        name = item.name.trim().ifEmpty {
                            item.certName.trim().ifEmpty { resolvedId }
                        },
                        qr = cleanQr,
                        vpnIp = item.vpnIp.trim(),
                        certName = item.certName.trim()
                    )
                )
            }
        }

        val currentDefault = storePrefs.getString(KEY_DEFAULT_NETWORK_ID, null)
        val nextDefault = MultiNetworkStorage.normalizeDefaultNetworkId(normalized, currentDefault)

        val editor = storePrefs.edit()
            .putString(KEY_NETWORKS_JSON, StoredNetworkProfile.listToJson(normalized))
        if (nextDefault != null) {
            editor.putString(KEY_DEFAULT_NETWORK_ID, nextDefault)
        } else {
            editor.remove(KEY_DEFAULT_NETWORK_ID)
        }
        syncLegacyQrToEditor(editor, normalized, nextDefault)
        editor.apply()
    }

    @Synchronized
    fun addOrUpdateNetwork(profile: StoredNetworkProfile): StoredNetworkProfile {
        requirePrefs()
        val current = loadNetworks()
        val currentDefault = getDefaultNetworkId()
        val (updated, nextDefault) = MultiNetworkStorage.addOrUpdateNetwork(
            networks = current,
            defaultNetworkId = currentDefault,
            profile = profile
        )
        val saved = updated.first {
            val sanitized = NetworkIdGenerator.sanitize(profile.id)
            if (sanitized.isNotEmpty()) it.id == sanitized else it.qr == profile.qr.trim()
        }

        val editor = requirePrefs().edit()
            .putString(KEY_NETWORKS_JSON, StoredNetworkProfile.listToJson(updated))
        if (nextDefault != null) {
            editor.putString(KEY_DEFAULT_NETWORK_ID, nextDefault)
        } else {
            editor.remove(KEY_DEFAULT_NETWORK_ID)
        }
        syncLegacyQrToEditor(editor, updated, nextDefault)
        editor.apply()
        return saved
    }

    @Synchronized
    fun replaceNetworkQr(
        networkId: String,
        newQr: String,
        summary: ProfileSummary?
    ): StoredNetworkProfile? {
        val storePrefs = requirePrefs()
        ensureMigratedLocked()
        val current = loadNetworks()
        val (updated, replaced) = MultiNetworkStorage.replaceNetworkQr(
            networks = current,
            networkId = networkId,
            newQr = newQr,
            summary = summary
        )
        if (replaced == null) return null

        val currentDefault = storePrefs.getString(KEY_DEFAULT_NETWORK_ID, null)
        val editor = storePrefs.edit()
            .putString(KEY_NETWORKS_JSON, StoredNetworkProfile.listToJson(updated))
        syncLegacyQrToEditor(editor, updated, currentDefault)
        editor.apply()
        return replaced
    }

    @Synchronized
    fun updateCachedExits(networkId: String, exits: List<ExitEntry>) {
        val storePrefs = prefs ?: return
        ensureMigratedLocked()
        val current = loadNetworks()
        val (updated, changed) = MultiNetworkStorage.updateCachedExits(current, networkId, exits)
        if (!changed) return
        storePrefs.edit()
            .putString(KEY_NETWORKS_JSON, StoredNetworkProfile.listToJson(updated))
            .apply()
    }

    @Synchronized
    fun setPreferredExit(networkId: String, exitIp: String): Boolean {
        val storePrefs = prefs ?: return false
        ensureMigratedLocked()
        val current = loadNetworks()
        val (updated, found) = MultiNetworkStorage.setPreferredExit(current, networkId, exitIp)
        if (!found) return false
        if (updated != current) {
            storePrefs.edit()
                .putString(KEY_NETWORKS_JSON, StoredNetworkProfile.listToJson(updated))
                .apply()
        }
        return true
    }

    @Synchronized
    fun setExitPool(networkId: String, exits: List<String>): Boolean {
        val storePrefs = prefs ?: return false
        ensureMigratedLocked()
        val current = loadNetworks()
        val (updated, found) = MultiNetworkStorage.setExitPool(current, networkId, exits)
        if (!found) return false
        if (updated != current) {
            storePrefs.edit()
                .putString(KEY_NETWORKS_JSON, StoredNetworkProfile.listToJson(updated))
                .apply()
        }
        return true
    }

    @Synchronized
    fun findMatchingNetwork(qr: String, summary: ProfileSummary?): StoredNetworkProfile? {
        ensureMigratedLocked()
        val networks = loadNetworks()
        val defaultId = getDefaultNetworkId().orEmpty()
        return QrPayloadMatcher.findMatchingProfile(
            existing = networks,
            newQr = qr,
            newSummary = summary,
            defaultNetworkId = defaultId
        )
    }

    @Synchronized
    fun renameNetwork(networkId: String, newName: String) {
        requirePrefs()
        val cleanId = networkId.trim()
        val cleanName = newName.trim()
        if (cleanId.isEmpty() || cleanName.isEmpty()) return
        val current = loadNetworks()
        var changed = false
        val updated = current.map { net ->
            if (net.id == cleanId) {
                changed = true
                net.copy(name = cleanName)
            } else {
                net
            }
        }
        if (changed) {
            saveNetworks(updated)
        }
    }

    @Synchronized
    fun setNetworkEnabled(networkId: String, enabled: Boolean) {
        requirePrefs()
        val cleanId = networkId.trim()
        if (cleanId.isEmpty()) return
        val current = loadNetworks()
        var changed = false
        val updated = current.map { net ->
            if (net.id == cleanId && net.enabled != enabled) {
                changed = true
                net.copy(enabled = enabled)
            } else {
                net
            }
        }
        if (changed) {
            saveNetworks(updated)
        }
    }

    @Synchronized
    fun removeNetwork(networkId: String) {
        val storePrefs = requirePrefs()
        val currentNetworks = loadNetworks()
        val currentDefault = storePrefs.getString(KEY_DEFAULT_NETWORK_ID, null)
        val currentRoutes = loadAppNetworkRoutes()

        val nextState = MultiNetworkStorage.removeNetwork(
            networks = currentNetworks,
            defaultNetworkId = currentDefault,
            appRoutes = currentRoutes,
            removeNetworkId = networkId
        )

        val editor = storePrefs.edit()
            .putString(KEY_NETWORKS_JSON, StoredNetworkProfile.listToJson(nextState.networks))
            .putString(KEY_APP_NETWORK_ROUTES, AppNetworkRoute.mapToJson(nextState.appRoutes))

        if (nextState.defaultNetworkId != null) {
            editor.putString(KEY_DEFAULT_NETWORK_ID, nextState.defaultNetworkId)
        } else {
            editor.remove(KEY_DEFAULT_NETWORK_ID)
        }

        syncLegacyPerAppExitsToEditor(editor, nextState.appRoutes)
        syncLegacyQrToEditor(editor, nextState.networks, nextState.defaultNetworkId)
        if (nextState.networks.isEmpty()) {
            editor.remove(KEY_PROFILE_SUMMARY_JSON)
        }
        val cleanRemoveId = networkId.trim()
        if (cleanRemoveId.isNotEmpty()) {
            editor.remove(KEY_PREFIX_LOCAL_DOMAIN_ROUTES + cleanRemoveId)
            editor.remove(KEY_PREFIX_SYNCED_DOMAIN_ROUTES + cleanRemoveId)
            editor.remove(KEY_PREFIX_SYNCED_PRESETS + cleanRemoveId)
            editor.remove(KEY_PREFIX_SYNCED_DEFAULT_ACTION + cleanRemoveId)
            editor.remove(KEY_PREFIX_SYNCED_ROUTE_SETS + cleanRemoveId)
            editor.remove(KEY_PREFIX_LOCAL_DEFAULT_ACTION + cleanRemoveId)
            editor.remove(KEY_PREFIX_LOCAL_ROUTE_SETS + cleanRemoveId)
            editor.remove(KEY_PREFIX_SYNCED_REV + cleanRemoveId)
            editor.remove(KEY_PREFIX_PENDING_APPROVAL + cleanRemoveId)
            editor.remove(KEY_PREFIX_PENDING_REV + cleanRemoveId)
            editor.remove(KEY_PREFIX_PENDING_SUMMARY + cleanRemoveId)
            editor.remove(KEY_PREFIX_DISMISSED_PENDING_REV + cleanRemoveId)
            editor.remove(KEY_PREFIX_SYNC_CONFIG + cleanRemoveId)
        }
        editor.apply()
    }

    @Synchronized
    fun getDefaultNetworkId(): String? {
        val storePrefs = prefs ?: return null
        ensureMigratedLocked()
        val networks = loadNetworks()
        val storedDefault = storePrefs.getString(KEY_DEFAULT_NETWORK_ID, null)
        return MultiNetworkStorage.normalizeDefaultNetworkId(networks, storedDefault)
    }

    @Synchronized
    fun setDefaultNetworkId(networkId: String): Boolean {
        val storePrefs = requirePrefs()
        val cleanId = networkId.trim()
        val networks = loadNetworks()
        if (cleanId.isEmpty() || networks.none { it.id == cleanId && it.enabled }) {
            return false
        }
        val editor = storePrefs.edit()
            .putString(KEY_DEFAULT_NETWORK_ID, cleanId)
        syncLegacyQrToEditor(editor, networks, cleanId)
        editor.apply()
        return true
    }

    @Synchronized
    fun loadAppNetworkRoutes(): Map<String, AppNetworkRoute> {
        val storePrefs = prefs ?: return emptyMap()
        ensureMigratedLocked()
        val raw = storePrefs.getString(KEY_APP_NETWORK_ROUTES, null)
        if (raw != null) {
            return runCatching { AppNetworkRoute.mapFromJson(raw) }.getOrDefault(emptyMap())
        }
        val legacyExits = readLegacyPerAppExitsRaw(storePrefs)
        return legacyExits.mapValues { (_, exits) ->
            AppNetworkRoute(networkId = "", exits = exits.sorted())
        }
    }

    @Synchronized
    fun saveAppNetworkRoutes(routes: Map<String, AppNetworkRoute>) {
        val storePrefs = requirePrefs()
        val normalized = linkedMapOf<String, AppNetworkRoute>()
        for ((pkg, route) in routes) {
            val cleanPkg = pkg.trim()
            if (cleanPkg.isEmpty()) continue
            val norm = route.normalized()
            if (!norm.isDefault) {
                normalized[cleanPkg] = norm
            }
        }
        val editor = storePrefs.edit()
            .putString(KEY_APP_NETWORK_ROUTES, AppNetworkRoute.mapToJson(normalized))
        syncLegacyPerAppExitsToEditor(editor, normalized)
        editor.apply()
    }

    @Synchronized
    fun saveProfile(qr: String, summaryJson: String) {
        val storePrefs = requirePrefs()
        ensureMigratedLocked()
        val cleanQr = qr.trim()
        val summary = runCatching { ProfileSummary.fromJson(summaryJson) }.getOrNull()
        val currentNetworks = loadNetworks()
        val targetId = getDefaultNetworkId()
            ?: currentNetworks.firstOrNull()?.id
            ?: "net-1"
        val existing = currentNetworks.firstOrNull { it.id == targetId }
        val certName = summary?.name?.trim().orEmpty()
        val summaryExits = MultiNetworkStorage.normalizeCachedExits(summary?.exits.orEmpty())
        val profile = StoredNetworkProfile(
            id = targetId,
            name = existing?.name?.takeIf { it.isNotBlank() }
                ?: certName.ifBlank { "Default" },
            qr = cleanQr,
            enabled = existing?.enabled ?: true,
            vpnIp = summary?.vpnIp?.trim().orEmpty(),
            certName = certName,
            expiresAtEpochSec = summary?.notAfter ?: 0L,
            addedAtEpochMs = existing?.addedAtEpochMs?.takeIf { it > 0L }
                ?: System.currentTimeMillis(),
            cachedExits = summaryExits.ifEmpty { existing?.cachedExits.orEmpty() }
        )
        val (updated, nextDefault) = MultiNetworkStorage.addOrUpdateNetwork(
            networks = currentNetworks,
            defaultNetworkId = targetId,
            profile = profile
        )

        val editor = storePrefs.edit()
            .putString(KEY_QR, cleanQr)
            .putString(KEY_PROFILE_SUMMARY_JSON, summaryJson)
            .putString(KEY_NETWORKS_JSON, StoredNetworkProfile.listToJson(updated))
        if (nextDefault != null) {
            editor.putString(KEY_DEFAULT_NETWORK_ID, nextDefault)
        }
        editor.apply()
    }

    @Synchronized
    fun getQr(): String? {
        val storePrefs = prefs ?: return null
        ensureMigratedLocked()
        val networks = loadNetworks()
        val defaultId = getDefaultNetworkId()
        val activeNetwork = networks.firstOrNull { it.id == defaultId }
            ?: networks.firstOrNull { it.enabled }
            ?: networks.firstOrNull()
        if (activeNetwork != null && activeNetwork.qr.isNotBlank()) {
            return activeNetwork.qr
        }
        return storePrefs.getString(KEY_QR, null)?.takeIf { it.isNotBlank() }
    }

    fun getProfileSummary(): ProfileSummary? {
        val raw = prefs?.getString(KEY_PROFILE_SUMMARY_JSON, null) ?: return null
        return runCatching { ProfileSummary.fromJson(raw) }.getOrNull()
    }

    fun hasProfile(): Boolean = loadNetworks().isNotEmpty() || getQr() != null

    fun getSplitMode(): SplitMode {
        val raw = prefs?.getString(KEY_SPLIT_MODE, SplitMode.ALL.name) ?: SplitMode.ALL.name
        return runCatching { SplitMode.valueOf(raw) }.getOrDefault(SplitMode.ALL)
    }

    fun setSplitMode(mode: SplitMode) {
        requirePrefs().edit().putString(KEY_SPLIT_MODE, mode.name).apply()
    }

    fun getSelectedPackages(): Set<String> {
        return prefs?.getStringSet(KEY_SELECTED_PACKAGES, emptySet())?.toSet() ?: emptySet()
    }

    @Synchronized
    fun setSelectedPackages(packages: Set<String>) {
        val storePrefs = requirePrefs()
        val state = readSplitMemoryStateLocked(storePrefs)
        val next = SplitModeMemory.withSelectedPackages(state, packages)
        val editor = storePrefs.edit()
            .putStringSet(KEY_SELECTED_PACKAGES, next.selectedPackages)
        next.excludedPackages?.let { editor.putStringSet(KEY_EXCLUDED_PACKAGES, it) }
        next.includedPackages?.let { editor.putStringSet(KEY_INCLUDED_PACKAGES, it) }
        editor.apply()
    }

    @Synchronized
    fun toggleSelectedPackage(packageName: String, selected: Boolean): Set<String> {
        val updated = getSelectedPackages().toMutableSet()
        if (selected) {
            updated.add(packageName)
        } else {
            updated.remove(packageName)
        }
        setSelectedPackages(updated)
        return updated
    }

    @Synchronized
    fun getExcludedPackages(): Set<String> {
        val storePrefs = prefs ?: return emptySet()
        val state = readSplitMemoryStateLocked(storePrefs)
        if (state.excludedPackages != null) {
            return state.excludedPackages
        }
        val seeded = SplitModeMemory.resolveExcluded(state)
        storePrefs.edit().putStringSet(KEY_EXCLUDED_PACKAGES, seeded).apply()
        return seeded
    }

    @Synchronized
    fun getIncludedPackages(): Set<String> {
        val storePrefs = prefs ?: return emptySet()
        val state = readSplitMemoryStateLocked(storePrefs)
        if (state.includedPackages != null) {
            return state.includedPackages
        }
        val seeded = SplitModeMemory.resolveIncluded(state)
        storePrefs.edit().putStringSet(KEY_INCLUDED_PACKAGES, seeded).apply()
        return seeded
    }

    @Synchronized
    fun getExcludedPackagesCount(): Int = getExcludedPackages().size

    @Synchronized
    fun getIncludedPackagesCount(): Int = getIncludedPackages().size

    @Synchronized
    fun switchRoutingMode(includeOnly: Boolean): Set<String> {
        val storePrefs = requirePrefs()
        val state = readSplitMemoryStateLocked(storePrefs)
        val (next, target) = SplitModeMemory.switchMode(state, includeOnly)
        val editor = storePrefs.edit()
            .putString(KEY_SPLIT_MODE, next.mode.name)
            .putStringSet(KEY_SELECTED_PACKAGES, next.selectedPackages)
        next.excludedPackages?.let { editor.putStringSet(KEY_EXCLUDED_PACKAGES, it) }
        next.includedPackages?.let { editor.putStringSet(KEY_INCLUDED_PACKAGES, it) }
        editor.apply()
        return target.toSet()
    }

    private fun readSplitMemoryStateLocked(storePrefs: SharedPreferences): SplitTunnelMemoryState {
        val mode = getSplitMode()
        val selected = storePrefs.getStringSet(KEY_SELECTED_PACKAGES, emptySet())?.toSet() ?: emptySet()
        val excluded = if (storePrefs.contains(KEY_EXCLUDED_PACKAGES)) {
            storePrefs.getStringSet(KEY_EXCLUDED_PACKAGES, emptySet())?.toSet() ?: emptySet()
        } else {
            null
        }
        val included = if (storePrefs.contains(KEY_INCLUDED_PACKAGES)) {
            storePrefs.getStringSet(KEY_INCLUDED_PACKAGES, emptySet())?.toSet() ?: emptySet()
        } else {
            null
        }
        return SplitTunnelMemoryState(
            mode = mode,
            selectedPackages = selected,
            excludedPackages = excluded,
            includedPackages = included
        )
    }

    @Synchronized
    fun getPerAppExits(): Map<String, Set<String>> {
        val storePrefs = prefs ?: return emptyMap()
        ensureMigratedLocked()
        val legacy = readLegacyPerAppExitsRaw(storePrefs)
        if (legacy.isNotEmpty()) return legacy
        val routes = loadAppNetworkRoutes()
        return routes
            .mapValues { it.value.exits.toSet() }
    }

    @Synchronized
    fun setAppExits(packageName: String, exits: Set<String>) {
        val storePrefs = requirePrefs()
        ensureMigratedLocked()
        val cleanPkg = packageName.trim()
        if (cleanPkg.isEmpty()) return

        val cleaned = exits.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val currentRoutes = loadAppNetworkRoutes().toMutableMap()
        val existingNetId = currentRoutes[cleanPkg]?.networkId.orEmpty()
        val updatedRoute = AppNetworkRoute(
            networkId = existingNetId,
            exits = cleaned.sorted()
        ).normalized()
        if (updatedRoute.isDefault) {
            currentRoutes.remove(cleanPkg)
        } else {
            currentRoutes[cleanPkg] = updatedRoute
        }

        val editor = storePrefs.edit()
            .putString(KEY_APP_NETWORK_ROUTES, AppNetworkRoute.mapToJson(currentRoutes))
        syncLegacyPerAppExitsToEditor(editor, currentRoutes)
        editor.apply()
    }

    fun getShowSystemApps(): Boolean {
        return prefs?.getBoolean(KEY_SHOW_SYSTEM_APPS, false) ?: false
    }

    fun setShowSystemApps(show: Boolean) {
        requirePrefs().edit().putBoolean(KEY_SHOW_SYSTEM_APPS, show).apply()
    }

    fun isMeshDnsEnabled(): Boolean {
        return prefs?.getBoolean(KEY_MESH_DNS_ENABLED, false) ?: false
    }

    fun setMeshDnsEnabled(enabled: Boolean) {
        requirePrefs().edit().putBoolean(KEY_MESH_DNS_ENABLED, enabled).apply()
    }

    fun isSyncConfirmManually(): Boolean {
        return prefs?.getBoolean(KEY_SYNC_CONFIRM_MANUALLY, false) ?: false
    }

    fun setSyncConfirmManually(confirmManually: Boolean) {
        requirePrefs().edit().putBoolean(KEY_SYNC_CONFIRM_MANUALLY, confirmManually).apply()
    }

    @Synchronized
    fun loadLocalDomainRoutes(networkId: String): List<DomainRouteRule> {
        val cleanId = networkId.trim()
        if (cleanId.isEmpty()) return emptyList()
        val raw = prefs?.getString(KEY_PREFIX_LOCAL_DOMAIN_ROUTES + cleanId, null) ?: return emptyList()
        return DomainRouteRule.listFromStorageJson(raw, syncedDefault = false)
            .map { it.copy(synced = false) }
    }

    @Synchronized
    fun saveLocalDomainRoutes(networkId: String, rules: List<DomainRouteRule>) {
        val cleanId = networkId.trim()
        if (cleanId.isEmpty()) return
        val normalized = rules.mapNotNull { rule ->
            val pat = DomainRouteValidator.normalizePattern(rule.pattern)
            if (pat.isEmpty() || !DomainRouteValidator.isValidPattern(pat)) null
            else rule.copy(
                pattern = pat,
                exitGroup = rule.exitGroup.trim(),
                exitIp = rule.exitIp.trim(),
                action = rule.normalizedAction(),
                synced = false
            )
        }
        requirePrefs().edit()
            .putString(
                KEY_PREFIX_LOCAL_DOMAIN_ROUTES + cleanId,
                DomainRouteRule.listToStorageJson(normalized)
            )
            .apply()
    }

    @Synchronized
    fun hasSyncedPresets(networkId: String): Boolean {
        val cleanId = networkId.trim()
        if (cleanId.isEmpty()) return false
        return prefs?.contains(KEY_PREFIX_SYNCED_PRESETS + cleanId) == true
    }

    @Synchronized
    fun loadSyncedPresets(networkId: String): List<SyncedExitGroupPreset> {
        val cleanId = networkId.trim()
        if (cleanId.isEmpty()) return emptyList()
        val raw = prefs?.getString(KEY_PREFIX_SYNCED_PRESETS + cleanId, null) ?: return emptyList()
        return SyncedExitGroupPreset.listFromJson(raw)
    }

    @Synchronized
    fun loadSyncedDomainRoutes(networkId: String): List<DomainRouteRule> {
        val cleanId = networkId.trim()
        if (cleanId.isEmpty()) return emptyList()
        val raw = prefs?.getString(KEY_PREFIX_SYNCED_DOMAIN_ROUTES + cleanId, null) ?: return emptyList()
        return DomainRouteRule.listFromStorageJson(raw, syncedDefault = true)
            .map { it.copy(synced = true) }
    }

    @Synchronized
    fun loadSyncedDefaultAction(networkId: String): String {
        val cleanId = networkId.trim()
        if (cleanId.isEmpty()) return ""
        return prefs?.getString(KEY_PREFIX_SYNCED_DEFAULT_ACTION + cleanId, "")?.trim().orEmpty()
    }

    @Synchronized
    fun loadSyncedRouteSets(networkId: String): List<SyncedRouteSetRef> {
        val cleanId = networkId.trim()
        if (cleanId.isEmpty()) return emptyList()
        val raw = prefs?.getString(KEY_PREFIX_SYNCED_ROUTE_SETS + cleanId, null) ?: return emptyList()
        return SyncedRouteSetRef.listFromJson(raw)
    }

    @Synchronized
    fun loadLocalDefaultAction(networkId: String): String {
        val cleanId = networkId.trim()
        if (cleanId.isEmpty()) return ""
        return prefs?.getString(KEY_PREFIX_LOCAL_DEFAULT_ACTION + cleanId, "")?.trim().orEmpty()
    }

    @Synchronized
    fun saveLocalDefaultAction(networkId: String, defaultAction: String) {
        val cleanId = networkId.trim()
        if (cleanId.isEmpty()) return
        requirePrefs().edit()
            .putString(KEY_PREFIX_LOCAL_DEFAULT_ACTION + cleanId, defaultAction.trim())
            .apply()
    }

    @Synchronized
    fun loadLocalRouteSets(networkId: String): List<SyncedRouteSetRef> {
        val cleanId = networkId.trim()
        if (cleanId.isEmpty()) return emptyList()
        val raw = prefs?.getString(KEY_PREFIX_LOCAL_ROUTE_SETS + cleanId, null) ?: return emptyList()
        return SyncedRouteSetRef.listFromJson(raw)
    }

    @Synchronized
    fun saveLocalRouteSets(networkId: String, routeSets: List<SyncedRouteSetRef>) {
        val cleanId = networkId.trim()
        if (cleanId.isEmpty()) return
        val normalized = routeSets.filter { it.name.isNotBlank() }
        requirePrefs().edit()
            .putString(KEY_PREFIX_LOCAL_ROUTE_SETS + cleanId, SyncedRouteSetRef.listToJson(normalized))
            .apply()
    }

    @Synchronized
    fun clearSyncedBundleState(networkId: String) {
        val cleanId = networkId.trim()
        if (cleanId.isEmpty()) return
        requirePrefs().edit()
            .remove(KEY_PREFIX_SYNCED_REV + cleanId)
            .remove(KEY_PREFIX_SYNCED_PRESETS + cleanId)
            .remove(KEY_PREFIX_SYNCED_DOMAIN_ROUTES + cleanId)
            .remove(KEY_PREFIX_SYNCED_DEFAULT_ACTION + cleanId)
            .remove(KEY_PREFIX_SYNCED_ROUTE_SETS + cleanId)
            .remove(KEY_PREFIX_PENDING_APPROVAL + cleanId)
            .remove(KEY_PREFIX_PENDING_REV + cleanId)
            .remove(KEY_PREFIX_PENDING_SUMMARY + cleanId)
            .apply()
    }

    @Synchronized
    fun loadSyncedRev(networkId: String): Long {
        val cleanId = networkId.trim()
        if (cleanId.isEmpty()) return 0L
        return prefs?.getLong(KEY_PREFIX_SYNCED_REV + cleanId, 0L) ?: 0L
    }

    @Synchronized
    fun saveSyncedBundleState(
        networkId: String,
        rev: Long,
        presets: List<SyncedExitGroupPreset>,
        domainRoutes: List<DomainRouteRule>,
        pendingApproval: Boolean = false,
        pendingRev: Long = 0L,
        pendingSummaryJson: String = "",
        defaultAction: String = "",
        routeSets: List<SyncedRouteSetRef> = emptyList()
    ) {
        val cleanId = networkId.trim()
        if (cleanId.isEmpty()) return
        val editor = requirePrefs().edit()
            .putLong(KEY_PREFIX_SYNCED_REV + cleanId, rev.coerceAtLeast(0L))
            .putString(
                KEY_PREFIX_SYNCED_PRESETS + cleanId,
                SyncedExitGroupPreset.listToJson(presets)
            )
            .putString(
                KEY_PREFIX_SYNCED_DOMAIN_ROUTES + cleanId,
                DomainRouteRule.listToStorageJson(domainRoutes.map { it.copy(synced = true) })
            )
            .putString(KEY_PREFIX_SYNCED_DEFAULT_ACTION + cleanId, defaultAction.trim())
            .putString(
                KEY_PREFIX_SYNCED_ROUTE_SETS + cleanId,
                SyncedRouteSetRef.listToJson(routeSets)
            )
            .putBoolean(KEY_PREFIX_PENDING_APPROVAL + cleanId, pendingApproval)
            .putLong(KEY_PREFIX_PENDING_REV + cleanId, pendingRev.coerceAtLeast(0L))
        if (pendingSummaryJson.isNotBlank()) {
            editor.putString(KEY_PREFIX_PENDING_SUMMARY + cleanId, pendingSummaryJson)
        } else {
            editor.remove(KEY_PREFIX_PENDING_SUMMARY + cleanId)
        }
        editor.apply()
    }

    @Synchronized
    fun setPendingSyncApproval(
        networkId: String,
        pendingApproval: Boolean,
        pendingRev: Long,
        pendingSummaryJson: String
    ) {
        val cleanId = networkId.trim()
        if (cleanId.isEmpty()) return
        val editor = requirePrefs().edit()
            .putBoolean(KEY_PREFIX_PENDING_APPROVAL + cleanId, pendingApproval)
            .putLong(KEY_PREFIX_PENDING_REV + cleanId, pendingRev.coerceAtLeast(0L))
        if (pendingApproval && pendingSummaryJson.isNotBlank()) {
            editor.putString(KEY_PREFIX_PENDING_SUMMARY + cleanId, pendingSummaryJson)
        } else {
            editor.remove(KEY_PREFIX_PENDING_SUMMARY + cleanId)
        }
        editor.apply()
    }

    @Synchronized
    fun loadPendingSyncApproval(networkId: String): Pair<Boolean, Long> {
        val cleanId = networkId.trim()
        if (cleanId.isEmpty()) return false to 0L
        val storePrefs = prefs ?: return false to 0L
        return (storePrefs.getBoolean(KEY_PREFIX_PENDING_APPROVAL + cleanId, false)) to
            storePrefs.getLong(KEY_PREFIX_PENDING_REV + cleanId, 0L)
    }

    @Synchronized
    fun getDismissedPendingRev(networkId: String): Long {
        val cleanId = networkId.trim()
        if (cleanId.isEmpty()) return 0L
        return prefs?.getLong(KEY_PREFIX_DISMISSED_PENDING_REV + cleanId, 0L) ?: 0L
    }

    @Synchronized
    fun setDismissedPendingRev(networkId: String, rev: Long) {
        val cleanId = networkId.trim()
        if (cleanId.isEmpty()) return
        requirePrefs().edit()
            .putLong(KEY_PREFIX_DISMISSED_PENDING_REV + cleanId, rev.coerceAtLeast(0L))
            .apply()
    }

    @Synchronized
    fun loadSyncConfig(networkId: String): NetworkSyncConfig {
        val cleanId = networkId.trim()
        if (cleanId.isEmpty()) return NetworkSyncConfig()
        val raw = prefs?.getString(KEY_PREFIX_SYNC_CONFIG + cleanId, null) ?: return NetworkSyncConfig()
        return NetworkSyncConfig.fromJson(raw)
    }

    @Synchronized
    fun saveSyncConfig(networkId: String, cfg: NetworkSyncConfig) {
        val cleanId = networkId.trim()
        if (cleanId.isEmpty()) return
        requirePrefs().edit()
            .putString(KEY_PREFIX_SYNC_CONFIG + cleanId, cfg.toJson())
            .apply()
    }

    @Synchronized
    fun buildStoredSyncStatus(networkId: String): NetworkSyncRuntimeStatus {
        val cleanId = networkId.trim()
        val profile = loadNetworks().firstOrNull { it.id == cleanId }
        val cfg = loadSyncConfig(cleanId)
        val (pendingApproval, pendingRev) = loadPendingSyncApproval(cleanId)
        return NetworkSyncRuntimeStatus(
            networkId = cleanId,
            enabled = cfg.isConfigured(),
            currentRev = loadSyncedRev(cleanId),
            lastGoodRev = loadSyncedRev(cleanId),
            pendingApproval = pendingApproval,
            pendingRev = pendingRev,
            certNotAfterEpochSec = profile?.expiresAtEpochSec ?: 0L,
            syncedDefaultAction = loadSyncedDefaultAction(cleanId),
            syncedPresets = loadSyncedPresets(cleanId),
            syncedDomainRoutes = loadSyncedDomainRoutes(cleanId),
            syncedRouteSets = loadSyncedRouteSets(cleanId)
        )
    }

    fun buildAppExitRulesJson(
        packageManager: PackageManager,
        knownExits: Set<String>?,
        selfVpnIp: String = ""
    ): String? {
        return AppExitRuleEncoder.encodeJson(
            perAppExits = getPerAppExits(),
            knownExits = knownExits,
            selfVpnIp = selfVpnIp,
            resolveUid = { pkg ->
                runCatching {
                    @Suppress("DEPRECATION")
                    packageManager.getApplicationInfo(pkg, 0).uid
                }.getOrNull()
            }
        )
    }

    fun buildResolvedAppRoutes(
        packageManager: PackageManager,
        activeNetworkIds: Set<String> = emptySet(),
        effectiveDefaultNetworkId: String? = null
    ): List<ResolvedAppRoute> {
        val routes = loadAppNetworkRoutes()
        val defaultId = effectiveDefaultNetworkId?.trim()?.takeIf { it.isNotEmpty() }
            ?: getDefaultNetworkId().orEmpty()
        return MultiNetworkStorage.resolveAppRoutes(
            appRoutes = routes,
            defaultNetworkId = defaultId,
            activeNetworkIds = activeNetworkIds,
            resolveUid = { pkg ->
                runCatching {
                    @Suppress("DEPRECATION")
                    packageManager.getApplicationInfo(pkg, 0).uid
                }.getOrNull()
            }
        )
    }

    private fun syncLegacyQrToEditor(
        editor: SharedPreferences.Editor,
        networks: List<StoredNetworkProfile>,
        defaultNetworkId: String?
    ) {
        val primary = networks.firstOrNull { it.id == defaultNetworkId }
            ?: networks.firstOrNull { it.enabled }
            ?: networks.firstOrNull()
        if (primary != null && primary.qr.isNotBlank()) {
            editor.putString(KEY_QR, primary.qr)
        } else {
            editor.remove(KEY_QR)
        }
    }

    private fun syncLegacyPerAppExitsToEditor(
        editor: SharedPreferences.Editor,
        routes: Map<String, AppNetworkRoute>
    ) {
        val obj = JSONObject()
        for ((pkg, route) in routes.entries.sortedBy { it.key }) {
            val exits = route.exits
            if (exits.isEmpty()) continue
            val arr = JSONArray()
            exits.sorted().forEach { arr.put(it) }
            obj.put(pkg, arr)
        }
        editor.putString(KEY_PER_APP_EXITS, obj.toString())
    }

    companion object {
        private const val PREFS_FILE = "dabula_secure_prefs"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val MASTER_KEY_ALIAS = "_androidx_security_master_key_"

        private const val KEY_QR = "profile_qr"
        private const val KEY_PROFILE_SUMMARY_JSON = "profile_summary_json"
        private const val KEY_SPLIT_MODE = "split_mode"
        private const val KEY_SELECTED_PACKAGES = "selected_packages"
        private const val KEY_EXCLUDED_PACKAGES = "split_excluded_packages"
        private const val KEY_INCLUDED_PACKAGES = "split_included_packages"
        private const val KEY_PER_APP_EXITS = "per_app_exits"
        private const val KEY_SHOW_SYSTEM_APPS = "show_system_apps"
        private const val KEY_NETWORKS_JSON = "networks_json"
        private const val KEY_DEFAULT_NETWORK_ID = "default_network_id"
        private const val KEY_APP_NETWORK_ROUTES = "app_network_routes_json"
        private const val KEY_MESH_DNS_ENABLED = "mesh_dns_enabled"
        private const val KEY_SYNC_CONFIRM_MANUALLY = "sync_confirm_manually"
        private const val KEY_PREFIX_LOCAL_DOMAIN_ROUTES = "local_domain_routes_"
        private const val KEY_PREFIX_SYNCED_DOMAIN_ROUTES = "synced_domain_routes_"
        private const val KEY_PREFIX_SYNCED_PRESETS = "synced_presets_"
        private const val KEY_PREFIX_SYNCED_DEFAULT_ACTION = "synced_default_action_"
        private const val KEY_PREFIX_SYNCED_ROUTE_SETS = "synced_route_sets_"
        private const val KEY_PREFIX_LOCAL_DEFAULT_ACTION = "local_default_action_"
        private const val KEY_PREFIX_LOCAL_ROUTE_SETS = "local_route_sets_"
        private const val KEY_PREFIX_SYNCED_REV = "synced_rev_"
        private const val KEY_PREFIX_PENDING_APPROVAL = "pending_sync_approval_"
        private const val KEY_PREFIX_PENDING_REV = "pending_sync_rev_"
        private const val KEY_PREFIX_PENDING_SUMMARY = "pending_sync_summary_"
        private const val KEY_PREFIX_DISMISSED_PENDING_REV = "dismissed_pending_rev_"
        private const val KEY_PREFIX_SYNC_CONFIG = "sync_config_"

        @Volatile
        private var instance: ProfileStore? = null

        fun getInstance(context: Context): ProfileStore {
            instance?.let { return it }
            return synchronized(this) {
                instance?.let { return@synchronized it }
                val (opened, error) = openEncryptedPrefsWithRecovery(context.applicationContext)
                val created = ProfileStore(opened, error)
                if (created.prefs != null) {
                    instance = created
                }
                created
            }
        }

        internal fun isUnrecoverableKeystoreCorruption(error: Throwable): Boolean {
            val visited = hashSetOf<Throwable>()
            var current: Throwable? = error
            while (current != null && visited.add(current)) {
                if (current is AEADBadTagException ||
                    current is InvalidKeyException ||
                    current is GeneralSecurityException
                ) {
                    return true
                }
                current = current.cause
            }
            return false
        }

        private fun openEncryptedPrefsWithRecovery(
            context: Context
        ): Pair<SharedPreferences?, String?> {
            return try {
                Pair(createEncryptedPrefs(context), null)
            } catch (err: Exception) {
                if (!isUnrecoverableKeystoreCorruption(err)) {
                    return Pair(
                        null,
                        "Encrypted profile storage unavailable: ${err.message ?: err.javaClass.simpleName}"
                    )
                }
                runCatching {
                    context.deleteSharedPreferences(PREFS_FILE)
                    val ks = KeyStore.getInstance(ANDROID_KEYSTORE)
                    ks.load(null)
                    if (ks.containsAlias(MASTER_KEY_ALIAS)) {
                        ks.deleteEntry(MASTER_KEY_ALIAS)
                    }
                }
                try {
                    Pair(createEncryptedPrefs(context), null)
                } catch (retryErr: Exception) {
                    Pair(
                        null,
                        "Encrypted profile storage unavailable after reset: ${retryErr.message ?: retryErr.javaClass.simpleName}"
                    )
                }
            }
        }

        private fun createEncryptedPrefs(context: Context): SharedPreferences {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            return EncryptedSharedPreferences.create(
                context,
                PREFS_FILE,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        }
    }
}
