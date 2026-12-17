package com.example.core

import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import com.example.BuildConfig
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

data class InstalledAppVersion(
    val versionName: String,
    val versionCode: Long,
)

data class ApkArchiveMetadata(
    val packageName: String?,
    val versionName: String?,
    val versionCode: Long,
    val signingCertSha256Digests: Set<String> = emptySet(),
)

sealed interface ApkValidationResult {
    data class Valid(val archiveMetadata: ApkArchiveMetadata) : ApkValidationResult
    data class Invalid(val reason: String) : ApkValidationResult
}

sealed interface ApkInstallSessionEvent {
    data class Success(val sessionId: Int) : ApkInstallSessionEvent
    data class Failed(
        val sessionId: Int,
        val status: Int,
        val message: String,
        val rawErrorCode: String?,
    ) : ApkInstallSessionEvent

    data object AbortedByUser : ApkInstallSessionEvent
}

/**
 * Explicit non-exported [BroadcastReceiver] for Android [PackageInstaller] session commit callbacks.
 * Launches the system confirmation prompt on [PackageInstaller.STATUS_PENDING_USER_ACTION] and
 * surfaces exact installation failure codes into [AppUpdateInstaller.sessionStatusEvents].
 */
class ApkInstallStatusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val appContext = context?.applicationContext ?: context ?: return
        if (intent == null) return

        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        val rawMessage = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)

        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirmIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirmIntent != null) {
                    confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching {
                        appContext.startActivity(confirmIntent)
                    }.onFailure { err ->
                        AppLogger.w("ApkInstallStatusReceiver", "Unable to launch package installer confirmation", err)
                        AppUpdateInstaller.emitSessionEvent(
                            ApkInstallSessionEvent.Failed(
                                sessionId = sessionId,
                                status = PackageInstaller.STATUS_FAILURE,
                                message = "Could not open system package installer (${err.message ?: "launch failed"}).",
                                rawErrorCode = null,
                            ),
                        )
                    }
                } else {
                    AppUpdateInstaller.emitSessionEvent(
                        ApkInstallSessionEvent.Failed(
                            sessionId = sessionId,
                            status = PackageInstaller.STATUS_FAILURE,
                            message = "System installer confirmation dialog was unavailable.",
                            rawErrorCode = null,
                        ),
                    )
                }
            }

            PackageInstaller.STATUS_SUCCESS -> {
                AppUpdateInstaller.emitSessionEvent(ApkInstallSessionEvent.Success(sessionId))
            }

            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                AppUpdateInstaller.emitSessionEvent(ApkInstallSessionEvent.AbortedByUser)
            }

            else -> {
                val rawCode = AppUpdateInstaller.extractInstallerErrorCode(rawMessage)
                val formatted = AppUpdateInstaller.formatPackageInstallerFailure(status, rawMessage)
                AppLogger.w("ApkInstallStatusReceiver", "PackageInstaller failed (status=$status, raw=$rawMessage)")
                AppUpdateInstaller.emitSessionEvent(
                    ApkInstallSessionEvent.Failed(
                        sessionId = sessionId,
                        status = status,
                        message = formatted,
                        rawErrorCode = rawCode,
                    ),
                )
            }
        }
    }
}

/**
 * Handles installed-version lookup, APK archive integrity/version/signing verification,
 * Android 8+ "Install unknown apps" permission checks, PackageInstaller session commits
 * with exact error reporting, FileProvider fallback intents, and stale APK cleanup.
 */
object AppUpdateInstaller {

    const val APK_MIME_TYPE = "application/vnd.android.package-archive"
    private val ZIP_LOCAL_FILE_MAGIC = byteArrayOf(0x50, 0x4B, 0x03, 0x04)
    private val INSTALL_ERROR_CODE_REGEX = Regex("INSTALL_[A-Z0-9_]+")

    private val _sessionStatusEvents = MutableSharedFlow<ApkInstallSessionEvent>(extraBufferCapacity = 8)
    val sessionStatusEvents: SharedFlow<ApkInstallSessionEvent> = _sessionStatusEvents.asSharedFlow()

    internal fun emitSessionEvent(event: ApkInstallSessionEvent) {
        _sessionStatusEvents.tryEmit(event)
    }

    fun resolveInstalledVersion(context: Context): InstalledAppVersion {
        val packageInfo = getInstalledPackageInfo(context, flags = 0L)
        val versionName = packageInfo?.versionName?.trim()?.takeIf { it.isNotEmpty() }
            ?: BuildConfig.VERSION_NAME
        val versionCode = packageInfo?.let { PackageInfoCompat.getLongVersionCode(it) }
            ?.takeIf { it > 0L }
            ?: BuildConfig.VERSION_CODE.toLong().coerceAtLeast(1L)
        return InstalledAppVersion(
            versionName = versionName,
            versionCode = versionCode,
        )
    }

    fun resolveInstalledSigningCertDigests(context: Context): Set<String> {
        val flags = signingPackageInfoFlags()
        val info = getInstalledPackageInfo(context, flags = flags) ?: return emptySet()
        return extractSigningCertDigests(info)
    }

    fun inspectApkArchive(context: Context, apkFile: File): ApkArchiveMetadata? {
        if (!apkFile.exists() || !apkFile.isFile) return null
        val flags = signingPackageInfoFlags()
        val archiveInfo = getArchivePackageInfo(context, apkFile.absolutePath, flags = flags)
            ?: getArchivePackageInfo(context, apkFile.absolutePath, flags = 0L)
            ?: return null
        return ApkArchiveMetadata(
            packageName = archiveInfo.packageName,
            versionName = archiveInfo.versionName,
            versionCode = PackageInfoCompat.getLongVersionCode(archiveInfo),
            signingCertSha256Digests = extractSigningCertDigests(archiveInfo),
        )
    }

    fun hasZipApkMagicBytes(apkFile: File): Boolean {
        if (!apkFile.exists() || !apkFile.isFile || apkFile.length() < ZIP_LOCAL_FILE_MAGIC.size) {
            return false
        }
        return runCatching {
            FileInputStream(apkFile).use { input ->
                val header = ByteArray(ZIP_LOCAL_FILE_MAGIC.size)
                val read = input.read(header)
                read == ZIP_LOCAL_FILE_MAGIC.size && header.contentEquals(ZIP_LOCAL_FILE_MAGIC)
            }
        }.getOrDefault(false)
    }

    fun validateDownloadedApk(
        context: Context,
        apkFile: File,
        installedVersion: InstalledAppVersion = resolveInstalledVersion(context),
        archiveInspector: (File) -> ApkArchiveMetadata? = { file -> inspectApkArchive(context, file) },
        installedCertDigestsProvider: () -> Set<String> = { resolveInstalledSigningCertDigests(context) },
    ): ApkValidationResult {
        if (!apkFile.exists() || !apkFile.isFile || apkFile.length() <= ZIP_LOCAL_FILE_MAGIC.size) {
            return ApkValidationResult.Invalid("Downloaded APK file is missing or empty.")
        }
        if (!hasZipApkMagicBytes(apkFile)) {
            return ApkValidationResult.Invalid("Downloaded file is not a valid Android APK package.")
        }

        val archive = archiveInspector(apkFile)
            ?: return ApkValidationResult.Invalid("Downloaded APK is corrupted or incomplete.")

        val expectedPackage = context.packageName
        if (!archive.packageName.isNullOrBlank() && archive.packageName != expectedPackage) {
            return ApkValidationResult.Invalid(
                "Downloaded APK package (${archive.packageName}) does not match OmniStream.",
            )
        }

        val archiveVer = archive.versionName?.trim()?.takeIf { it.isNotEmpty() }
        if (archiveVer != null) {
            val cmp = SemverComparator.compareVersions(archiveVer, installedVersion.versionName)
            if (cmp < 0 || (cmp == 0 && archive.versionCode > 0L && archive.versionCode <= installedVersion.versionCode)) {
                return ApkValidationResult.Invalid(
                    "Downloaded APK reports v$archiveVer (Build ${archive.versionCode}); build version mismatch (INSTALL_FAILED_VERSION_DOWNGRADE).",
                )
            }
            if (cmp == 0 && archive.versionCode <= 0L) {
                return ApkValidationResult.Invalid(
                    "Downloaded APK reports v$archiveVer; build version mismatch (INSTALL_FAILED_VERSION_DOWNGRADE).",
                )
            }
        } else if (archive.versionCode > 0L && archive.versionCode <= installedVersion.versionCode) {
            return ApkValidationResult.Invalid(
                "Downloaded APK reports Build ${archive.versionCode}; build version mismatch (INSTALL_FAILED_VERSION_DOWNGRADE).",
            )
        }

        val installedCerts = installedCertDigestsProvider()
        if (installedCerts.isNotEmpty()) {
            val archiveCerts = archive.signingCertSha256Digests
            if (archiveCerts.isEmpty()) {
                return ApkValidationResult.Invalid(
                    "Downloaded APK is unsigned or missing signing certificates (INSTALL_PARSE_FAILED_NO_CERTIFICATES).",
                )
            }
            if (archiveCerts.none { it in installedCerts }) {
                return ApkValidationResult.Invalid(
                    "Signature mismatch with installed build — uninstall current version before installing this release (INSTALL_FAILED_UPDATE_INCOMPATIBLE).",
                )
            }
        }

        return ApkValidationResult.Valid(archive)
    }

    fun cleanupStaleCachedApks(
        context: Context,
        installedVersion: InstalledAppVersion = resolveInstalledVersion(context),
        archiveInspector: (File) -> ApkArchiveMetadata? = { file -> inspectApkArchive(context, file) },
    ): Int {
        val updatesDir = File(context.cacheDir, AppUpdateRepository.UPDATES_CACHE_DIR)
        if (!updatesDir.exists() || !updatesDir.isDirectory) return 0

        var deletedCount = 0
        updatesDir.listFiles().orEmpty().forEach { file ->
            if (!file.isFile) return@forEach
            val name = file.name
            if (name.endsWith(".part", ignoreCase = true)) {
                if (file.delete()) deletedCount++
                return@forEach
            }
            if (!name.endsWith(".apk", ignoreCase = true)) return@forEach

            val shouldDelete = if (!hasZipApkMagicBytes(file)) {
                true
            } else {
                val archive = archiveInspector(file)
                if (archive != null) {
                    val ver = archive.versionName?.trim()?.takeIf { it.isNotEmpty() }
                    when {
                        ver != null -> {
                            val cmp = SemverComparator.compareVersions(ver, installedVersion.versionName)
                            cmp < 0 || (cmp == 0 && (archive.versionCode <= 0L || archive.versionCode <= installedVersion.versionCode))
                        }
                        archive.versionCode > 0L -> archive.versionCode <= installedVersion.versionCode
                        else -> false
                    }
                } else {
                    val inferredTag = name.removePrefix("omnistream-").removeSuffix(".apk")
                    inferredTag.isNotBlank() &&
                        !SemverComparator.isNewerVersion(inferredTag, installedVersion.versionName)
                }
            }

            if (shouldDelete && file.delete()) {
                deletedCount++
            }
        }
        return deletedCount
    }

    fun canRequestPackageInstalls(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(false)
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

    fun openUnknownSourcesSettings(context: Context): ApkInstallLaunchResult {
        return try {
            context.startActivity(buildUnknownSourcesSettingsIntent(context))
            ApkInstallLaunchResult.NeedsUnknownSourcesPermission
        } catch (e: ActivityNotFoundException) {
            ApkInstallLaunchResult.Failed("Could not open Install unknown apps settings.")
        } catch (e: Exception) {
            ApkInstallLaunchResult.Failed(e.message ?: "Unable to open install settings.")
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

    fun launchInstallOrRequestPermission(
        context: Context,
        apkFile: File,
        canInstallPackages: Boolean = canRequestPackageInstalls(context),
        preferPackageInstallerSession: Boolean = true,
    ): ApkInstallLaunchResult {
        if (!apkFile.exists() || apkFile.length() <= 0L) {
            return ApkInstallLaunchResult.Failed("Downloaded APK file is missing.")
        }
        if (!canInstallPackages) {
            return openUnknownSourcesSettings(context)
        }
        if (preferPackageInstallerSession) {
            val sessionResult = runCatching {
                commitPackageInstallerSession(context, apkFile)
            }
            if (sessionResult.isSuccess) {
                return sessionResult.getOrThrow()
            }
            AppLogger.w(
                "AppUpdateInstaller",
                "PackageInstaller session failed; falling back to ACTION_VIEW intent",
                sessionResult.exceptionOrNull(),
            )
        }
        return try {
            val installIntent = buildInstallApkIntent(context, apkFile)
            context.startActivity(installIntent)
            ApkInstallLaunchResult.InstallerLaunched
        } catch (e: Exception) {
            AppLogger.w("AppUpdateInstaller", "Failed to launch system package installer", e)
            ApkInstallLaunchResult.Failed(e.message ?: "Could not open package installer.")
        }
    }

    internal fun commitPackageInstallerSession(
        context: Context,
        apkFile: File,
    ): ApkInstallLaunchResult {
        val packageInstaller = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apkFile.length())
        }
        var sessionId = -1
        return try {
            sessionId = packageInstaller.createSession(params)
            packageInstaller.openSession(sessionId).use { session ->
                session.openWrite("omnistream_update.apk", 0L, apkFile.length()).use { out ->
                    FileInputStream(apkFile).use { input ->
                        input.copyTo(out)
                    }
                    session.fsync(out)
                }
                val callbackIntent = Intent(context, ApkInstallStatusReceiver::class.java).apply {
                    `package` = context.packageName
                }
                val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                val statusPendingIntent = PendingIntent.getBroadcast(
                    context,
                    sessionId,
                    callbackIntent,
                    pendingFlags,
                )
                session.commit(statusPendingIntent.intentSender)
            }
            ApkInstallLaunchResult.InstallerLaunched
        } catch (e: Exception) {
            if (sessionId != -1) {
                runCatching { packageInstaller.abandonSession(sessionId) }
            }
            throw e
        }
    }

    fun extractInstallerErrorCode(rawStatusMessage: String?): String? {
        if (rawStatusMessage.isNullOrBlank()) return null
        return INSTALL_ERROR_CODE_REGEX.find(rawStatusMessage)?.value
    }

    fun formatPackageInstallerFailure(
        status: Int,
        rawStatusMessage: String?,
    ): String {
        val rawCode = extractInstallerErrorCode(rawStatusMessage)
        return when {
            rawCode == "INSTALL_FAILED_UPDATE_INCOMPATIBLE" ||
                rawCode == "INSTALL_FAILED_SIGNATURE_MISMATCH" ||
                status == PackageInstaller.STATUS_FAILURE_CONFLICT -> {
                "Signature mismatch with installed build — uninstall current version before installing this release (${rawCode ?: "INSTALL_FAILED_UPDATE_INCOMPATIBLE"})."
            }

            rawCode == "INSTALL_FAILED_VERSION_DOWNGRADE" -> {
                "Installed version is already the same or newer than this APK ($rawCode)."
            }

            rawCode == "INSTALL_PARSE_FAILED_NO_CERTIFICATES" ||
                rawCode == "INSTALL_PARSE_FAILED_INCONSISTENT_CERTIFICATES" ||
                rawCode == "INSTALL_PARSE_FAILED_BAD_MANIFEST" -> {
                "APK verification or manifest parsing failed ($rawCode)."
            }

            status == PackageInstaller.STATUS_FAILURE_STORAGE ||
                rawCode == "INSTALL_FAILED_INSUFFICIENT_STORAGE" -> {
                "Insufficient free storage to install update (${rawCode ?: "INSTALL_FAILED_INSUFFICIENT_STORAGE"})."
            }

            status == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ||
                rawCode?.contains("ABI") == true ||
                rawCode?.contains("CPU") == true ||
                rawCode?.contains("SDK") == true -> {
                "APK is incompatible with this device (${rawCode ?: "STATUS_FAILURE_INCOMPATIBLE"})."
            }

            status == PackageInstaller.STATUS_FAILURE_BLOCKED -> {
                "Installation blocked by device or Play Protect settings (${rawCode ?: "STATUS_FAILURE_BLOCKED"})."
            }

            status == PackageInstaller.STATUS_FAILURE_INVALID -> {
                "Downloaded APK package is invalid or corrupted (${rawCode ?: "STATUS_FAILURE_INVALID"})."
            }

            else -> {
                val detail = rawStatusMessage?.trim()?.takeIf { it.isNotEmpty() } ?: "status=$status"
                "Installation failed: $detail"
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun signingPackageInfoFlags(): Long {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            (PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES).toLong()
        } else {
            PackageManager.GET_SIGNATURES.toLong()
        }
    }

    @Suppress("DEPRECATION")
    private fun extractSigningCertDigests(packageInfo: PackageInfo): Set<String> {
        val signatures = mutableListOf<Signature>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            packageInfo.signingInfo?.let { info ->
                val active = if (info.hasMultipleSigners()) {
                    info.apkContentsSigners
                } else {
                    info.signingCertificateHistory ?: info.apkContentsSigners
                }
                active?.forEach { sig -> if (sig != null) signatures.add(sig) }
            }
        }
        if (signatures.isEmpty()) {
            packageInfo.signatures?.forEach { sig ->
                if (sig != null) signatures.add(sig)
            }
        }
        return signatures.mapNotNull { signatureSha256Hex(it) }.toSet()
    }

    private fun signatureSha256Hex(signature: Signature): String? {
        return runCatching {
            val digest = MessageDigest.getInstance("SHA-256").digest(signature.toByteArray())
            digest.joinToString(separator = "") { byte -> "%02x".format(byte) }
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private fun getInstalledPackageInfo(context: Context, flags: Long): PackageInfo? {
        return runCatching {
            val pm = context.packageManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(flags))
            } else {
                pm.getPackageInfo(context.packageName, flags.toInt())
            }
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private fun getArchivePackageInfo(context: Context, archivePath: String, flags: Long): PackageInfo? {
        return runCatching {
            val pm = context.packageManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageArchiveInfo(archivePath, PackageManager.PackageInfoFlags.of(flags))
            } else {
                pm.getPackageArchiveInfo(archivePath, flags.toInt())
            }
        }.getOrNull()
    }
}
