package com.example.core

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.example.BuildConfig
import com.squareup.moshi.Json
import com.squareup.moshi.Moshi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream

data class GitHubReleaseAssetDto(
    val name: String? = null,
    @Json(name = "browser_download_url") val browserDownloadUrl: String? = null,
    val size: Long? = null,
    @Json(name = "content_type") val contentType: String? = null,
)

data class GitHubReleaseDto(
    @Json(name = "tag_name") val tagName: String? = null,
    val name: String? = null,
    val body: String? = null,
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    @Json(name = "html_url") val htmlUrl: String? = null,
    @Json(name = "published_at") val publishedAt: String? = null,
    val assets: List<GitHubReleaseAssetDto>? = null,
)

data class AppUpdateInfo(
    val tagName: String,
    val normalizedVersion: String,
    val title: String,
    val releaseNotes: String,
    val apkDownloadUrl: String,
    val apkFileName: String,
    val apkSizeBytes: Long,
    val htmlUrl: String?,
    val publishedAt: String?,
)

sealed interface AppUpdateUiState {
    data object Idle : AppUpdateUiState
    data object Checking : AppUpdateUiState
    data class UpToDate(val currentVersion: String) : AppUpdateUiState
    data class Available(
        val update: AppUpdateInfo,
        val isDismissedOnHome: Boolean = false,
    ) : AppUpdateUiState

    data class Downloading(
        val update: AppUpdateInfo,
        val progress: Float,
        val downloadedBytes: Long,
        val totalBytes: Long,
    ) : AppUpdateUiState

    data class ReadyToInstall(
        val update: AppUpdateInfo,
        val apkFile: File,
        val needsUnknownSourcesPermission: Boolean = false,
    ) : AppUpdateUiState

    data class Error(
        val message: String,
        val update: AppUpdateInfo? = null,
    ) : AppUpdateUiState
}

/**
 * Semver parser and comparator supporting `v1.2.3`, `1.2`, `1.2.3.4`, and pre-release tags (`1.2.0-beta.1`).
 */
object SemverComparator {

    private data class ParsedVersion(
        val coreParts: List<Int>,
        val preRelease: String?,
    )

    fun normalizeVersionTag(raw: String): String {
        return raw.trim()
            .removePrefix("v")
            .removePrefix("V")
            .trim()
    }

    /**
     * Returns positive if [candidate] > [baseline], 0 if equal, negative if [candidate] < [baseline].
     */
    fun compareVersions(candidate: String, baseline: String): Int {
        val left = parse(candidate) ?: return -1
        val right = parse(baseline) ?: return 1

        val maxLen = maxOf(left.coreParts.size, right.coreParts.size)
        for (i in 0 until maxLen) {
            val l = left.coreParts.getOrElse(i) { 0 }
            val r = right.coreParts.getOrElse(i) { 0 }
            if (l != r) return l.compareTo(r)
        }

        // Stable release (no pre-release suffix) is newer than a pre-release with same core numbers
        val leftPre = left.preRelease
        val rightPre = right.preRelease
        if (leftPre == null && rightPre == null) return 0
        if (leftPre == null) return 1
        if (rightPre == null) return -1
        return leftPre.compareTo(rightPre, ignoreCase = true)
    }

    fun isNewerVersion(remoteTag: String, currentVersion: String): Boolean {
        return compareVersions(remoteTag, currentVersion) > 0
    }

    private fun parse(raw: String): ParsedVersion? {
        val cleaned = normalizeVersionTag(raw).substringBefore('+')
        if (cleaned.isEmpty()) return null
        val dashIdx = cleaned.indexOf('-')
        val coreStr = if (dashIdx >= 0) cleaned.substring(0, dashIdx) else cleaned
        val preRelease = if (dashIdx >= 0) cleaned.substring(dashIdx + 1).takeIf { it.isNotBlank() } else null

        val parts = coreStr.split('.').mapNotNull { token ->
            token.takeWhile { it.isDigit() }.toIntOrNull()
        }
        if (parts.isEmpty()) return null
        return ParsedVersion(coreParts = parts, preRelease = preRelease)
    }
}

sealed interface ApkInstallLaunchResult {
    data object InstallerLaunched : ApkInstallLaunchResult
    data object NeedsUnknownSourcesPermission : ApkInstallLaunchResult
    data class Failed(val reason: String) : ApkInstallLaunchResult
}

/**
 * Handles Android 8+ "Install unknown apps" permission checks and FileProvider APK installation intents.
 */
object ApkInstallerHelper {

    fun canRequestPackageInstalls(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun buildUnknownSourcesSettingsIntent(context: Context): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            Intent(Settings.ACTION_SECURITY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    fun buildInstallApkIntent(context: Context, apkFile: File): Intent {
        val authority = "${context.packageName}.fileprovider"
        val contentUri = FileProvider.getUriForFile(context, authority, apkFile)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, APK_MIME_TYPE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun launchInstallOrRequestPermission(context: Context, apkFile: File): ApkInstallLaunchResult {
        if (!apkFile.exists() || apkFile.length() <= 0L) {
            return ApkInstallLaunchResult.Failed("Downloaded APK file is missing.")
        }
        if (!canRequestPackageInstalls(context)) {
            return try {
                context.startActivity(buildUnknownSourcesSettingsIntent(context))
                ApkInstallLaunchResult.NeedsUnknownSourcesPermission
            } catch (e: ActivityNotFoundException) {
                ApkInstallLaunchResult.Failed("Could not open Install unknown apps settings.")
            } catch (e: Exception) {
                ApkInstallLaunchResult.Failed(e.message ?: "Unable to request install permission.")
            }
        }
        return try {
            val installIntent = buildInstallApkIntent(context, apkFile)
            context.startActivity(installIntent)
            ApkInstallLaunchResult.InstallerLaunched
        } catch (e: Exception) {
            AppLogger.w("ApkInstallerHelper", "Failed to launch system package installer", e)
            ApkInstallLaunchResult.Failed(e.message ?: "Could not open package installer.")
        }
    }

    const val APK_MIME_TYPE = "application/vnd.android.package-archive"
}

/**
 * In-app GitHub Releases updater backed by OmniStream's DoH-enabled [OkHttpClient].
 * - Launch checks are throttled to once every 12 hours via [SecureSettingsStore].
 * - Manual checks via Settings bypass the 12-hour throttle.
 * - Downloads the release `.apk` into `cacheDir/updates/` with live byte progress.
 */
class AppUpdateRepository(
    private val context: Context,
    private val httpClient: OkHttpClient,
    private val moshi: Moshi,
    private val settingsStore: SecureSettingsStore,
    private val latestReleaseApiUrl: String = DEFAULT_LATEST_RELEASE_API_URL,
    private val currentVersionProvider: () -> String = { BuildConfig.VERSION_NAME },
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val releaseAdapter = moshi.adapter(GitHubReleaseDto::class.java)

    private val _state = MutableStateFlow<AppUpdateUiState>(AppUpdateUiState.Idle)
    val state: StateFlow<AppUpdateUiState> = _state.asStateFlow()

    suspend fun checkForUpdate(force: Boolean = false): AppUpdateUiState = withContext(Dispatchers.IO) {
        val currentState = _state.value
        if (currentState is AppUpdateUiState.Downloading) {
            return@withContext currentState
        }

        val now = clock()
        if (!force) {
            val lastCheckMs = settingsStore.getLastUpdateCheckMs()
            if (lastCheckMs > 0L && (now - lastCheckMs) < THROTTLE_WINDOW_MS) {
                return@withContext _state.value
            }
        }

        if (force) {
            _state.value = AppUpdateUiState.Checking
        }

        try {
            val request = Request.Builder()
                .url(latestReleaseApiUrl)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "OmniStream-Android/${currentVersionProvider()}")
                .get()
                .build()

            val bodyString = httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val msg = if (response.code == 404) {
                        "No published GitHub releases found yet."
                    } else {
                        "Update check failed (HTTP ${response.code})."
                    }
                    if (force) {
                        _state.value = AppUpdateUiState.Error(msg)
                    }
                    return@withContext _state.value
                }
                response.body?.string().orEmpty()
            }

            settingsStore.saveLastUpdateCheckMs(now)

            val parsed = parseReleaseJson(
                rawJson = bodyString,
                currentVersion = currentVersionProvider(),
            )
            if (parsed == null) {
                val upToDate = AppUpdateUiState.UpToDate(currentVersionProvider())
                if (force || _state.value !is AppUpdateUiState.Available) {
                    _state.value = upToDate
                }
                return@withContext upToDate
            }

            val dismissedTag = settingsStore.getDismissedUpdateTag()
            val dismissed = !force && dismissedTag.equals(parsed.tagName, ignoreCase = true)
            val available = AppUpdateUiState.Available(
                update = parsed,
                isDismissedOnHome = dismissed,
            )
            _state.value = available
            available
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            AppLogger.w("AppUpdateRepository", "GitHub release check failed", e)
            if (force) {
                _state.value = AppUpdateUiState.Error("Could not reach GitHub Releases. Check your connection.")
            }
            _state.value
        }
    }

    fun parseReleaseJson(rawJson: String, currentVersion: String = currentVersionProvider()): AppUpdateInfo? {
        if (rawJson.isBlank()) return null
        val dto = runCatching { releaseAdapter.fromJson(rawJson) }.getOrNull() ?: return null
        return extractNewerUpdate(dto, currentVersion)
    }

    fun extractNewerUpdate(dto: GitHubReleaseDto, currentVersion: String): AppUpdateInfo? {
        if (dto.draft) return null
        val rawTag = dto.tagName?.trim().orEmpty()
        if (rawTag.isBlank()) return null
        if (!SemverComparator.isNewerVersion(rawTag, currentVersion)) return null

        val apkAsset = dto.assets
            .orEmpty()
            .firstOrNull { asset ->
                val name = asset.name?.trim().orEmpty()
                val url = UrlSecurity.sanitizeHttpsUrlOrNull(asset.browserDownloadUrl)
                name.endsWith(".apk", ignoreCase = true) && url != null
            } ?: return null

        val safeApkUrl = UrlSecurity.sanitizeHttpsUrlOrNull(apkAsset.browserDownloadUrl) ?: return null
        val normalizedVersion = SemverComparator.normalizeVersionTag(rawTag)
        val releaseNotes = dto.body
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: "Bug fixes, streaming stability improvements, and performance updates."

        return AppUpdateInfo(
            tagName = rawTag,
            normalizedVersion = normalizedVersion,
            title = dto.name?.trim()?.takeIf { it.isNotBlank() } ?: "OmniStream $rawTag",
            releaseNotes = releaseNotes,
            apkDownloadUrl = safeApkUrl,
            apkFileName = sanitizeApkFileName(apkAsset.name ?: "omnistream-$normalizedVersion.apk"),
            apkSizeBytes = (apkAsset.size ?: 0L).coerceAtLeast(0L),
            htmlUrl = UrlSecurity.sanitizeHttpsUrlOrNull(dto.htmlUrl),
            publishedAt = dto.publishedAt?.trim()?.takeIf { it.isNotBlank() },
        )
    }

    suspend fun downloadUpdateApk(info: AppUpdateInfo): AppUpdateUiState = withContext(Dispatchers.IO) {
        if (_state.value is AppUpdateUiState.Downloading) return@withContext _state.value

        val updatesDir = File(context.cacheDir, UPDATES_CACHE_DIR).apply { mkdirs() }
        // Clean stale APKs from older update attempts
        updatesDir.listFiles()?.forEach { existing ->
            if (existing.isFile && existing.name != info.apkFileName) {
                existing.delete()
            }
        }
        val targetFile = File(updatesDir, info.apkFileName)
        val tempFile = File(updatesDir, "${info.apkFileName}.part")
        if (tempFile.exists()) tempFile.delete()

        _state.value = AppUpdateUiState.Downloading(
            update = info,
            progress = 0f,
            downloadedBytes = 0L,
            totalBytes = info.apkSizeBytes,
        )

        try {
            val request = Request.Builder()
                .url(info.apkDownloadUrl)
                .header("Accept", "application/octet-stream")
                .header("User-Agent", "OmniStream-Android/${currentVersionProvider()}")
                .get()
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val err = AppUpdateUiState.Error(
                        message = "APK download failed (HTTP ${response.code}).",
                        update = info,
                    )
                    _state.value = err
                    return@withContext err
                }
                val body = response.body ?: run {
                    val err = AppUpdateUiState.Error("Empty APK download response.", info)
                    _state.value = err
                    return@withContext err
                }
                val totalBytes = body.contentLength().takeIf { it > 0L } ?: info.apkSizeBytes
                var downloaded = 0L
                var lastEmitTime = 0L
                body.byteStream().use { input ->
                    FileOutputStream(tempFile).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            val now = System.currentTimeMillis()
                            if (now - lastEmitTime >= 120L || (totalBytes > 0L && downloaded >= totalBytes)) {
                                lastEmitTime = now
                                val progress = if (totalBytes > 0L) {
                                    (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                                } else {
                                    0f
                                }
                                _state.value = AppUpdateUiState.Downloading(
                                    update = info,
                                    progress = progress,
                                    downloadedBytes = downloaded,
                                    totalBytes = totalBytes,
                                )
                            }
                        }
                        output.flush()
                    }
                }
            }

            if (targetFile.exists()) targetFile.delete()
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }

            val ready = AppUpdateUiState.ReadyToInstall(
                update = info,
                apkFile = targetFile,
                needsUnknownSourcesPermission = !ApkInstallerHelper.canRequestPackageInstalls(context),
            )
            _state.value = ready
            ready
        } catch (ce: CancellationException) {
            tempFile.delete()
            throw ce
        } catch (e: Exception) {
            tempFile.delete()
            AppLogger.w("AppUpdateRepository", "APK download failed", e)
            val err = AppUpdateUiState.Error(
                message = "Download interrupted. Tap Update Now to retry.",
                update = info,
            )
            _state.value = err
            err
        }
    }

    fun installDownloadedApk(apkFile: File): ApkInstallLaunchResult {
        val result = ApkInstallerHelper.launchInstallOrRequestPermission(context, apkFile)
        val current = _state.value
        if (current is AppUpdateUiState.ReadyToInstall) {
            _state.value = current.copy(
                needsUnknownSourcesPermission = result is ApkInstallLaunchResult.NeedsUnknownSourcesPermission,
            )
        }
        return result
    }

    suspend fun dismissBannerForCurrentUpdate() {
        val current = _state.value
        if (current is AppUpdateUiState.Available) {
            settingsStore.saveDismissedUpdateTag(current.update.tagName)
            _state.value = current.copy(isDismissedOnHome = true)
        }
    }

    private fun sanitizeApkFileName(rawName: String): String {
        val clean = rawName
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .take(80)
        return if (clean.endsWith(".apk", ignoreCase = true)) clean else "$clean.apk"
    }

    companion object {
        const val DEFAULT_LATEST_RELEASE_API_URL =
            "https://api.github.com/repos/Darshankale07/Omnistream-2/releases/latest"
        const val THROTTLE_WINDOW_MS = 12L * 60L * 60L * 1000L
        const val UPDATES_CACHE_DIR = "updates"
    }
}
