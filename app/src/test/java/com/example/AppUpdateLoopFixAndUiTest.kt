package com.example

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.core.ApkArchiveMetadata
import com.example.core.ApkInstallLaunchResult
import com.example.core.ApkInstallStatusReceiver
import com.example.core.ApkValidationResult
import com.example.core.AppUpdateInfo
import com.example.core.AppUpdateInstaller
import com.example.core.AppUpdateRepository
import com.example.core.AppUpdateUiState
import com.example.core.InstalledAppVersion
import com.example.core.SecretCrypto
import com.example.core.SecureSettingsStore
import com.example.core.SemverComparator
import com.example.ui.components.SettingsAppUpdateCard
import com.example.ui.settings.AboutOmniStreamSubScreen
import com.example.ui.theme.OmniStreamTheme
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppUpdateLoopFixAndUiTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var settingsStore: SecureSettingsStore
    private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()

    private val passThroughCrypto = object : SecretCrypto {
        override fun encrypt(plainText: String): String = "enc:$plainText"
        override fun decrypt(cipherPayload: String): String? =
            cipherPayload.removePrefix("enc:").takeIf { cipherPayload.startsWith("enc:") }
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        settingsStore = SecureSettingsStore(context, crypto = passThroughCrypto)
        File(context.cacheDir, AppUpdateRepository.UPDATES_CACHE_DIR).deleteRecursively()
    }

    @Test
    fun semverComparator_preventsLoopBetweenInstalledAndGithubTags() {
        assertTrue(SemverComparator.isNewerVersion("v1.0.24", "1.0"))
        assertFalse(SemverComparator.isNewerVersion("v1.0.24", "1.0.24"))
        assertEquals(0, SemverComparator.compareVersions("1.0", "1.0.0"))
        assertEquals(0, SemverComparator.compareVersions("v1.0.25", "1.0.25"))
        assertTrue(SemverComparator.isNewerVersion("1.0.10", "1.0.9"))
        assertFalse(SemverComparator.isNewerVersion("1.0.9", "1.0.10"))

        val installed = InstalledAppVersion("1.0.24", 10024L)
        assertFalse(SemverComparator.isNewerRelease("v1.0.24", installed, remoteBuildCode = 10024L))
        assertTrue(SemverComparator.isNewerRelease("v1.0.24", installed, remoteBuildCode = 10025L))
        assertTrue(SemverComparator.isNewerRelease("v1.0.25", installed, remoteBuildCode = null))
    }

    @Test
    fun apkValidator_rejectsCorruptFile_wrongPackage_andSameOrLowerVersionMismatch() {
        val updatesDir = File(context.cacheDir, AppUpdateRepository.UPDATES_CACHE_DIR).apply { mkdirs() }
        val installed = InstalledAppVersion("1.0.24", 10024L)

        // 1. HTML / non-PK garbage
        val corruptHtml = File(updatesDir, "corrupt.apk").apply {
            writeText("<html><body>Rate Limited</body></html>")
        }
        val corruptRes = AppUpdateInstaller.validateDownloadedApk(context, corruptHtml, installed)
        assertTrue(corruptRes is ApkValidationResult.Invalid)

        // 2. Valid PK header but wrong package name
        val validPkFile = File(updatesDir, "omnistream-v1.0.25.apk").apply {
            writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04) + ByteArray(64))
        }
        val wrongPkgRes = AppUpdateInstaller.validateDownloadedApk(
            context = context,
            apkFile = validPkFile,
            installedVersion = installed,
            archiveInspector = { ApkArchiveMetadata("com.malicious.clone", "1.0.25", 10025L) },
        )
        assertTrue(wrongPkgRes is ApkValidationResult.Invalid)
        assertTrue((wrongPkgRes as ApkValidationResult.Invalid).reason.contains("does not match"))

        // 3. Version mismatch (e.g. CI forgot to pass -PversionName so APK still reports 1.0)
        val mismatchRes = AppUpdateInstaller.validateDownloadedApk(
            context = context,
            apkFile = validPkFile,
            installedVersion = installed,
            archiveInspector = { ApkArchiveMetadata(context.packageName, "1.0", 1L) },
        )
        assertTrue(mismatchRes is ApkValidationResult.Invalid)
        assertTrue((mismatchRes as ApkValidationResult.Invalid).reason.contains("mismatch"))

        // 4. Same version + same build code rejected
        val sameBuildRes = AppUpdateInstaller.validateDownloadedApk(
            context = context,
            apkFile = validPkFile,
            installedVersion = installed,
            archiveInspector = { ApkArchiveMetadata(context.packageName, "1.0.24", 10024L) },
        )
        assertTrue(sameBuildRes is ApkValidationResult.Invalid)

        // 5. Newer version + matching package accepted
        val okRes = AppUpdateInstaller.validateDownloadedApk(
            context = context,
            apkFile = validPkFile,
            installedVersion = installed,
            archiveInspector = { ApkArchiveMetadata(context.packageName, "1.0.25", 10025L) },
        )
        assertTrue(okRes is ApkValidationResult.Valid)
    }

    @Test
    fun repository_handlesPermissionRequired_onResumeRecovery_andDownloadCancellation() = runBlocking {
        val validPayload = byteArrayOf(0x50, 0x4B, 0x03, 0x04) + ByteArray(1024) { 0x42 }
        var allowInstallPermission = false
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                if (url.endsWith(".apk")) {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(validPayload.toResponseBody("application/vnd.android.package-archive".toMediaType()))
                        .build()
                } else {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(404)
                        .message("Not Found")
                        .body("{}".toResponseBody("application/json".toMediaType()))
                        .build()
                }
            }
            .build()

        val repo = AppUpdateRepository(
            context = context,
            httpClient = client,
            moshi = moshi,
            settingsStore = settingsStore,
            currentVersionProvider = { "1.0.24" },
            currentVersionCodeProvider = { 10024L },
            archiveInspector = { ApkArchiveMetadata(context.packageName, "1.0.25", 10025L) },
            canInstallPackagesProvider = { allowInstallPermission },
        )

        val updateInfo = AppUpdateInfo(
            tagName = "v1.0.25",
            normalizedVersion = "1.0.25",
            title = "OmniStream v1.0.25",
            releaseNotes = "- Fixed update loop\n- Added APK verification",
            apkDownloadUrl = "https://github.com/Darshankale07/Omnistream-2/releases/download/v1.0.25/app-release.apk",
            apkFileName = "app-release.apk",
            apkSizeBytes = validPayload.size.toLong(),
            htmlUrl = "https://github.com/Darshankale07/Omnistream-2/releases/tag/v1.0.25",
            publishedAt = "2026-12-17T00:00:00Z",
        )

        // When install unknown apps permission is false -> PermissionRequired
        val downloadState = repo.downloadUpdateApk(updateInfo)
        assertTrue(downloadState is AppUpdateUiState.PermissionRequired)
        val cachedApk = (downloadState as AppUpdateUiState.PermissionRequired).apkFile
        assertTrue(cachedApk.exists())
        assertEquals("omnistream-v1.0.25.apk", cachedApk.name)

        // Before user grants permission -> ON_RESUME stays PermissionRequired
        assertNull(repo.onResumeCheckInstallPermission())

        // After user grants permission -> ON_RESUME transitions to ReadyToInstall without re-downloading
        allowInstallPermission = true
        val ready = repo.onResumeCheckInstallPermission()
        assertNotNull(ready)
        assertEquals(cachedApk, ready?.apkFile)
        assertTrue(repo.state.value is AppUpdateUiState.ReadyToInstall)

        // Cancellation test with a slow streaming response
        val startedReadingLatch = CountDownLatch(1)
        val streamClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val chunk = byteArrayOf(0x50, 0x4B, 0x03, 0x04) + ByteArray(65536)
                val backingBuffer = Buffer().write(chunk)
                val slowBody = object : okhttp3.ResponseBody() {
                    override fun contentType() = "application/vnd.android.package-archive".toMediaType()
                    override fun contentLength() = 10_000_000L
                    override fun source() = object : ForwardingSource(backingBuffer) {
                        override fun read(sink: Buffer, byteCount: Long): Long {
                            startedReadingLatch.countDown()
                            Thread.sleep(200L)
                            return super.read(sink, minOf(byteCount, 1024L))
                        }
                    }.buffer()
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(slowBody)
                    .build()
            }
            .build()

        val cancelRepo = AppUpdateRepository(
            context = context,
            httpClient = streamClient,
            moshi = moshi,
            settingsStore = settingsStore,
            currentVersionProvider = { "1.0.24" },
            currentVersionCodeProvider = { 10024L },
            archiveInspector = { ApkArchiveMetadata(context.packageName, "1.0.25", 10025L) },
            canInstallPackagesProvider = { true },
        )

        val dlJob = launch(Dispatchers.Default) { cancelRepo.downloadUpdateApk(updateInfo) }
        assertTrue(startedReadingLatch.await(5, TimeUnit.SECONDS))
        delay(50L)
        cancelRepo.cancelDownload()
        dlJob.join()

        assertTrue(cancelRepo.state.value is AppUpdateUiState.Available)
        val partFile = File(context.cacheDir, "${AppUpdateRepository.UPDATES_CACHE_DIR}/omnistream-v1.0.25.apk.part")
        assertFalse(partFile.exists())
    }

    @Test
    fun cleanupStaleCachedApks_deletesSupersededAndCorruptApksOnly() {
        val updatesDir = File(context.cacheDir, AppUpdateRepository.UPDATES_CACHE_DIR).apply { mkdirs() }
        val oldApk = File(updatesDir, "omnistream-v1.0.24.apk").apply {
            writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04) + ByteArray(32))
        }
        val newerApk = File(updatesDir, "omnistream-v1.0.26.apk").apply {
            writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04) + ByteArray(32))
        }
        val leftoverPart = File(updatesDir, "omnistream-v1.0.25.apk.part").apply { writeText("partial") }

        val deleted = AppUpdateInstaller.cleanupStaleCachedApks(
            context = context,
            installedVersion = InstalledAppVersion("1.0.25", 10025L),
            archiveInspector = { file ->
                when (file.name) {
                    oldApk.name -> ApkArchiveMetadata(context.packageName, "1.0.24", 10024L)
                    newerApk.name -> ApkArchiveMetadata(context.packageName, "1.0.26", 10026L)
                    else -> null
                }
            },
        )

        assertEquals(2, deleted)
        assertFalse(oldApk.exists())
        assertFalse(leftoverPart.exists())
        assertTrue(newerApk.exists())
    }

    @Test
    fun aboutScreenAndUpdateCard_renderOmniStreamBrandingAndAllStates() {
        val updateInfo = AppUpdateInfo(
            tagName = "v1.0.25",
            normalizedVersion = "1.0.25",
            title = "OmniStream v1.0.25",
            releaseNotes = "Line 1: Fixed version loop\nLine 2: Added APK validation\nLine 3: Midnight Glass updater",
            apkDownloadUrl = "https://github.com/Darshankale07/Omnistream-2/releases/download/v1.0.25/app-release.apk",
            apkFileName = "app-release.apk",
            apkSizeBytes = 24L * 1024L * 1024L,
            htmlUrl = "https://github.com/Darshankale07/Omnistream-2/releases/tag/v1.0.25",
            publishedAt = "2026-12-17T00:00:00Z",
        )
        val installed = InstalledAppVersion("1.0.24", 10024L)
        var currentState: AppUpdateUiState by mutableStateOf(AppUpdateUiState.UpToDate("1.0.24", 10024L))
        var cancelClicks = 0
        var retryClicks = 0

        composeTestRule.setContent {
            OmniStreamTheme {
                AboutOmniStreamSubScreen(
                    updateState = currentState,
                    installedVersion = installed,
                    onCheckForUpdates = { retryClicks++ },
                    onUpdateNow = { retryClicks++ },
                    onCancelDownload = { cancelClicks++ },
                )
            }
        }

        composeTestRule.onNodeWithText("OmniStream").assertIsDisplayed()
        composeTestRule.onNodeWithText("Version 1.0.24 (Build 10024)").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_up_to_date_pill").assertIsDisplayed()

        // Available + expandable What's New
        composeTestRule.runOnUiThread {
            currentState = AppUpdateUiState.Available(updateInfo)
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("v1.0.24 → v1.0.25").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_update_whats_new_toggle").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_update_whats_new_body", useUnmergedTree = true).assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_update_now_button").performScrollTo().assertIsDisplayed()

        // Downloading + Cancel
        composeTestRule.runOnUiThread {
            currentState = AppUpdateUiState.Downloading(
                update = updateInfo,
                progress = 0.5f,
                downloadedBytes = 12L * 1024L * 1024L,
                totalBytes = 24L * 1024L * 1024L,
            )
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_download_bytes_text").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_cancel_download_button").performScrollTo().performClick()
        assertEquals(1, cancelClicks)

        // PermissionRequired
        composeTestRule.runOnUiThread {
            currentState = AppUpdateUiState.PermissionRequired(updateInfo, File(context.cacheDir, "test.apk"))
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_allow_install_permission_button").performScrollTo().assertIsDisplayed()

        // Error + Retry + Open on GitHub
        composeTestRule.runOnUiThread {
            currentState = AppUpdateUiState.Error("APK verification failed.", updateInfo)
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_update_error_text").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_retry_update_button").performScrollTo().performClick()
        assertEquals(1, retryClicks)
        composeTestRule.onNodeWithTag("settings_open_github_release_button").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun apkValidator_checksSigningCertificates_rejectsMismatchAndUnsigned() {
        val updatesDir = File(context.cacheDir, AppUpdateRepository.UPDATES_CACHE_DIR).apply { mkdirs() }
        val apkFile = File(updatesDir, "omnistream-v1.0.25.apk").apply {
            writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04) + ByteArray(64))
        }
        val installed = InstalledAppVersion("1.0.24", 10024L)
        val installedCerts = setOf("abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789")

        // Unsigned archive when installed certs exist -> INSTALL_PARSE_FAILED_NO_CERTIFICATES
        val unsignedRes = AppUpdateInstaller.validateDownloadedApk(
            context = context,
            apkFile = apkFile,
            installedVersion = installed,
            archiveInspector = {
                ApkArchiveMetadata(
                    packageName = context.packageName,
                    versionName = "1.0.25",
                    versionCode = 10025L,
                    signingCertSha256Digests = emptySet(),
                )
            },
            installedCertDigestsProvider = { installedCerts },
        )
        assertTrue(unsignedRes is ApkValidationResult.Invalid)
        assertTrue(
            (unsignedRes as ApkValidationResult.Invalid).reason
                .contains("INSTALL_PARSE_FAILED_NO_CERTIFICATES"),
        )

        // Mismatched cert -> INSTALL_FAILED_UPDATE_INCOMPATIBLE
        val mismatchRes = AppUpdateInstaller.validateDownloadedApk(
            context = context,
            apkFile = apkFile,
            installedVersion = installed,
            archiveInspector = {
                ApkArchiveMetadata(
                    packageName = context.packageName,
                    versionName = "1.0.25",
                    versionCode = 10025L,
                    signingCertSha256Digests = setOf("9999999999999999999999999999999999999999999999999999999999999999"),
                )
            },
            installedCertDigestsProvider = { installedCerts },
        )
        assertTrue(mismatchRes is ApkValidationResult.Invalid)
        val mismatchMsg = (mismatchRes as ApkValidationResult.Invalid).reason
        assertTrue(mismatchMsg.contains("Signature mismatch with installed build"))
        assertTrue(mismatchMsg.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE"))

        // Matching cert -> Valid
        val matchRes = AppUpdateInstaller.validateDownloadedApk(
            context = context,
            apkFile = apkFile,
            installedVersion = installed,
            archiveInspector = {
                ApkArchiveMetadata(
                    packageName = context.packageName,
                    versionName = "1.0.25",
                    versionCode = 10025L,
                    signingCertSha256Digests = installedCerts,
                )
            },
            installedCertDigestsProvider = { installedCerts },
        )
        assertTrue(matchRes is ApkValidationResult.Valid)
    }

    @Test
    fun packageInstallerFailures_surfaceExactErrorCodesInRepositoryAndCardUi(): Unit = runBlocking {
        // 1. Verify error formatter maps Android PackageInstaller codes cleanly
        val conflictMsg = AppUpdateInstaller.formatPackageInstallerFailure(
            status = PackageInstaller.STATUS_FAILURE_CONFLICT,
            rawStatusMessage = "INSTALL_FAILED_UPDATE_INCOMPATIBLE: Package signatures do not match previously installed version",
        )
        assertTrue(conflictMsg.contains("Signature mismatch"))
        assertTrue(conflictMsg.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE"))

        val downgradeMsg = AppUpdateInstaller.formatPackageInstallerFailure(
            status = PackageInstaller.STATUS_FAILURE_INVALID,
            rawStatusMessage = "INSTALL_FAILED_VERSION_DOWNGRADE",
        )
        assertTrue(downgradeMsg.contains("INSTALL_FAILED_VERSION_DOWNGRADE"))

        val storageMsg = AppUpdateInstaller.formatPackageInstallerFailure(
            status = PackageInstaller.STATUS_FAILURE_STORAGE,
            rawStatusMessage = null,
        )
        assertTrue(storageMsg.contains("INSTALL_FAILED_INSUFFICIENT_STORAGE"))

        // 2. Verify ApkInstallStatusReceiver broadcasts emit into AppUpdateRepository state
        val repo = AppUpdateRepository(
            context = context,
            httpClient = OkHttpClient(),
            moshi = moshi,
            settingsStore = settingsStore,
            currentVersionProvider = { "1.0.24" },
            currentVersionCodeProvider = { 10024L },
            installedCertDigestsProvider = { emptySet() },
        )
        val bindJob = Job()
        val eventScope = CoroutineScope(Dispatchers.Unconfined + bindJob)
        try {
            repo.bindInstallSessionEvents(eventScope)

            val receiver = ApkInstallStatusReceiver()
            val failIntent = Intent(context, ApkInstallStatusReceiver::class.java).apply {
                putExtra(PackageInstaller.EXTRA_SESSION_ID, 42)
                putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE_CONFLICT)
                putExtra(
                    PackageInstaller.EXTRA_STATUS_MESSAGE,
                    "INSTALL_FAILED_UPDATE_INCOMPATIBLE: Signatures do not match",
                )
            }
            receiver.onReceive(context, failIntent)
            delay(50L)
        } finally {
            bindJob.cancel()
        }

        val currentError = repo.state.value
        assertTrue(currentError is AppUpdateUiState.Error)
        val surfacedMessage = (currentError as AppUpdateUiState.Error).message
        assertTrue(surfacedMessage.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE"))

        // 3. Verify installDownloadedApk rejects mismatched cert directly before launching installer
        val updatesDir = File(context.cacheDir, AppUpdateRepository.UPDATES_CACHE_DIR).apply { mkdirs() }
        val mismatchedApk = File(updatesDir, "omnistream-v1.0.25.apk").apply {
            writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04) + ByteArray(64))
        }
        val mismatchRepo = AppUpdateRepository(
            context = context,
            httpClient = OkHttpClient(),
            moshi = moshi,
            settingsStore = settingsStore,
            currentVersionProvider = { "1.0.24" },
            currentVersionCodeProvider = { 10024L },
            archiveInspector = {
                ApkArchiveMetadata(
                    packageName = context.packageName,
                    versionName = "1.0.25",
                    versionCode = 10025L,
                    signingCertSha256Digests = setOf("1111"),
                )
            },
            installedCertDigestsProvider = { setOf("2222") },
        )
        val installRes = mismatchRepo.installDownloadedApk(mismatchedApk)
        assertTrue(installRes is ApkInstallLaunchResult.Failed)
        assertTrue((installRes as ApkInstallLaunchResult.Failed).reason.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE"))
        assertTrue(mismatchRepo.state.value is AppUpdateUiState.Error)

        // 4. Verify surfaced error message renders cleanly inside SettingsAppUpdateCard
        composeTestRule.setContent {
            OmniStreamTheme {
                SettingsAppUpdateCard(
                    updateState = currentError,
                    installedVersion = InstalledAppVersion("1.0.24", 10024L),
                    onCheckForUpdates = {},
                    onUpdateNow = {},
                    onInstallApk = {},
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_update_error_text").assertIsDisplayed()
        composeTestRule.onNodeWithText(surfacedMessage).assertIsDisplayed()
    }
}
