package tv.streamhub.app.system

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import okhttp3.Request
import tv.streamhub.core.network.NetworkClientFactory

data class OtaReleaseInfo(
    val tagName: String,
    val releaseNotes: String,
    val apkName: String,
    val apkDownloadUrl: String,
    val apkSizeBytes: Long,
    val sha256SumsUrl: String?,
)

sealed interface OtaUpdateUiState {
    data object Idle : OtaUpdateUiState
    data object Checking : OtaUpdateUiState
    data class UpToDate(val currentVersion: String) : OtaUpdateUiState
    data class Available(val release: OtaReleaseInfo) : OtaUpdateUiState
    data class Downloading(val release: OtaReleaseInfo, val progressPercent: Int) : OtaUpdateUiState
    data class ReadyToInstall(val release: OtaReleaseInfo, val apkFile: File) : OtaUpdateUiState
    data class Error(val message: String) : OtaUpdateUiState
}

@Serializable
internal data class GitHubReleaseDto(
    @SerialName("tag_name") val tagName: String = "",
    val body: String = "",
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    val assets: List<GitHubAssetDto> = emptyList(),
)

@Serializable
internal data class GitHubAssetDto(
    val name: String = "",
    val size: Long = 0L,
    @SerialName("browser_download_url") val browserDownloadUrl: String = "",
)

object SemVerComparator {
    private val VERSION_REGEX = Regex("(\\d+)\\.(\\d+)(?:\\.(\\d+))?")

    fun parseNumericTriple(rawVersion: String): Triple<Int, Int, Int>? {
        val match = VERSION_REGEX.find(rawVersion.trim()) ?: return null
        val major = match.groupValues[1].toIntOrNull() ?: return null
        val minor = match.groupValues[2].toIntOrNull() ?: return null
        val patch = match.groupValues.getOrNull(3)?.takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0
        return Triple(major, minor, patch)
    }

    fun isNewer(remoteTag: String, currentVersion: String): Boolean {
        val remote = parseNumericTriple(remoteTag) ?: return false
        val current = parseNumericTriple(currentVersion) ?: return false
        return when {
            remote.first != current.first -> remote.first > current.first
            remote.second != current.second -> remote.second > current.second
            else -> remote.third > current.third
        }
    }
}

object Sha256Verifier {
    private val HEX_64_REGEX = Regex("^[0-9a-fA-F]{64}$")

    fun extractExpectedHash(sumsContent: String, targetFileName: String): String? {
        val cleanTarget = targetFileName.trim()
        if (cleanTarget.isEmpty()) return null
        for (rawLine in sumsContent.lineSequence()) {
            val parts = rawLine.trim().split(Regex("\\s+"), limit = 2)
            if (parts.size != 2) continue
            val hash = parts[0].trim()
            val fileToken = parts[1].trim().removePrefix("*").substringAfterLast('/')
            if (HEX_64_REGEX.matches(hash) && fileToken.equals(cleanTarget, ignoreCase = true)) {
                return hash.lowercase(Locale.ROOT)
            }
        }
        return null
    }

    fun toHex(bytes: ByteArray): String =
        bytes.joinToString(separator = "") { byte -> String.format(Locale.US, "%02x", byte) }
}

/**
 * GMS-free GitHub Releases OTA updater with SHA-256 verification and Android FileProvider install trigger.
 */
class GitHubReleaseUpdater(
    private val httpClient: OkHttpClient,
    private val cacheDir: File,
    val currentVersionName: String,
    private val latestReleaseApiUrl: String = DEFAULT_LATEST_RELEASE_API_URL,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val json = NetworkClientFactory.defaultJson

    suspend fun checkForUpdates(): Result<OtaReleaseInfo?> = runCatching {
        withContext(ioDispatcher) {
            val rawJson = executeGetText(latestReleaseApiUrl)
            val dto = json.decodeFromString<GitHubReleaseDto>(rawJson)
            if (dto.draft || dto.prerelease || !SemVerComparator.isNewer(dto.tagName, currentVersionName)) {
                return@withContext null
            }
            val apkAsset = dto.assets.firstOrNull { asset ->
                asset.name.endsWith(".apk", ignoreCase = true) &&
                    asset.browserDownloadUrl.startsWith("https://", ignoreCase = true)
            } ?: throw IOException("В релизе ${dto.tagName} не найден APK-файл")

            val sumsAsset = dto.assets.firstOrNull { asset ->
                asset.name.equals("SHA256SUMS.txt", ignoreCase = true) &&
                    asset.browserDownloadUrl.startsWith("https://", ignoreCase = true)
            }

            OtaReleaseInfo(
                tagName = dto.tagName.trim(),
                releaseNotes = dto.body.trim().take(MAX_RELEASE_NOTES_CHARS),
                apkName = apkAsset.name.trim(),
                apkDownloadUrl = apkAsset.browserDownloadUrl.trim(),
                apkSizeBytes = apkAsset.size,
                sha256SumsUrl = sumsAsset?.browserDownloadUrl?.trim(),
            )
        }
    }.onFailure { if (it is CancellationException) throw it }

    suspend fun downloadAndVerify(
        release: OtaReleaseInfo,
        onProgress: (Int) -> Unit = {},
    ): Result<File> = runCatching {
        withContext(ioDispatcher) {
            val expectedHash = release.sha256SumsUrl?.let { sumsUrl ->
                val sumsText = executeGetText(sumsUrl)
                Sha256Verifier.extractExpectedHash(sumsText, release.apkName)
            }

            val otaDir = File(cacheDir, OTA_SUBDIR).apply { mkdirs() }
            val targetApk = File(otaDir, OTA_APK_FILENAME)
            if (targetApk.exists()) {
                targetApk.delete()
            }

            val actualHash = downloadFileWithSha256(
                url = release.apkDownloadUrl,
                expectedBytes = release.apkSizeBytes,
                destination = targetApk,
                onProgress = onProgress,
            )

            if (expectedHash != null && !actualHash.equals(expectedHash, ignoreCase = true)) {
                targetApk.delete()
                throw IOException("Контрольная сумма SHA-256 APK не совпала — установка отменена")
            }
            targetApk
        }
    }.onFailure { if (it is CancellationException) throw it }

    private fun downloadFileWithSha256(
        url: String,
        expectedBytes: Long,
        destination: File,
        onProgress: (Int) -> Unit,
    ): String {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", UPDATER_USER_AGENT)
            .get()
            .build()

        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Ошибка загрузки APK (HTTP ${response.code})")
            }
            val body = response.body ?: throw IOException("Пустой ответ при загрузке APK")
            val totalBytes = body.contentLength().takeIf { it > 0L } ?: expectedBytes
            val digest = MessageDigest.getInstance("SHA-256")
            body.byteStream().use { input ->
                destination.outputStream().use { output ->
                    copyStreamWithSha256(input, output, digest, totalBytes, onProgress)
                }
            }
            onProgress(100)
            return Sha256Verifier.toHex(digest.digest())
        }
    }

    private fun copyStreamWithSha256(
        input: java.io.InputStream,
        output: java.io.OutputStream,
        digest: MessageDigest,
        totalBytes: Long,
        onProgress: (Int) -> Unit,
    ) {
        val buffer = ByteArray(DOWNLOAD_CHUNK_BYTES)
        var downloaded = 0L
        var lastReportedPercent = -1
        var read = input.read(buffer)
        while (read >= 0) {
            if (read > 0) {
                output.write(buffer, 0, read)
                digest.update(buffer, 0, read)
                downloaded += read
                lastReportedPercent = reportProgressIfChanged(
                    downloaded = downloaded,
                    totalBytes = totalBytes,
                    lastPercent = lastReportedPercent,
                    onProgress = onProgress,
                )
            }
            read = input.read(buffer)
        }
    }

    private fun reportProgressIfChanged(
        downloaded: Long,
        totalBytes: Long,
        lastPercent: Int,
        onProgress: (Int) -> Unit,
    ): Int {
        if (totalBytes <= 0L) return lastPercent
        val percent = ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
        if (percent != lastPercent) {
            onProgress(percent)
            return percent
        }
        return lastPercent
    }

    private fun executeGetText(url: String): String {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", UPDATER_USER_AGENT)
            .get()
            .build()

        httpClient.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException(mapGitHubHttpError(response.code))
            }
            return body
        }
    }

    private fun mapGitHubHttpError(code: Int): String = when (code) {
        404 -> "Релизы на GitHub пока не опубликованы (404)"
        403, 429 -> "Лимит запросов GitHub API, попробуйте позже ($code)"
        else -> "Ошибка проверки обновлений (HTTP $code)"
    }

    companion object {
        const val DEFAULT_LATEST_RELEASE_API_URL =
            "https://api.github.com/repos/Fi4Ka/StreamHubTV/releases/latest"
        private const val OTA_SUBDIR = "ota"
        private const val OTA_APK_FILENAME = "streamhub-update.apk"
        private const val DOWNLOAD_CHUNK_BYTES = 16 * 1024
        private const val MAX_RELEASE_NOTES_CHARS = 240
        private const val UPDATER_USER_AGENT = "StreamHubTV-Updater/0.7"

        fun launchApkInstaller(context: Context, apkFile: File): Result<Unit> = runCatching {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile,
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }
}
