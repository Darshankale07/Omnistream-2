package com.example.core

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import com.example.BuildConfig
import java.io.File
import java.io.FileInputStream

data class InstalledAppVersion(
    val versionName: String,
    val versionCode: Long,
)

data class ApkArchiveMetadata(
    val packageName: String?,
    val versionName: String?,
    val versionCode: Long,
)

sealed interface ApkValidationResult {
    data class Valid(val archiveMetadata: ApkArchiveMetadata) : ApkValidationResult
    data class Invalid(val reason: String) : ApkValidationResult
}

/**
 * Handles installed-version lookup, APK archive integrity/version verification,
 * Android 8+ "Install unknown apps" permission checks, FileProvider intents,
 * and startup cleanup of superseded cached APK files.
 */
object AppUpdateInstaller {

    const val APK_MIME_TYPE = "application/vnd.android.package-archive"
    private val ZIP_LOCAL_FILE_MAGIC = byteArrayOf(0x50, 0x4B, 0x03, 0x04)

    fun resolveInstalledVersion(context: Context): InstalledAppVersion {
        val packageInfo = getInstalledPackageInfo(context)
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

    fun inspectApkArchive(context: Context, apkFile: File): ApkArchiveMetadata? {
        if (!apkFile.exists() || !apkFile.isFile) return null
        val archiveInfo = getArchivePackageInfo(context, apkFile.absolutePath) ?: return null
        return ApkArchiveMetadata(
            packageName = archiveInfo.packageName,
            versionName = archiveInfo.versionName,
            versionCode = PackageInfoCompat.getLongVersionCode(archiveInfo),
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
                    "Downloaded APK reports v$archiveVer (Build ${archive.versionCode}); build version mismatch.",
                )
            }
            if (cmp == 0 && archive.versionCode <= 0L) {
                return ApkValidationResult.Invalid(
                    "Downloaded APK reports v$archiveVer; build version mismatch.",
                )
            }
        } else if (archive.versionCode > 0L && archive.versionCode <= installedVersion.versionCode) {
            return ApkValidationResult.Invalid(
                "Downloaded APK reports Build ${archive.versionCode}; build version mismatch.",
            )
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
    ): ApkInstallLaunchResult {
        if (!apkFile.exists() || apkFile.length() <= 0L) {
            return ApkInstallLaunchResult.Failed("Downloaded APK file is missing.")
        }
        if (!canInstallPackages) {
            return openUnknownSourcesSettings(context)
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

    @Suppress("DEPRECATION")
    private fun getInstalledPackageInfo(context: Context): PackageInfo? {
        return runCatching {
            val pm = context.packageManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0L))
            } else {
                pm.getPackageInfo(context.packageName, 0)
            }
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private fun getArchivePackageInfo(context: Context, archivePath: String): PackageInfo? {
        return runCatching {
            val pm = context.packageManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageArchiveInfo(archivePath, PackageManager.PackageInfoFlags.of(0L))
            } else {
                pm.getPackageArchiveInfo(archivePath, 0)
            }
        }.getOrNull()
    }
}
