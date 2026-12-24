package org.dabula.vpn.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HttpsURLConnection

data class SemVer(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val preRelease: String? = null
) : Comparable<SemVer> {

    override fun compareTo(other: SemVer): Int {
        if (major != other.major) return major.compareTo(other.major)
        if (minor != other.minor) return minor.compareTo(other.minor)
        if (patch != other.patch) return patch.compareTo(other.patch)
        return comparePreRelease(preRelease, other.preRelease)
    }

    companion object {
        private val NUMERIC_REGEX = Regex("^[0-9]+$")

        fun parse(tag: String): SemVer? {
            var clean = tag.trim()
            if (clean.isEmpty()) return null
            if (clean.startsWith('v') || clean.startsWith('V')) {
                clean = clean.substring(1).trim()
            }
            if (clean.isEmpty()) return null

            val plusIdx = clean.indexOf('+')
            if (plusIdx >= 0) {
                clean = clean.substring(0, plusIdx)
            }
            if (clean.isEmpty()) return null

            val dashIdx = clean.indexOf('-')
            val corePart = if (dashIdx >= 0) clean.substring(0, dashIdx) else clean
            val prePart = if (dashIdx >= 0) {
                clean.substring(dashIdx + 1).trim().takeIf { it.isNotEmpty() } ?: return null
            } else {
                null
            }

            val segments = corePart.split('.')
            if (segments.size !in 2..3) return null
            if (segments.any { !NUMERIC_REGEX.matches(it) }) return null

            val major = segments[0].toIntOrNull() ?: return null
            val minor = segments[1].toIntOrNull() ?: return null
            val patch = if (segments.size == 3) {
                segments[2].toIntOrNull() ?: return null
            } else {
                0
            }
            return SemVer(major = major, minor = minor, patch = patch, preRelease = prePart)
        }

        private fun comparePreRelease(a: String?, b: String?): Int {
            if (a == null && b == null) return 0
            if (a == null) return 1
            if (b == null) return -1

            val aParts = a.split('.')
            val bParts = b.split('.')
            val count = minOf(aParts.size, bParts.size)
            for (i in 0 until count) {
                val ap = aParts[i]
                val bp = bParts[i]
                if (ap == bp) continue
                val aNum = ap.toLongOrNull()
                val bNum = bp.toLongOrNull()
                return when {
                    aNum != null && bNum != null -> aNum.compareTo(bNum)
                    aNum != null -> -1
                    bNum != null -> 1
                    else -> ap.compareTo(bp)
                }
            }
            return aParts.size.compareTo(bParts.size)
        }
    }
}

data class ReleaseInfo(
    val tagName: String,
    val htmlUrl: String,
    val releaseNotes: String,
    val apkAssetName: String,
    val apkDownloadUrl: String,
    val apkSizeBytes: Long,
    val sha256SumsUrl: String?,
    val inlineSha256: String?
)

sealed interface UpdateCheckResult {
    data class UpToDate(
        val currentVersion: String,
        val latestVersion: String? = null
    ) : UpdateCheckResult

    data class UpdateAvailable(val release: ReleaseInfo) : UpdateCheckResult

    data class Error(val message: String) : UpdateCheckResult
}

enum class DownloadFailReason {
    NETWORK,
    INSECURE_URL,
    MISSING_CHECKSUM,
    CHECKSUM_MISMATCH,
    SIGNING_MISMATCH,
    DOWNGRADE_BLOCKED,
    IO_ERROR
}

sealed interface DownloadVerifyResult {
    data class Verified(val apkFile: File, val release: ReleaseInfo) : DownloadVerifyResult

    data class Failed(
        val reason: DownloadFailReason,
        val detail: String = ""
    ) : DownloadVerifyResult
}

internal class LocalStorageException(message: String, cause: Throwable? = null) :
    IOException(message, cause)

object UpdateChecker {
    const val DEFAULT_RELEASE_API_URL =
        "https://api.github.com/repos/nikgrebnev/dabula-android/releases/latest"
    const val CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L

    private const val PREFS_NAME = "dabula_update_prefs"
    private const val KEY_LAST_CHECK_MS = "last_update_check_ms"
    private const val KEY_CACHED_AVAILABLE_VERSION = "cached_available_version"

    private const val UPDATES_SUBDIR = "updates"
    private const val STAGING_SUBDIR = "updates-staging"
    private const val UPDATE_APK_FILENAME = "dabula-update.apk"

    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 15_000
    private const val DOWNLOAD_READ_TIMEOUT_MS = 30_000
    private const val MAX_REDIRECTS = 5
    private const val MAX_API_BYTES = 512 * 1024
    private const val MAX_CHECKSUM_BYTES = 64 * 1024
    private const val MAX_APK_BYTES = 256L * 1024L * 1024L

    private val SHA256_HEX_REGEX = Regex("^[0-9a-fA-F]{64}$")
    private val SHA256SUM_LINE_REGEX = Regex("""^([0-9a-fA-F]{64})\s+\*?(.+)$""")
    private val BSD_SHA256_LINE_REGEX = Regex("""^SHA256\s*\((.+?)\)\s*=\s*([0-9a-fA-F]{64})$""")
    private val INLINE_BODY_SHA256_REGEX = Regex("""(?i)\bsha256\s*:\s*([0-9a-fA-F]{64})\b""")

    private val backgroundCheckInFlight = AtomicBoolean(false)

    private data class AssetCandidate(
        val name: String,
        val url: String,
        val sizeBytes: Long
    )

    fun isNewerVersion(current: String, candidate: String): Boolean {
        val cur = SemVer.parse(current) ?: return false
        val cand = SemVer.parse(candidate) ?: return false
        return cand > cur
    }

    fun isHttpsUrl(url: String?): Boolean {
        return validateHttpsUrl(url) != null
    }

    internal fun validateHttpsUrl(url: String?): URL? {
        val clean = url?.trim().orEmpty()
        if (clean.isEmpty()) return null
        val parsed = runCatching { URL(clean) }.getOrNull() ?: return null
        if (!parsed.protocol.equals("https", ignoreCase = true)) return null
        if (parsed.host.isNullOrBlank()) return null
        return parsed
    }

    internal fun resolveRedirectUrl(baseUrl: URL, location: String?): String {
        val cleanLoc = location?.trim().orEmpty()
        if (cleanLoc.isEmpty()) {
            throw IOException("Redirect without Location header")
        }
        val resolved = URL(baseUrl, cleanLoc)
        if (!resolved.protocol.equals("https", ignoreCase = true) || resolved.host.isNullOrBlank()) {
            throw SecurityException("Redirect to non-HTTPS URL blocked")
        }
        return resolved.toString()
    }

    fun parseLatestReleaseJson(json: String): ReleaseInfo? {
        val trimmed = json.trim()
        if (trimmed.isEmpty()) return null
        val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: return null
        if (obj.optBoolean("draft", false) || obj.optBoolean("prerelease", false)) {
            return null
        }

        val tagName = obj.optString("tag_name", "").trim()
        if (tagName.isEmpty() || SemVer.parse(tagName) == null) return null

        val htmlUrl = obj.optString("html_url", "").trim()
            .takeIf { isHttpsUrl(it) }
            .orEmpty()
        val body = obj.optString("body", "")

        val assetsArray = obj.optJSONArray("assets") ?: return null
        val allAssets = buildList(assetsArray.length()) {
            for (i in 0 until assetsArray.length()) {
                val item = assetsArray.optJSONObject(i) ?: continue
                val name = item.optString("name", "").trim()
                val url = item.optString("browser_download_url", "").trim()
                val size = item.optLong("size", -1L)
                if (name.isNotEmpty() && isHttpsUrl(url)) {
                    add(AssetCandidate(name = name, url = url, sizeBytes = size))
                }
            }
        }

        val apkAssets = allAssets.filter { it.name.endsWith(".apk", ignoreCase = true) }
        val chosenApk = pickPreferredApkAsset(apkAssets) ?: return null

        val sha256Asset = pickChecksumAsset(allAssets, chosenApk.name)
        val inlineSha256 = extractSha256FromBody(body, chosenApk.name)

        return ReleaseInfo(
            tagName = tagName,
            htmlUrl = htmlUrl,
            releaseNotes = body.trim(),
            apkAssetName = chosenApk.name,
            apkDownloadUrl = chosenApk.url,
            apkSizeBytes = chosenApk.sizeBytes,
            sha256SumsUrl = sha256Asset?.url,
            inlineSha256 = inlineSha256
        )
    }

    fun parseSha256Sums(content: String, targetFilename: String): String? {
        val target = targetFilename.trim().removePrefix("./")
        val targetBase = target.substringAfterLast('/')
        if (target.isEmpty()) return null

        val bareHashes = mutableListOf<String>()
        var nonCommentLineCount = 0

        for (rawLine in content.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith('#')) continue
            nonCommentLineCount++

            SHA256SUM_LINE_REGEX.matchEntire(line)?.let { match ->
                val hash = match.groupValues[1].lowercase()
                val candidatePath = match.groupValues[2].trim().removePrefix("./")
                val candidateBase = candidatePath.substringAfterLast('/')
                if (candidatePath.equals(target, ignoreCase = true) ||
                    candidateBase.equals(targetBase, ignoreCase = true)
                ) {
                    return hash
                }
                return@let
            }

            BSD_SHA256_LINE_REGEX.matchEntire(line)?.let { match ->
                val candidatePath = match.groupValues[1].trim().removePrefix("./")
                val candidateBase = candidatePath.substringAfterLast('/')
                val hash = match.groupValues[2].lowercase()
                if (candidatePath.equals(target, ignoreCase = true) ||
                    candidateBase.equals(targetBase, ignoreCase = true)
                ) {
                    return hash
                }
                return@let
            }

            if (SHA256_HEX_REGEX.matches(line)) {
                bareHashes.add(line.lowercase())
            }
        }

        if (nonCommentLineCount == 1 && bareHashes.size == 1) {
            return bareHashes.first()
        }
        return null
    }

    fun extractSha256FromBody(body: String, targetFilename: String): String? {
        if (body.isBlank()) return null
        parseSha256Sums(body, targetFilename)?.let { return it }
        val inlineMatch = INLINE_BODY_SHA256_REGEX.find(body)
        return inlineMatch?.groupValues?.get(1)?.lowercase()
    }

    fun verifyFileSha256(file: File, expectedHex: String): Boolean {
        val cleanExpected = expectedHex.trim().lowercase()
        if (!SHA256_HEX_REGEX.matches(cleanExpected)) return false
        if (!file.isFile) return false

        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(8192)
        FileInputStream(file).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        val actualHex = toHexLower(digest.digest())
        return MessageDigest.isEqual(
            actualHex.toByteArray(StandardCharsets.US_ASCII),
            cleanExpected.toByteArray(StandardCharsets.US_ASCII)
        )
    }

    fun verifyApkSigningCerts(
        installedDigests: Set<String>,
        candidateDigests: Set<String>
    ): Boolean {
        if (installedDigests.isEmpty() || candidateDigests.isEmpty()) {
            return false
        }
        val normInstalled = installedDigests.map { it.trim().lowercase() }
        val normCandidate = candidateDigests.map { it.trim().lowercase() }
        if (normInstalled.any { it.isEmpty() } || normCandidate.any { it.isEmpty() }) {
            return false
        }
        return normInstalled.toSet() == normCandidate.toSet()
    }

    fun resolveInstalledVersion(context: Context): String {
        return runCatching {
            val info = getPackageInfoCompat(context.packageManager, context.packageName, 0)
            info.versionName.orEmpty().trim()
        }.getOrDefault("").ifEmpty { "0.0.0" }
    }

    fun shouldRunBackgroundCheck(
        context: Context,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastMs = prefs.getLong(KEY_LAST_CHECK_MS, 0L)
        return lastMs <= 0L || (nowMs - lastMs) >= CHECK_INTERVAL_MS
    }

    fun getCachedAvailableVersion(context: Context, currentVersion: String): String? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val cached = prefs.getString(KEY_CACHED_AVAILABLE_VERSION, null)?.trim().orEmpty()
        if (cached.isEmpty()) return null
        return if (isNewerVersion(currentVersion, cached)) {
            cached
        } else {
            prefs.edit().remove(KEY_CACHED_AVAILABLE_VERSION).apply()
            null
        }
    }

    fun purgeStaleUpdateApks(context: Context, currentVersion: String) {
        cleanupDir(File(context.cacheDir, STAGING_SUBDIR))
        val updatesDir = File(context.cacheDir, UPDATES_SUBDIR)
        if (!updatesDir.exists()) return

        val cachedVersion = getCachedAvailableVersion(context, currentVersion)
        if (cachedVersion == null) {
            cleanupDir(updatesDir)
            return
        }
        val installedInfo = runCatching {
            getPackageInfoCompat(context.packageManager, context.packageName, 0)
        }.getOrNull()
        val installedCode = installedInfo?.let { PackageInfoCompat.getLongVersionCode(it) }
        updatesDir.listFiles()?.forEach { file ->
            if (!file.isFile) return@forEach
            val archiveInfo = runCatching {
                getPackageArchiveInfoCompat(context.packageManager, file, 0)
            }.getOrNull()
            val isStale = archiveInfo == null ||
                archiveInfo.packageName != context.packageName ||
                (installedCode != null && PackageInfoCompat.getLongVersionCode(archiveInfo) <= installedCode)
            if (isStale) {
                file.delete()
            }
        }
    }

    suspend fun checkForUpdateIfDue(
        context: Context,
        currentVersion: String,
        releaseApiUrl: String = DEFAULT_RELEASE_API_URL,
        nowMs: Long = System.currentTimeMillis()
    ): UpdateCheckResult? {
        if (!shouldRunBackgroundCheck(context, nowMs)) {
            return null
        }
        if (!backgroundCheckInFlight.compareAndSet(false, true)) {
            return null
        }
        return try {
            val result = checkForUpdate(currentVersion, releaseApiUrl)
            recordCheckOutcome(context, result, nowMs)
            result
        } finally {
            backgroundCheckInFlight.set(false)
        }
    }

    suspend fun checkForUpdateAndRecord(
        context: Context,
        currentVersion: String,
        releaseApiUrl: String = DEFAULT_RELEASE_API_URL,
        nowMs: Long = System.currentTimeMillis()
    ): UpdateCheckResult {
        val result = checkForUpdate(currentVersion, releaseApiUrl)
        recordCheckOutcome(context, result, nowMs)
        return result
    }

    suspend fun checkForUpdate(
        currentVersion: String,
        releaseApiUrl: String = DEFAULT_RELEASE_API_URL
    ): UpdateCheckResult {
        if (!isHttpsUrl(releaseApiUrl)) {
            return UpdateCheckResult.Error("Insecure release API URL")
        }
        return try {
            val json = fetchTextHttps(
                urlString = releaseApiUrl,
                currentVersion = currentVersion,
                acceptHeader = "application/vnd.github+json",
                maxBytes = MAX_API_BYTES
            )
            val release = parseLatestReleaseJson(json)
                ?: return UpdateCheckResult.Error("No valid APK release found")
            if (isNewerVersion(currentVersion, release.tagName)) {
                UpdateCheckResult.UpdateAvailable(release)
            } else {
                UpdateCheckResult.UpToDate(
                    currentVersion = currentVersion,
                    latestVersion = release.tagName
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Exception) {
            UpdateCheckResult.Error(err.message ?: err.javaClass.simpleName)
        }
    }

    internal suspend fun resolveExpectedSha256(
        release: ReleaseInfo,
        fetchChecksumText: suspend (String) -> String
    ): String? {
        val sumsUrl = release.sha256SumsUrl
        if (sumsUrl != null) {
            if (!isHttpsUrl(sumsUrl)) {
                throw SecurityException("Non-HTTPS checksum URL blocked")
            }
            val content = fetchChecksumText(sumsUrl)
            return parseSha256Sums(content, release.apkAssetName)
        }
        return release.inlineSha256
    }

    suspend fun downloadAndVerifyApk(
        context: Context,
        release: ReleaseInfo,
        onProgress: (Int) -> Unit
    ): DownloadVerifyResult {
        if (!isHttpsUrl(release.apkDownloadUrl)) {
            return DownloadVerifyResult.Failed(DownloadFailReason.INSECURE_URL)
        }
        val sumsUrl = release.sha256SumsUrl
        if (sumsUrl != null && !isHttpsUrl(sumsUrl)) {
            return DownloadVerifyResult.Failed(DownloadFailReason.INSECURE_URL)
        }

        val stagingDir = File(context.cacheDir, STAGING_SUBDIR)
        val updatesDir = File(context.cacheDir, UPDATES_SUBDIR)
        val stagingFile = File(stagingDir, "dabula-${UUID.randomUUID()}.apk.part")
        val currentVersion = resolveInstalledVersion(context)

        return try {
            val expectedSha256 = resolveExpectedSha256(release) { url ->
                fetchTextHttps(
                    urlString = url,
                    currentVersion = currentVersion,
                    acceptHeader = "text/plain",
                    maxBytes = MAX_CHECKSUM_BYTES
                )
            } ?: return DownloadVerifyResult.Failed(DownloadFailReason.MISSING_CHECKSUM)

            if (!stagingDir.exists() && !stagingDir.mkdirs()) {
                return DownloadVerifyResult.Failed(
                    DownloadFailReason.IO_ERROR,
                    "Unable to create staging cache directory"
                )
            }
            cleanupDir(stagingDir)

            downloadFileHttps(
                urlString = release.apkDownloadUrl,
                destination = stagingFile,
                currentVersion = currentVersion,
                expectedSizeHint = release.apkSizeBytes,
                onProgress = onProgress
            )

            if (!verifyFileSha256(stagingFile, expectedSha256)) {
                return DownloadVerifyResult.Failed(DownloadFailReason.CHECKSUM_MISMATCH)
            }

            val installedInfo = getPackageInfoWithSignatures(
                context.packageManager,
                context.packageName
            ) ?: return DownloadVerifyResult.Failed(
                DownloadFailReason.SIGNING_MISMATCH,
                "Unable to read installed package signature"
            )
            val archiveInfo = getPackageArchiveInfoWithSignatures(
                context.packageManager,
                stagingFile
            )
            if (archiveInfo == null || archiveInfo.packageName != context.packageName) {
                return DownloadVerifyResult.Failed(
                    DownloadFailReason.SIGNING_MISMATCH,
                    "Package mismatch"
                )
            }

            val installedCode = PackageInfoCompat.getLongVersionCode(installedInfo)
            val candidateCode = PackageInfoCompat.getLongVersionCode(archiveInfo)
            if (candidateCode <= installedCode) {
                return DownloadVerifyResult.Failed(
                    DownloadFailReason.DOWNGRADE_BLOCKED,
                    "Candidate versionCode ($candidateCode) <= installed ($installedCode)"
                )
            }

            val installedDigests = extractSigningCertDigests(installedInfo)
            val candidateDigests = extractSigningCertDigests(archiveInfo)
            if (!verifyApkSigningCerts(installedDigests, candidateDigests)) {
                return DownloadVerifyResult.Failed(DownloadFailReason.SIGNING_MISMATCH)
            }

            val targetApk = promoteVerifiedApk(stagingFile, updatesDir)
            DownloadVerifyResult.Verified(apkFile = targetApk, release = release)
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: SecurityException) {
            DownloadVerifyResult.Failed(DownloadFailReason.INSECURE_URL, err.message.orEmpty())
        } catch (err: LocalStorageException) {
            DownloadVerifyResult.Failed(DownloadFailReason.IO_ERROR, err.message.orEmpty())
        } catch (err: Exception) {
            DownloadVerifyResult.Failed(
                DownloadFailReason.NETWORK,
                err.message ?: err.javaClass.simpleName
            )
        } finally {
            stagingFile.delete()
        }
    }

    fun canInstallPackages(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun buildManageUnknownSourcesIntent(context: Context): Intent {
        return Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")
        )
    }

    fun buildInstallIntent(context: Context, apkFile: File): Intent {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun promoteVerifiedApk(stagingFile: File, updatesDir: File): File {
        if (!updatesDir.exists() && !updatesDir.mkdirs()) {
            throw LocalStorageException("Unable to create updates cache directory")
        }
        cleanupDir(updatesDir)
        val targetApk = File(updatesDir, UPDATE_APK_FILENAME)
        if (stagingFile.renameTo(targetApk)) {
            return targetApk
        }
        try {
            stagingFile.inputStream().use { input ->
                FileOutputStream(targetApk).use { output ->
                    input.copyTo(output)
                    output.fd.sync()
                }
            }
            return targetApk
        } catch (err: IOException) {
            targetApk.delete()
            throw LocalStorageException("Failed to write verified APK", err)
        }
    }

    private fun recordCheckOutcome(
        context: Context,
        result: UpdateCheckResult,
        nowMs: Long
    ) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val editor = prefs.edit()
        when (result) {
            is UpdateCheckResult.UpdateAvailable -> {
                editor.putLong(KEY_LAST_CHECK_MS, nowMs)
                editor.putString(KEY_CACHED_AVAILABLE_VERSION, result.release.tagName)
                editor.apply()
            }
            is UpdateCheckResult.UpToDate -> {
                editor.putLong(KEY_LAST_CHECK_MS, nowMs)
                editor.remove(KEY_CACHED_AVAILABLE_VERSION)
                editor.apply()
                cleanupDir(File(context.cacheDir, STAGING_SUBDIR))
                cleanupDir(File(context.cacheDir, UPDATES_SUBDIR))
            }
            is UpdateCheckResult.Error -> {
                // Keep previous cached badge if any; avoid throttling on transient offline errors.
            }
        }
    }

    private fun cleanupDir(dir: File) {
        if (!dir.exists()) return
        dir.listFiles()?.forEach { file ->
            if (file.isFile) {
                file.delete()
            }
        }
    }

    private fun pickPreferredApkAsset(apkAssets: List<AssetCandidate>): AssetCandidate? {
        if (apkAssets.isEmpty()) return null
        return apkAssets.firstOrNull {
            it.name.startsWith("dabula", ignoreCase = true) &&
                it.name.contains("arm64", ignoreCase = true)
        }
            ?: apkAssets.firstOrNull { it.name.startsWith("dabula", ignoreCase = true) }
            ?: apkAssets.firstOrNull { it.name.contains("arm64", ignoreCase = true) }
            ?: apkAssets.first()
    }

    private fun pickChecksumAsset(
        assets: List<AssetCandidate>,
        apkName: String
    ): AssetCandidate? {
        return assets.firstOrNull { it.name.equals("$apkName.sha256", ignoreCase = true) }
            ?: assets.firstOrNull { it.name.equals("$apkName.sha256sum", ignoreCase = true) }
            ?: assets.firstOrNull { it.name.equals("SHA256SUMS", ignoreCase = true) }
            ?: assets.firstOrNull { it.name.equals("SHA256SUMS.txt", ignoreCase = true) }
            ?: assets.firstOrNull {
                it.name.endsWith(".sha256", ignoreCase = true) ||
                    it.name.endsWith(".sha256sum", ignoreCase = true)
            }
    }

    private suspend fun fetchTextHttps(
        urlString: String,
        currentVersion: String,
        acceptHeader: String,
        maxBytes: Int
    ): String {
        val conn = openSecureConnection(urlString, currentVersion, acceptHeader, READ_TIMEOUT_MS)
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion {
            conn.disconnect()
        }
        try {
            currentCoroutineContext().ensureActive()
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException("HTTP $code")
            }
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            var total = 0
            conn.inputStream.use { input ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > maxBytes) {
                        throw IOException("Response exceeds size limit")
                    }
                    out.write(buf, 0, read)
                }
            }
            return out.toString(StandardCharsets.UTF_8.name())
        } finally {
            cancelHandle?.dispose()
            conn.disconnect()
        }
    }

    private suspend fun downloadFileHttps(
        urlString: String,
        destination: File,
        currentVersion: String,
        expectedSizeHint: Long,
        onProgress: (Int) -> Unit
    ) {
        val conn = openSecureConnection(
            urlString = urlString,
            currentVersion = currentVersion,
            acceptHeader = "application/octet-stream",
            readTimeoutMs = DOWNLOAD_READ_TIMEOUT_MS
        )
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion {
            conn.disconnect()
        }
        try {
            currentCoroutineContext().ensureActive()
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException("HTTP $code")
            }
            val contentLength = conn.contentLengthLong.takeIf { it > 0L }
                ?: expectedSizeHint.takeIf { it > 0L }
                ?: -1L
            if (contentLength > MAX_APK_BYTES) {
                throw IOException("APK exceeds maximum allowed size")
            }

            val buf = ByteArray(16384)
            var total = 0L
            var lastReportedPct = -1
            val output = try {
                FileOutputStream(destination)
            } catch (err: IOException) {
                throw LocalStorageException("Failed to open staging file", err)
            }
            output.use { out ->
                conn.inputStream.use { input ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buf)
                        if (read <= 0) break
                        total += read
                        if (total > MAX_APK_BYTES) {
                            throw IOException("APK exceeds maximum allowed size")
                        }
                        try {
                            out.write(buf, 0, read)
                        } catch (err: IOException) {
                            throw LocalStorageException("Failed writing staging file", err)
                        }
                        if (contentLength > 0L) {
                            val pct = ((total * 100L) / contentLength).toInt().coerceIn(0, 100)
                            if (pct != lastReportedPct) {
                                lastReportedPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                    try {
                        out.flush()
                        out.fd.sync()
                    } catch (err: IOException) {
                        throw LocalStorageException("Failed syncing staging file", err)
                    }
                }
            }
            onProgress(100)
        } finally {
            cancelHandle?.dispose()
            conn.disconnect()
        }
    }

    private suspend fun openSecureConnection(
        urlString: String,
        currentVersion: String,
        acceptHeader: String,
        readTimeoutMs: Int
    ): HttpsURLConnection {
        var currentUrl = urlString
        for (hop in 0..MAX_REDIRECTS) {
            currentCoroutineContext().ensureActive()
            val url = validateHttpsUrl(currentUrl)
                ?: throw SecurityException("Non-HTTPS URL blocked")
            val rawConn = url.openConnection()
            if (rawConn !is HttpsURLConnection) {
                (rawConn as? HttpURLConnection)?.disconnect()
                throw SecurityException("Expected HttpsURLConnection")
            }
            rawConn.instanceFollowRedirects = false
            rawConn.connectTimeout = CONNECT_TIMEOUT_MS
            rawConn.readTimeout = readTimeoutMs
            rawConn.requestMethod = "GET"
            rawConn.setRequestProperty("Accept", acceptHeader)
            rawConn.setRequestProperty("User-Agent", "DabulaVPN-Android/$currentVersion")

            val code = try {
                rawConn.responseCode
            } catch (t: Throwable) {
                rawConn.disconnect()
                throw t
            }
            if (code in 300..399) {
                val location = rawConn.getHeaderField("Location")
                rawConn.disconnect()
                currentUrl = resolveRedirectUrl(url, location)
                continue
            }
            return rawConn
        }
        throw IOException("Too many redirects")
    }

    private fun getPackageInfoWithSignatures(pm: PackageManager, packageName: String): PackageInfo? {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }
        return runCatching { getPackageInfoCompat(pm, packageName, flags) }.getOrNull()
    }

    private fun getPackageInfoCompat(
        pm: PackageManager,
        packageName: String,
        flags: Int
    ): PackageInfo {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(packageName, flags)
        }
    }

    private fun getPackageArchiveInfoWithSignatures(
        pm: PackageManager,
        apkFile: File
    ): PackageInfo? {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }
        return getPackageArchiveInfoCompat(pm, apkFile, flags)
    }

    private fun getPackageArchiveInfoCompat(
        pm: PackageManager,
        apkFile: File,
        flags: Int
    ): PackageInfo? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(
                apkFile.absolutePath,
                PackageManager.PackageInfoFlags.of(flags.toLong())
            )
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(apkFile.absolutePath, flags)
        }
    }

    internal fun extractSigningCertDigests(info: PackageInfo): Set<String> {
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo ?: return emptySet()
            if (signingInfo.hasMultipleSigners()) {
                signingInfo.apkContentsSigners
            } else {
                signingInfo.signingCertificateHistory?.lastOrNull()?.let { arrayOf(it) }
                    ?: signingInfo.apkContentsSigners
            }
        } else {
            @Suppress("DEPRECATION")
            info.signatures
        }
        if (signatures == null || signatures.isEmpty()) return emptySet()

        val result = linkedSetOf<String>()
        for (sig in signatures) {
            val bytes = sig?.toByteArray() ?: return emptySet()
            if (bytes.isEmpty()) return emptySet()
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            result.add(toHexLower(digest))
        }
        return result
    }

    private fun toHexLower(bytes: ByteArray): String {
        val hex = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            hex.append("0123456789abcdef"[v ushr 4])
            hex.append("0123456789abcdef"[v and 0x0F])
        }
        return hex.toString()
    }
}
