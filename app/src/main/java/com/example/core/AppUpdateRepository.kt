package com.example.core

import android.content.Context
import android.content.Intent
import com.squareup.moshi.Json
import com.squareup.moshi.Moshi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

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
    data class UpToDate(
        val currentVersion: String,
        val buildCode: Long = 1L,
    ) : AppUpdateUiState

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

    data class PermissionRequired(
        val update: AppUpdateInfo,
        val apkFile: File,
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

    fun isNewerRelease(
        remoteTag: String,
        installed: InstalledAppVersion,
        remoteBuildCode: Long? = null,
    ): Boolean {
        val cmp = compareVersions(remoteTag, installed.versionName)
        if (cmp != 0) return cmp > 0
        return remoteBuildCode != null && remoteBuildCode > installed.versionCode
    }

    private fun parse(raw: String): ParsedVersion? {
        val cleaned = normalizeVersionTag(raw).substringBefore('+')
        if (cleaned.isEmpty()) return null
        val dashIdx = cleaned.indexOf('-')
        val coreStr = if (dashIdx >= 0) cleaned.substring(0, dashIdx) else cleaned
        val preRelease = if (dashIdx >= 0) cleaned.substring(dashIdx + 1).takeIf { it.isNotBlank() } else null

        val parts = coreStr.split('.').mapNotNull { token ->
            token.takeWhile { it.isDigit() }.takeIf { it.isNotEmpty() }?.toIntOrNull()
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
 * Compatibility facade delegating to [AppUpdateInstaller].
 */
object ApkInstallerHelper {
    const val APK_MIME_TYPE = AppUpdateInstaller.APK_MIME_TYPE

    fun canRequestPackageInstalls(context: Context): Boolean =
        AppUpdateInstaller.canRequestPackageInstalls(context)

    fun buildUnknownSourcesSettingsIntent(context: Context): Intent =
        AppUpdateInstaller.buildUnknownSourcesSettingsIntent(context)

    fun buildInstallApkIntent(context: Context, apkFile: File): Intent =
        AppUpdateInstaller.buildInstallApkIntent(context, apkFile)

    fun launchInstallOrRequestPermission(context: Context, apkFile: File): ApkInstallLaunchResult =
        AppUpdateInstaller.launchInstallOrRequestPermission(context, apkFile)
}

/**
 * In-app GitHub Releases updater backed by OmniStream's DoH-enabled [OkHttpClient].
 * - Launch checks are throttled to once every 12 hours via [SecureSettingsStore].
 * - Manual checks via Settings bypass the 12-hour throttle.
 * - Downloads the release `.apk` into `cacheDir/updates/omnistream-<tag>.apk` with live progress,
 *   supports cancellation, verifies APK package & version metadata, and handles unknown-sources consent.
 */
class AppUpdateRepository(
    private val context: Context,
    private val httpClient: OkHttpClient,
    private val moshi: Moshi,
    private val settingsStore: SecureSettingsStore,
    private val latestReleaseApiUrl: String = DEFAULT_LATEST_RELEASE_API_URL,
    private val currentVersionProvider: () -> String = { AppUpdateInstaller.resolveInstalledVersion(context).versionName },
    private val currentVersionCodeProvider: () -> Long = { AppUpdateInstaller.resolveInstalledVersion(context).versionCode },
    private val archiveInspector: (File) -> ApkArchiveMetadata? = { file ->
        AppUpdateInstaller.inspectApkArchive(context, file)
    },
    private val canInstallPackagesProvider: () -> Boolean = {
        AppUpdateInstaller.canRequestPackageInstalls(context)
    },
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val installedCertDigestsProvider: () -> Set<String> = {
        AppUpdateInstaller.resolveInstalledSigningCertDigests(context)
    },
) {
    private val releaseAdapter = moshi.adapter(GitHubReleaseDto::class.java)

    private val _state = MutableStateFlow<AppUpdateUiState>(AppUpdateUiState.Idle)
    val state: StateFlow<AppUpdateUiState> = _state.asStateFlow()

    private val activeDownloadCall = AtomicReference<Call?>(null)
    private val activeDownloadTempFile = AtomicReference<File?>(null)
    private val activeDownloadUpdate = AtomicReference<AppUpdateInfo?>(null)
    private val downloadCancelledByUser = AtomicBoolean(false)
    private val installEventsBound = AtomicBoolean(false)

    fun bindInstallSessionEvents(scope: CoroutineScope) {
        if (installEventsBound.compareAndSet(false, true)) {
            scope.launch {
                AppUpdateInstaller.sessionStatusEvents.collect { event ->
                    onInstallSessionEvent(event)
                }
            }
        }
    }

    fun onInstallSessionEvent(event: ApkInstallSessionEvent) {
        val current = _state.value
        val currentUpdate = extractUpdateInfo(current)
        val cachedApk = extractApkFile(current)
        when (event) {
            is ApkInstallSessionEvent.Success -> {
                val installed = installedVersion()
                _state.value = AppUpdateUiState.UpToDate(
                    currentVersion = installed.versionName,
                    buildCode = installed.versionCode,
                )
            }
            is ApkInstallSessionEvent.AbortedByUser -> {
                if (currentUpdate != null && cachedApk != null && cachedApk.exists()) {
                    _state.value = AppUpdateUiState.ReadyToInstall(
                        update = currentUpdate,
                        apkFile = cachedApk,
                        needsUnknownSourcesPermission = false,
                    )
                }
            }
            is ApkInstallSessionEvent.Failed -> {
                _state.value = AppUpdateUiState.Error(
                    message = event.message,
                    update = currentUpdate,
                )
            }
        }
    }

    private fun extractUpdateInfo(state: AppUpdateUiState): AppUpdateInfo? = when (state) {
        is AppUpdateUiState.Available -> state.update
        is AppUpdateUiState.Downloading -> state.update
        is AppUpdateUiState.PermissionRequired -> state.update
        is AppUpdateUiState.ReadyToInstall -> state.update
        is AppUpdateUiState.Error -> state.update
        AppUpdateUiState.Idle,
        AppUpdateUiState.Checking,
        is AppUpdateUiState.UpToDate,
        -> null
    }

    private fun extractApkFile(state: AppUpdateUiState): File? = when (state) {
        is AppUpdateUiState.PermissionRequired -> state.apkFile
        is AppUpdateUiState.ReadyToInstall -> state.apkFile
        else -> null
    }

    fun installedVersion(): InstalledAppVersion = InstalledAppVersion(
        versionName = currentVersionProvider().trim().ifBlank { "1.0" },
        versionCode = currentVersionCodeProvider().coerceAtLeast(1L),
    )

    suspend fun cleanupStaleCachedApks(): Int = withContext(Dispatchers.IO) {
        AppUpdateInstaller.cleanupStaleCachedApks(
            context = context,
            installedVersion = installedVersion(),
            archiveInspector = archiveInspector,
        )
    }

    suspend fun checkForUpdate(force: Boolean = false): AppUpdateUiState = withContext(Dispatchers.IO) {
        val currentState = _state.value
        if (currentState is AppUpdateUiState.Downloading) {
            return@withContext currentState
        }

        val installed = installedVersion()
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
                .header("User-Agent", "OmniStream-Android/${installed.versionName}")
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
                currentVersion = installed.versionName,
            )
            if (parsed == null) {
                val upToDate = AppUpdateUiState.UpToDate(
                    currentVersion = installed.versionName,
                    buildCode = installed.versionCode,
                )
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
            apkFileName = sanitizeApkFileName(apkAsset.name ?: "omnistream-$rawTag.apk"),
            apkSizeBytes = (apkAsset.size ?: 0L).coerceAtLeast(0L),
            htmlUrl = UrlSecurity.sanitizeHttpsUrlOrNull(dto.htmlUrl),
            publishedAt = dto.publishedAt?.trim()?.takeIf { it.isNotBlank() },
        )
    }

    suspend fun downloadUpdateApk(info: AppUpdateInfo): AppUpdateUiState = withContext(Dispatchers.IO) {
        if (_state.value is AppUpdateUiState.Downloading) return@withContext _state.value

        downloadCancelledByUser.set(false)
        activeDownloadUpdate.set(info)

        val updatesDir = File(context.cacheDir, UPDATES_CACHE_DIR).apply { mkdirs() }
        val localCacheName = buildCachedApkFileName(info.tagName, info.normalizedVersion)
        updatesDir.listFiles()?.forEach { existing ->
            if (existing.isFile && existing.name != localCacheName) {
                existing.delete()
            }
        }
        val targetFile = File(updatesDir, localCacheName)
        val tempFile = File(updatesDir, "$localCacheName.part")
        if (tempFile.exists()) tempFile.delete()
        activeDownloadTempFile.set(tempFile)

        _state.value = AppUpdateUiState.Downloading(
            update = info,
            progress = 0f,
            downloadedBytes = 0L,
            totalBytes = info.apkSizeBytes,
        )

        val installed = installedVersion()

        try {
            val request = Request.Builder()
                .url(info.apkDownloadUrl)
                .header("Accept", "application/octet-stream")
                .header("User-Agent", "OmniStream-Android/${installed.versionName}")
                .get()
                .build()

            val call = httpClient.newCall(request)
            activeDownloadCall.set(call)

            call.execute().use { response ->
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
                            currentCoroutineContext().ensureActive()
                            if (downloadCancelledByUser.get()) {
                                throw CancellationException("Download cancelled by user")
                            }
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
                                if (!downloadCancelledByUser.get()) {
                                    _state.value = AppUpdateUiState.Downloading(
                                        update = info,
                                        progress = progress,
                                        downloadedBytes = downloaded,
                                        totalBytes = totalBytes,
                                    )
                                }
                            }
                        }
                        output.flush()
                    }
                }
            }

            if (downloadCancelledByUser.get()) {
                tempFile.delete()
                val restored = AppUpdateUiState.Available(update = info, isDismissedOnHome = false)
                _state.value = restored
                return@withContext restored
            }

            if (targetFile.exists()) targetFile.delete()
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }

            when (
                val validation = AppUpdateInstaller.validateDownloadedApk(
                    context = context,
                    apkFile = targetFile,
                    installedVersion = installed,
                    archiveInspector = archiveInspector,
                    installedCertDigestsProvider = installedCertDigestsProvider,
                )
            ) {
                is ApkValidationResult.Invalid -> {
                    targetFile.delete()
                    val err = AppUpdateUiState.Error(
                        message = validation.reason,
                        update = info,
                    )
                    _state.value = err
                    return@withContext err
                }
                is ApkValidationResult.Valid -> Unit
            }

            val resultState = if (canInstallPackagesProvider()) {
                AppUpdateUiState.ReadyToInstall(
                    update = info,
                    apkFile = targetFile,
                    needsUnknownSourcesPermission = false,
                )
            } else {
                AppUpdateUiState.PermissionRequired(
                    update = info,
                    apkFile = targetFile,
                )
            }
            _state.value = resultState
            resultState
        } catch (ce: CancellationException) {
            tempFile.delete()
            if (downloadCancelledByUser.getAndSet(false)) {
                val restored = AppUpdateUiState.Available(update = info, isDismissedOnHome = false)
                _state.value = restored
                return@withContext restored
            }
            throw ce
        } catch (e: Exception) {
            tempFile.delete()
            if (downloadCancelledByUser.getAndSet(false)) {
                val restored = AppUpdateUiState.Available(update = info, isDismissedOnHome = false)
                _state.value = restored
                return@withContext restored
            }
            AppLogger.w("AppUpdateRepository", "APK download failed", e)
            val err = AppUpdateUiState.Error(
                message = "Download interrupted (${e.message ?: "network error"}). Tap Retry to try again.",
                update = info,
            )
            _state.value = err
            err
        } finally {
            activeDownloadCall.set(null)
            activeDownloadTempFile.set(null)
            activeDownloadUpdate.set(null)
        }
    }

    fun cancelDownload() {
        downloadCancelledByUser.set(true)
        activeDownloadCall.getAndSet(null)?.cancel()
        activeDownloadTempFile.getAndSet(null)?.delete()
        val info = (state.value as? AppUpdateUiState.Downloading)?.update ?: activeDownloadUpdate.get()
        if (info != null) {
            _state.value = AppUpdateUiState.Available(
                update = info,
                isDismissedOnHome = false,
            )
        }
    }

    fun openInstallPermissionSettings(): ApkInstallLaunchResult {
        return AppUpdateInstaller.openUnknownSourcesSettings(context)
    }

    /**
     * Called on `ON_RESUME` after the user may have granted "Install unknown apps" permission.
     * Transitions [AppUpdateUiState.PermissionRequired] cleanly to [AppUpdateUiState.ReadyToInstall]
     * and returns that state so the caller can launch the installer immediately without re-downloading.
     */
    fun onResumeCheckInstallPermission(): AppUpdateUiState.ReadyToInstall? {
        if (!canInstallPackagesProvider()) return null
        return when (val current = _state.value) {
            is AppUpdateUiState.PermissionRequired -> {
                if (!current.apkFile.exists()) {
                    _state.value = AppUpdateUiState.Available(update = current.update)
                    null
                } else {
                    val ready = AppUpdateUiState.ReadyToInstall(
                        update = current.update,
                        apkFile = current.apkFile,
                        needsUnknownSourcesPermission = false,
                    )
                    _state.value = ready
                    ready
                }
            }
            is AppUpdateUiState.ReadyToInstall -> {
                if (current.needsUnknownSourcesPermission && current.apkFile.exists()) {
                    val ready = current.copy(needsUnknownSourcesPermission = false)
                    _state.value = ready
                    ready
                } else {
                    null
                }
            }
            else -> null
        }
    }

    fun installDownloadedApk(apkFile: File): ApkInstallLaunchResult {
        val current = _state.value
        val currentUpdate = extractUpdateInfo(current)
        val validation = AppUpdateInstaller.validateDownloadedApk(
            context = context,
            apkFile = apkFile,
            installedVersion = installedVersion(),
            archiveInspector = archiveInspector,
            installedCertDigestsProvider = installedCertDigestsProvider,
        )
        if (validation is ApkValidationResult.Invalid) {
            _state.value = AppUpdateUiState.Error(
                message = validation.reason,
                update = currentUpdate,
            )
            return ApkInstallLaunchResult.Failed(validation.reason)
        }
        val canInstall = canInstallPackagesProvider()
        val result = AppUpdateInstaller.launchInstallOrRequestPermission(
            context = context,
            apkFile = apkFile,
            canInstallPackages = canInstall,
        )
        if (result is ApkInstallLaunchResult.NeedsUnknownSourcesPermission && currentUpdate != null) {
            _state.value = AppUpdateUiState.PermissionRequired(
                update = currentUpdate,
                apkFile = apkFile,
            )
        } else if (result is ApkInstallLaunchResult.InstallerLaunched && currentUpdate != null) {
            _state.value = AppUpdateUiState.ReadyToInstall(
                update = currentUpdate,
                apkFile = apkFile,
                needsUnknownSourcesPermission = false,
            )
        } else if (result is ApkInstallLaunchResult.Failed && currentUpdate != null) {
            _state.value = AppUpdateUiState.Error(
                message = result.reason,
                update = currentUpdate,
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

    private fun buildCachedApkFileName(tagName: String, normalizedVersion: String): String {
        val tagPart = tagName.trim().ifBlank { normalizedVersion }.ifBlank { "update" }
        val sanitized = tagPart.replace(Regex("[^A-Za-z0-9._-]"), "_").take(64)
        return "omnistream-$sanitized.apk"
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
        const val DEFAULT_RELEASES_PAGE_URL =
            "https://github.com/Darshankale07/Omnistream-2/releases"
        const val THROTTLE_WINDOW_MS = 12L * 60L * 60L * 1000L
        const val UPDATES_CACHE_DIR = "updates"
    }
}
