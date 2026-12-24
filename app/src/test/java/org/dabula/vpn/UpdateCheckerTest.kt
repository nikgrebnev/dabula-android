package org.dabula.vpn

import kotlinx.coroutines.runBlocking
import org.dabula.vpn.update.ReleaseInfo
import org.dabula.vpn.update.SemVer
import org.dabula.vpn.update.UpdateChecker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

class UpdateCheckerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun semVerParsesAndComparesCorrectly() {
        assertEquals(SemVer(0, 3, 0), SemVer.parse("v0.3.0"))
        assertEquals(SemVer(0, 2, 1), SemVer.parse("0.2.1"))
        assertEquals(SemVer(1, 2, 0), SemVer.parse("V1.2"))
        assertEquals(SemVer(1, 0, 0, "rc.1"), SemVer.parse("v1.0.0-rc.1+build42"))

        assertNull(SemVer.parse(""))
        assertNull(SemVer.parse("v"))
        assertNull(SemVer.parse("1"))
        assertNull(SemVer.parse("1.2.3.4"))
        assertNull(SemVer.parse("v0.3.0-"))
        assertNull(SemVer.parse("abc"))

        assertTrue(UpdateChecker.isNewerVersion("0.2.1", "v0.3.0"))
        assertTrue(UpdateChecker.isNewerVersion("v0.2.1", "0.2.2"))
        assertTrue(UpdateChecker.isNewerVersion("0.3.0-rc.1", "v0.3.0"))
        assertTrue(UpdateChecker.isNewerVersion("0.3.0-rc.1", "v0.3.0-rc.2"))
        assertFalse(UpdateChecker.isNewerVersion("0.3.0", "v0.3.0"))
        assertFalse(UpdateChecker.isNewerVersion("0.3.0", "v0.2.9"))
        assertFalse(UpdateChecker.isNewerVersion("0.3.0", "v0.3.0-rc.1"))
        assertFalse(UpdateChecker.isNewerVersion("invalid", "v0.3.0"))
    }

    @Test
    fun parsesReleaseJsonWithSha256SumsAssetAndPrefersDabulaArm64Apk() {
        val json = """
            {
              "tag_name": "v0.3.0",
              "html_url": "https://github.com/example/dabula-android/releases/tag/v0.3.0",
              "body": "Bug fixes and stability improvements.",
              "draft": false,
              "assets": [
                {
                  "name": "universal-debug.apk",
                  "browser_download_url": "https://github.com/example/dabula-android/releases/download/v0.3.0/universal-debug.apk",
                  "size": 12000000
                },
                {
                  "name": "dabula-0.3.0-arm64-v8a.apk",
                  "browser_download_url": "https://github.com/example/dabula-android/releases/download/v0.3.0/dabula-0.3.0-arm64-v8a.apk",
                  "size": 15400000
                },
                {
                  "name": "SHA256SUMS",
                  "browser_download_url": "https://github.com/example/dabula-android/releases/download/v0.3.0/SHA256SUMS",
                  "size": 256
                }
              ]
            }
        """.trimIndent()

        val release = UpdateChecker.parseLatestReleaseJson(json)
        assertNotNull(release)
        assertEquals("v0.3.0", release!!.tagName)
        assertEquals("dabula-0.3.0-arm64-v8a.apk", release.apkAssetName)
        assertEquals(
            "https://github.com/example/dabula-android/releases/download/v0.3.0/dabula-0.3.0-arm64-v8a.apk",
            release.apkDownloadUrl
        )
        assertEquals(
            "https://github.com/example/dabula-android/releases/download/v0.3.0/SHA256SUMS",
            release.sha256SumsUrl
        )
        assertNull(release.inlineSha256)
    }

    @Test
    fun parsesReleaseJsonWithInlineBodySha256AndRejectsMissingOrInsecureAssets() {
        val hash = "a".repeat(64)
        val jsonInline = """
            {
              "tag_name": "v0.4.0",
              "body": "Release notes\nsha256: $hash",
              "assets": [
                {
                  "name": "dabula-0.4.0.apk",
                  "browser_download_url": "https://example.com/dabula-0.4.0.apk",
                  "size": 1000
                }
              ]
            }
        """.trimIndent()

        val release = UpdateChecker.parseLatestReleaseJson(jsonInline)
        assertNotNull(release)
        assertNull(release!!.sha256SumsUrl)
        assertEquals(hash, release.inlineSha256)

        val noApkJson = """
            {
              "tag_name": "v0.4.0",
              "assets": [
                {
                  "name": "source.tar.gz",
                  "browser_download_url": "https://example.com/source.tar.gz",
                  "size": 1000
                }
              ]
            }
        """.trimIndent()
        assertNull(UpdateChecker.parseLatestReleaseJson(noApkJson))

        val httpOnlyJson = """
            {
              "tag_name": "v0.4.0",
              "assets": [
                {
                  "name": "dabula.apk",
                  "browser_download_url": "http://example.com/dabula.apk",
                  "size": 1000
                }
              ]
            }
        """.trimIndent()
        assertNull(UpdateChecker.parseLatestReleaseJson(httpOnlyJson))

        val draftJson = """
            {
              "tag_name": "v0.4.0",
              "draft": true,
              "assets": [
                {
                  "name": "dabula.apk",
                  "browser_download_url": "https://example.com/dabula.apk",
                  "size": 1000
                }
              ]
            }
        """.trimIndent()
        assertNull(UpdateChecker.parseLatestReleaseJson(draftJson))
    }

    @Test
    fun parsesSha256SumsFormats() {
        val hashA = "0123456789abcdef".repeat(4)
        val hashB = "fedcba9876543210".repeat(4)

        val gnuSums = """
            # Checksums
            $hashA  other-file.apk
            $hashB *dabula-0.3.0.apk
        """.trimIndent()
        assertEquals(hashB, UpdateChecker.parseSha256Sums(gnuSums, "dabula-0.3.0.apk"))
        assertNull(UpdateChecker.parseSha256Sums(gnuSums, "missing.apk"))

        val pathPrefixed = "${hashA.uppercase()}  ./dist/dabula-0.3.0.apk"
        assertEquals(hashA, UpdateChecker.parseSha256Sums(pathPrefixed, "dabula-0.3.0.apk"))

        val bsdLine = "SHA256 (dabula-0.3.0.apk) = $hashB"
        assertEquals(hashB, UpdateChecker.parseSha256Sums(bsdLine, "dabula-0.3.0.apk"))

        val bareFile = "# comment\n$hashA\n"
        assertEquals(hashA, UpdateChecker.parseSha256Sums(bareFile, "dabula-0.3.0.apk"))
    }

    @Test
    fun verifiesFileSha256Correctly() {
        val file = tempFolder.newFile("sample.apk")
        val content = "dabula-test-apk-bytes".toByteArray(StandardCharsets.UTF_8)
        file.writeBytes(content)

        val digest = MessageDigest.getInstance("SHA-256").digest(content)
        val hex = digest.joinToString("") { "%02x".format(it) }

        assertTrue(UpdateChecker.verifyFileSha256(file, hex))
        assertTrue(UpdateChecker.verifyFileSha256(file, hex.uppercase()))
        assertFalse(UpdateChecker.verifyFileSha256(file, "0".repeat(64)))
        assertFalse(UpdateChecker.verifyFileSha256(file, "not-hex"))
        assertFalse(UpdateChecker.verifyFileSha256(tempFolder.root.resolve("missing.apk"), hex))
    }

    @Test
    fun verifiesApkSigningCertsFailClosed() {
        val cert1 = "11".repeat(32)
        val cert2 = "22".repeat(32)
        val cert3 = "33".repeat(32)

        assertTrue(UpdateChecker.verifyApkSigningCerts(setOf(cert1), setOf(cert1.uppercase())))
        assertTrue(
            UpdateChecker.verifyApkSigningCerts(
                setOf(cert1, cert2),
                setOf(cert2, cert1)
            )
        )

        assertFalse(UpdateChecker.verifyApkSigningCerts(emptySet(), setOf(cert1)))
        assertFalse(UpdateChecker.verifyApkSigningCerts(setOf(cert1), emptySet()))
        assertFalse(UpdateChecker.verifyApkSigningCerts(emptySet(), emptySet()))
        assertFalse(UpdateChecker.verifyApkSigningCerts(setOf(""), setOf("")))
        assertFalse(UpdateChecker.verifyApkSigningCerts(setOf(cert1), setOf(cert3)))
        assertFalse(UpdateChecker.verifyApkSigningCerts(setOf(cert1, cert2), setOf(cert1)))
    }

    @Test
    fun rejectsPrereleaseAndHttpsToHttpRedirect() {
        val prereleaseJson = """
            {
              "tag_name": "v0.4.0-rc1",
              "prerelease": true,
              "assets": [
                {
                  "name": "dabula.apk",
                  "browser_download_url": "https://example.com/dabula.apk",
                  "size": 1000
                }
              ]
            }
        """.trimIndent()
        assertNull(UpdateChecker.parseLatestReleaseJson(prereleaseJson))

        val base = URL("https://github.com/example/dabula-android/releases/download/v0.3.0/dabula.apk")
        val validRedirect = UpdateChecker.resolveRedirectUrl(
            base,
            "https://objects.githubusercontent.com/artifact.apk"
        )
        assertEquals("https://objects.githubusercontent.com/artifact.apk", validRedirect)

        val rejected = runCatching {
            UpdateChecker.resolveRedirectUrl(base, "http://insecure.example.com/dabula.apk")
        }.exceptionOrNull()
        assertTrue(rejected is SecurityException)

        val rejectedRelativeHttp = runCatching {
            UpdateChecker.resolveRedirectUrl(URL("http://insecure.example.com/a"), "/b")
        }.exceptionOrNull()
        assertTrue(rejectedRelativeHttp is SecurityException)
    }

    @Test
    fun resolveExpectedSha256FailsClosedWhenChecksumAssetPresent() = runBlocking {
        val inlineHash = "b".repeat(64)
        val releaseWithSums = ReleaseInfo(
            tagName = "v0.3.0",
            htmlUrl = "https://example.com/release",
            releaseNotes = "",
            apkAssetName = "dabula-0.3.0.apk",
            apkDownloadUrl = "https://example.com/dabula-0.3.0.apk",
            apkSizeBytes = 1000L,
            sha256SumsUrl = "https://example.com/SHA256SUMS",
            inlineSha256 = inlineHash
        )

        // Must NOT fall back to inlineSha256 when SHA256SUMS omits the target APK
        val missingTarget = UpdateChecker.resolveExpectedSha256(releaseWithSums) {
            "${"a".repeat(64)}  other.apk\n"
        }
        assertNull(missingTarget)

        // Must propagate network IOException instead of falling back to inlineSha256
        val networkErr = runCatching {
            UpdateChecker.resolveExpectedSha256(releaseWithSums) {
                throw IOException("timeout")
            }
        }.exceptionOrNull()
        assertTrue(networkErr is IOException)

        // Must propagate SecurityException for non-HTTPS checksum URL
        val insecureSums = releaseWithSums.copy(sha256SumsUrl = "http://example.com/SHA256SUMS")
        val secErr = runCatching {
            UpdateChecker.resolveExpectedSha256(insecureSums) { "" }
        }.exceptionOrNull()
        assertTrue(secErr is SecurityException)

        // Uses inlineSha256 only when sha256SumsUrl is null
        val releaseInlineOnly = releaseWithSums.copy(sha256SumsUrl = null)
        assertEquals(inlineHash, UpdateChecker.resolveExpectedSha256(releaseInlineOnly) { "" })
    }
}
