package tv.streamhub.app.system

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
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
import tv.streamhub.core.network.AppVersionConstants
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
    private val maxApkSizeBytes: Long = DEFAULT_MAX_APK_SIZE_BYTES,
    private val apkSignatureVerifier: ((File) -> Boolean)? = null,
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
            } ?: throw IOException("В релизе ${dto.tagName} отсутствует SHA256SUMS.txt — обновление заблокировано")

            OtaReleaseInfo(
                tagName = dto.tagName.trim(),
                releaseNotes = dto.body.trim().take(MAX_RELEASE_NOTES_CHARS),
                apkName = apkAsset.name.trim(),
                apkDownloadUrl = apkAsset.browserDownloadUrl.trim(),
                apkSizeBytes = apkAsset.size,
                sha256SumsUrl = sumsAsset.browserDownloadUrl.trim(),
            )
        }
    }.onFailure { if (it is CancellationException) throw it }

    suspend fun downloadAndVerify(
        release: OtaReleaseInfo,
        onProgress: (Int) -> Unit = {},
    ): Result<File> = runCatching {
        withContext(ioDispatcher) {
            if (!release.apkDownloadUrl.startsWith("https://", ignoreCase = true)) {
                throw IOException("Небезопасный URL загрузки APK — требуется HTTPS")
            }
            if (release.apkSizeBytes > maxApkSizeBytes) {
                throw IOException("Размер APK превышает допустимый лимит безопасности")
            }
            val sumsUrl = release.sha256SumsUrl?.takeIf { it.startsWith("https://", ignoreCase = true) }
                ?: throw IOException("Отсутствует SHA256SUMS.txt — установка без проверки целостности запрещена")
            val sumsText = executeGetText(sumsUrl)
            val expectedHash = Sha256Verifier.extractExpectedHash(sumsText, release.apkName)
                ?: throw IOException("Хэш SHA-256 для ${release.apkName} не найден в SHA256SUMS.txt")

            val otaDir = File(cacheDir, OTA_SUBDIR).apply { mkdirs() }
            val stagingApk = File(otaDir, OTA_STAGING_APK_FILENAME)
            val targetApk = File(otaDir, OTA_APK_FILENAME)
            stagingApk.delete()

            val actualHash = runCatching {
                downloadFileWithSha256(
                    url = release.apkDownloadUrl,
                    expectedBytes = release.apkSizeBytes,
                    destination = stagingApk,
                    onProgress = onProgress,
                )
            }.onFailure {
                stagingApk.delete()
            }.getOrThrow()

            if (!actualHash.equals(expectedHash, ignoreCase = true)) {
                stagingApk.delete()
                throw IOException("Контрольная сумма SHA-256 APK не совпала — установка отменена")
            }
            if (apkSignatureVerifier != null && !apkSignatureVerifier.invoke(stagingApk)) {
                stagingApk.delete()
                throw IOException("Подпись APK не совпадает с установленным приложением — установка отменена")
            }
            targetApk.delete()
            if (!stagingApk.renameTo(targetApk)) {
                stagingApk.copyTo(targetApk, overwrite = true)
                stagingApk.delete()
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
            .header("User-Agent", AppVersionConstants.USER_AGENT)
            .get()
            .build()

        httpClient.newCall(request).execute().use { response ->
            val (body, totalBytes) = extractValidatedDownloadBody(response, expectedBytes)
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

    private fun extractValidatedDownloadBody(
        response: okhttp3.Response,
        expectedBytes: Long,
    ): Pair<okhttp3.ResponseBody, Long> {
        val body = response.body
        val totalBytes = body?.contentLength()?.takeIf { it > 0L } ?: expectedBytes
        val error = when {
            !response.isSuccessful -> "Ошибка загрузки APK (HTTP ${response.code})"
            body == null -> "Пустой ответ при загрузке APK"
            totalBytes > maxApkSizeBytes -> "Размер загружаемого APK превышает допустимый лимит"
            else -> null
        }
        if (error != null) throw IOException(error)
        return requireNotNull(body) to totalBytes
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
                downloaded += read
                if (downloaded > maxApkSizeBytes) {
                    throw IOException("Превышен максимальный размер APK во время загрузки")
                }
                output.write(buffer, 0, read)
                digest.update(buffer, 0, read)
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
            .header("User-Agent", AppVersionConstants.USER_AGENT)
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

    fun cleanupStaleApkFiles() {
        val otaDir = File(cacheDir, OTA_SUBDIR)
        if (!otaDir.isDirectory) return
        otaDir.listFiles().orEmpty().forEach { file ->
            if (file.isFile && (file.name.endsWith(".apk") || file.name.endsWith(".part"))) {
                runCatching { file.delete() }
            }
        }
    }

    companion object {
        const val DEFAULT_LATEST_RELEASE_API_URL =
            "https://api.github.com/repos/Fi4Ka/StreamHubTV/releases/latest"
        const val DEFAULT_MAX_APK_SIZE_BYTES = 100L * 1024L * 1024L
        private const val OTA_SUBDIR = "ota"
        private const val OTA_APK_FILENAME = "streamhub-update.apk"
        private const val OTA_STAGING_APK_FILENAME = "streamhub-update-staging.apk"
        private const val DOWNLOAD_CHUNK_BYTES = 16 * 1024
        private const val MAX_RELEASE_NOTES_CHARS = 240

        fun verifyApkSignatureMatchesApp(context: Context, apkFile: File): Boolean {
            if (!apkFile.isFile) return false
            val installedDigests = readPackageCertDigests(context.packageManager, context.packageName)
            val archiveDigests = readArchiveCertDigests(context.packageManager, apkFile.absolutePath)
            return installedDigests.isNotEmpty() && installedDigests == archiveDigests
        }

        fun launchApkInstaller(context: Context, apkFile: File): Result<Unit> = runCatching {
            if (!verifyApkSignatureMatchesApp(context, apkFile)) {
                throw SecurityException("Подпись APK не совпадает с установленным приложением")
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                !context.packageManager.canRequestPackageInstalls()
            ) {
                val permIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}"),
                ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                runCatching { context.startActivity(permIntent) }.onFailure {
                    throw IllegalStateException(
                        "Разрешите установку из неизвестных источников в настройках ТВ " +
                            "или установите APK вручную: ${apkFile.absolutePath}",
                    )
                }
                return@runCatching
            }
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
            runCatching { context.startActivity(intent) }.onFailure {
                throw IllegalStateException(
                    "Системный установщик ТВ недоступен — файл сохранён: ${apkFile.absolutePath}",
                )
            }
        }

        @Suppress("DEPRECATION")
        private fun readPackageCertDigests(pm: PackageManager, packageName: String): Set<String> {
            val modern = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                runCatching {
                    pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                }.getOrNull()?.let(::extractCertDigests).orEmpty()
            } else {
                emptySet()
            }
            if (modern.isNotEmpty()) return modern
            return runCatching {
                pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
            }.getOrNull()?.let(::extractLegacyCertDigests).orEmpty()
        }

        @Suppress("DEPRECATION")
        private fun readArchiveCertDigests(pm: PackageManager, apkPath: String): Set<String> {
            val modern = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                runCatching {
                    pm.getPackageArchiveInfo(apkPath, PackageManager.GET_SIGNING_CERTIFICATES)
                }.getOrNull()?.let(::extractCertDigests).orEmpty()
            } else {
                emptySet()
            }
            if (modern.isNotEmpty()) return modern
            return runCatching {
                pm.getPackageArchiveInfo(apkPath, PackageManager.GET_SIGNATURES)
            }.getOrNull()?.let(::extractLegacyCertDigests).orEmpty()
        }

        @Suppress("DEPRECATION")
        private fun extractCertDigests(info: PackageInfo): Set<String> {
            val sigs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.signingInfo?.let { signing ->
                    if (signing.hasMultipleSigners()) signing.apkContentsSigners else signing.signingCertificateHistory
                }
            } else {
                info.signatures
            }.orEmpty()
            return hashSignatures(sigs)
        }

        @Suppress("DEPRECATION")
        private fun extractLegacyCertDigests(info: PackageInfo): Set<String> =
            hashSignatures(info.signatures.orEmpty())

        private fun hashSignatures(sigs: Array<out android.content.pm.Signature>): Set<String> {
            if (sigs.isEmpty()) return emptySet()
            val digest = MessageDigest.getInstance("SHA-256")
            return sigs.mapTo(mutableSetOf()) { sig ->
                Sha256Verifier.toHex(digest.digest(sig.toByteArray()))
            }
        }
    }
}
