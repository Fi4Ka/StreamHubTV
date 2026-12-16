package tv.streamhub.app.system

import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GitHubReleaseUpdaterTest {

    @Test
    fun `SemVerComparator compares v-prefixed versions accurately`() {
        assertTrue(SemVerComparator.isNewer("v0.7.1", "0.7.0"))
        assertTrue(SemVerComparator.isNewer("v0.8.0", "0.7.9"))
        assertTrue(SemVerComparator.isNewer("v1.0.0", "0.9.9"))
        assertFalse(SemVerComparator.isNewer("v0.7.0", "0.7.0"))
        assertFalse(SemVerComparator.isNewer("v0.6.9", "0.7.0"))
        assertFalse(SemVerComparator.isNewer("invalid", "0.7.0"))
    }

    @Test
    fun `Sha256Verifier extracts matching digest ignoring path prefixes and case`() {
        val sampleHash = "a".repeat(64)
        val sums = """
            ${"b".repeat(64)}  other-file.apk
            $sampleHash  *dist/app-tv-release.apk
        """.trimIndent()

        assertEquals(sampleHash, Sha256Verifier.extractExpectedHash(sums, "app-tv-release.apk"))
        assertNull(Sha256Verifier.extractExpectedHash(sums, "missing.apk"))
    }

    @Test
    fun `checkForUpdates and downloadAndVerify validate SHA-256 and reject tampered APK`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val tempDir = Files.createTempDirectory("streamhub_ota_test").toFile()
        try {
            val apkBytes = "FAKE_APK_PAYLOAD_v080".toByteArray(Charsets.UTF_8)
            val goodHash = Sha256Verifier.toHex(MessageDigest.getInstance("SHA-256").digest(apkBytes))
            val releaseJson = """
                {
                  "tag_name": "v0.8.0",
                  "body": "New TV features",
                  "draft": false,
                  "prerelease": false,
                  "assets": [
                    {
                      "name": "app-tv-release.apk",
                      "size": ${apkBytes.size},
                      "browser_download_url": "https://github.com/Fi4Ka/StreamHubTV/releases/download/v0.8.0/app-tv-release.apk"
                    },
                    {
                      "name": "SHA256SUMS.txt",
                      "size": 90,
                      "browser_download_url": "https://github.com/Fi4Ka/StreamHubTV/releases/download/v0.8.0/SHA256SUMS.txt"
                    }
                  ]
                }
            """.trimIndent()

            var serveBadHash = false
            val client = OkHttpClient.Builder()
                .addInterceptor(
                    Interceptor { chain ->
                        val url = chain.request().url.toString()
                        val body = when {
                            url.endsWith("/latest") -> releaseJson.toResponseBody("application/json".toMediaType())
                            url.endsWith("SHA256SUMS.txt") -> {
                                val hash = if (serveBadHash) "0".repeat(64) else goodHash
                                "$hash  app-tv-release.apk\n".toResponseBody("text/plain".toMediaType())
                            }
                            else -> apkBytes.toResponseBody("application/vnd.android.package-archive".toMediaType())
                        }
                        Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(body)
                            .build()
                    },
                )
                .build()

            val updater = GitHubReleaseUpdater(
                httpClient = client,
                cacheDir = tempDir,
                currentVersionName = "0.7.0",
                ioDispatcher = dispatcher,
            )

            val release = updater.checkForUpdates().getOrThrow()
            assertNotNull(release)
            assertEquals("v0.8.0", release!!.tagName)

            val downloaded: File = updater.downloadAndVerify(release).getOrThrow()
            assertTrue(downloaded.isFile)
            assertEquals(apkBytes.size.toLong(), downloaded.length())

            // Tampered hash must fail and remove downloaded APK
            serveBadHash = true
            val tampered = updater.downloadAndVerify(release)
            assertTrue(tampered.isFailure)
            assertFalse(File(tempDir, "ota/streamhub-update-staging.apk").exists())

            // Missing SHA256SUMS URL must fail closed (S1)
            val missingSums = updater.downloadAndVerify(release.copy(sha256SumsUrl = null))
            assertTrue(missingSums.isFailure)

            // Signature verifier MUST receive an `.apk` filename (Android 11+ getPackageArchiveInfo rejects `.part`)
            serveBadHash = false
            var verifiedFileName = ""
            val badSigUpdater = GitHubReleaseUpdater(
                httpClient = client,
                cacheDir = tempDir,
                currentVersionName = "0.7.0",
                ioDispatcher = dispatcher,
                apkSignatureVerifier = { file ->
                    verifiedFileName = file.name
                    false
                },
            )
            assertTrue(badSigUpdater.downloadAndVerify(release).isFailure)
            assertTrue(verifiedFileName.endsWith(".apk"))
            assertFalse(File(tempDir, "ota/streamhub-update-staging.apk").exists())

            // Oversized APK must fail closed (S3)
            val tinyCapUpdater = GitHubReleaseUpdater(
                httpClient = client,
                cacheDir = tempDir,
                currentVersionName = "0.7.0",
                ioDispatcher = dispatcher,
                maxApkSizeBytes = 4L,
            )
            assertTrue(tinyCapUpdater.downloadAndVerify(release).isFailure)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
