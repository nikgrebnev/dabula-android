package org.dabula.vpn.data

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.dabula.vpn.model.ProfileSummary
import org.dabula.vpn.model.SplitMode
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

class ProfileStore private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val prefs: SharedPreferences?
    val storageError: String?

    init {
        val (opened, error) = openEncryptedPrefsWithRecovery(appContext)
        prefs = opened
        storageError = error
    }

    private fun requirePrefs(): SharedPreferences {
        return prefs ?: throw IllegalStateException(
            storageError ?: "Encrypted profile storage unavailable"
        )
    }

    @Synchronized
    fun saveProfile(qr: String, summaryJson: String) {
        requirePrefs().edit()
            .putString(KEY_QR, qr.trim())
            .putString(KEY_PROFILE_SUMMARY_JSON, summaryJson)
            .apply()
    }

    fun getQr(): String? {
        return prefs?.getString(KEY_QR, null)?.takeIf { it.isNotBlank() }
    }

    fun getProfileSummary(): ProfileSummary? {
        val raw = prefs?.getString(KEY_PROFILE_SUMMARY_JSON, null) ?: return null
        return runCatching { ProfileSummary.fromJson(raw) }.getOrNull()
    }

    fun hasProfile(): Boolean = getQr() != null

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
        requirePrefs().edit().putStringSet(KEY_SELECTED_PACKAGES, packages.toSet()).apply()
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

    fun getPerAppExits(): Map<String, Set<String>> {
        val raw = prefs?.getString(KEY_PER_APP_EXITS, null) ?: return emptyMap()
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
    fun setAppExits(packageName: String, exits: Set<String>) {
        val storePrefs = requirePrefs()
        val current = getPerAppExits().toMutableMap()
        val cleaned = exits.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        if (cleaned.isEmpty()) {
            current.remove(packageName)
        } else {
            current[packageName] = cleaned
        }
        val obj = JSONObject()
        for ((pkg, set) in current) {
            val arr = JSONArray()
            set.sorted().forEach { arr.put(it) }
            obj.put(pkg, arr)
        }
        storePrefs.edit().putString(KEY_PER_APP_EXITS, obj.toString()).apply()
    }

    fun getShowSystemApps(): Boolean {
        return prefs?.getBoolean(KEY_SHOW_SYSTEM_APPS, false) ?: false
    }

    fun setShowSystemApps(show: Boolean) {
        requirePrefs().edit().putBoolean(KEY_SHOW_SYSTEM_APPS, show).apply()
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

    companion object {
        private const val PREFS_FILE = "dabula_secure_prefs"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val MASTER_KEY_ALIAS = "_androidx_security_master_key_"

        private const val KEY_QR = "profile_qr"
        private const val KEY_PROFILE_SUMMARY_JSON = "profile_summary_json"
        private const val KEY_SPLIT_MODE = "split_mode"
        private const val KEY_SELECTED_PACKAGES = "selected_packages"
        private const val KEY_PER_APP_EXITS = "per_app_exits"
        private const val KEY_SHOW_SYSTEM_APPS = "show_system_apps"

        @Volatile
        private var instance: ProfileStore? = null

        fun getInstance(context: Context): ProfileStore {
            instance?.let { return it }
            return synchronized(this) {
                instance?.let { return@synchronized it }
                val created = ProfileStore(context.applicationContext)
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
