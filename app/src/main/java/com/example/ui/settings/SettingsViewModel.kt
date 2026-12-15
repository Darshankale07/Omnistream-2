package com.example.ui.settings

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.anime.data.remote.config.ProviderConfigSource
import com.example.anime.data.remote.provider.AnivexaStreamProvider
import com.example.anime.data.remote.provider.MiruroStreamProvider
import com.example.anime.domain.model.ProviderHealthResult
import com.example.core.ApkInstallLaunchResult
import com.example.core.AppContainer
import com.example.core.AppUpdateInfo
import com.example.core.AppUpdateUiState
import com.example.core.DebridServiceType
import com.example.core.MobileDataSaverPolicy
import com.example.core.SecureSettingsStore
import com.example.core.TraktDeviceCodeSession
import com.example.core.TraktTokenPollResult
import com.example.core.UrlSecurity
import com.example.data.remote.DohProviderOption
import com.example.data.remote.provider.DirectEmbedMovieSeriesExtractor
import com.example.data.remote.provider.HindiAnimeSiteExtractor
import com.example.data.remote.provider.HindiMovieSiteExtractor
import com.example.data.remote.provider.OnDeviceAnimeMirrorProvider
import com.example.data.remote.provider.ProviderHealthReport
import com.example.data.remote.provider.StreamContentFilter
import com.example.data.remote.provider.StreamResolutionDiagnosticReport
import com.example.data.remote.provider.StremioAddonProvider
import com.example.data.remote.provider.jsplugin.JsPluginRepoStatus
import com.example.data.remote.provider.jsplugin.LoadedJsPluginInfo
import com.example.domain.model.AudioLanguagePreference
import com.example.domain.model.SubtitleLanguagePreference
import com.example.ui.player.SubtitleBgOpacityOption
import com.example.ui.player.SubtitleColorOption
import com.example.ui.player.SubtitleSizeOption
import com.example.ui.player.SubtitleStylePreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ProviderTestUiState(
    val isTesting: Boolean = false,
    val result: ProviderHealthResult? = null,
)

data class AdvancedProviderOverridesState(
    val tmdbProxyOverrideUrl: String = "",
    val enrichmentProxyOverrideUrl: String = "",
    val moviesAndTvOverrideUrl: String = "",
    val anivexaOverrideUrl: String = "",
    val miruroOverrideUrl: String = "",
    val activeTmdbProxyUrl: String = "",
    val activeEnrichmentProxyUrl: String = "",
    val activeMoviesAndTvUrl: String = "",
    val activeAnivexaUrl: String = "",
    val activeMiruroUrl: String = "",
    val configSource: ProviderConfigSource = ProviderConfigSource.COMPILED_DEFAULT,
    val userStremioAddonUrls: List<String> = emptyList(),
    val remoteStremioAddonUrls: List<String> = emptyList(),
    val isValidatingStremioAddon: Boolean = false,
)

data class ProviderHealthUiState(
    val report: ProviderHealthReport? = null,
    val streamResolutionReport: StreamResolutionDiagnosticReport? = null,
    val isRunningCheck: Boolean = false,
    val isRunningStreamTest: Boolean = false,
    val isRefreshingConfig: Boolean = false,
    val providersConfigUrlOverride: String = "",
    val activeProvidersConfigUrl: String = "",
    val configSource: ProviderConfigSource = ProviderConfigSource.BUNDLED_ASSET,
    val schemaVersion: Int = 1,
    val updatedAt: String = "",
    val lastSyncedAtMs: Long = 0L,
    val activeAddonCount: Int = 0,
    val blockedRuleCount: Int = 0,
    val jsPluginRepos: List<JsPluginRepoStatus> = emptyList(),
    val jsPlugins: List<LoadedJsPluginInfo> = emptyList(),
    val isAddingJsPluginRepo: Boolean = false,
)

data class SettingsUiState(
    val preferredAudioLanguage: AudioLanguagePreference = AudioLanguagePreference.HINDI,
    val preferredSubtitleLanguage: SubtitleLanguagePreference = SubtitleLanguagePreference.ENGLISH,
    val subtitleStyle: SubtitleStylePreferences = SubtitleStylePreferences(),
    val autoplayNextEpisode: Boolean = true,
    val skipIntroEnabled: Boolean = true,
    val autoSkipIntrosAndRecaps: Boolean = false,
    val mobileDataSaverEnabled: Boolean = false,
    val mobileDataSaverMaxQuality: Int = MobileDataSaverPolicy.DEFAULT_CAP_HEIGHT,
    val appUpdateState: AppUpdateUiState = AppUpdateUiState.Idle,
    val watchRegion: String = SecureSettingsStore.DEFAULT_WATCH_REGION,
    val defaultVideoQuality: String = "Auto",
    val amoledPureBlack: Boolean = false,
    val parentalLockEnabled: Boolean = false,
    val hasParentalPin: Boolean = false,
    val defaultEqPreset: String = "FLAT",
    val hasTmdbKey: Boolean = false,
    val hasFanartKey: Boolean = false,
    val hasOpenSubtitlesKey: Boolean = false,
    val isTraktConnected: Boolean = false,
    val traktDeviceSession: TraktDeviceCodeSession? = null,
    val customM3uPlaylistUrls: List<String> = emptyList(),
    val dohProvider: DohProviderOption = DohProviderOption.CLOUDFLARE,
    val configuredDebridServices: Set<DebridServiceType> = emptySet(),
    val advancedProviders: AdvancedProviderOverridesState = AdvancedProviderOverridesState(),
    val providerHealth: ProviderHealthUiState = ProviderHealthUiState(),
    val anivexaTest: ProviderTestUiState = ProviderTestUiState(),
    val miruroTest: ProviderTestUiState = ProviderTestUiState(),
    val cachedItemCount: Int = 0,
    val watchlistCount: Int = 0,
    val historyCount: Int = 0,
    val wifiOnlyDownloads: Boolean = true,
    val downloadCount: Int = 0,
    val downloadBytes: Long = 0L,
    val availableStorageBytes: Long = 0L,
)

class SettingsViewModel(
    private val container: AppContainer,
) : ViewModel() {

    private val advancedProvidersFlow = MutableStateFlow(AdvancedProviderOverridesState())
    private val providerHealthFlow = MutableStateFlow(ProviderHealthUiState())
    private val providerTestsFlow = MutableStateFlow(ProviderTestUiState() to ProviderTestUiState())
    private val traktDeviceSessionFlow = MutableStateFlow<TraktDeviceCodeSession?>(null)

    init {
        refreshAdvancedProviderState()
    }

    private fun refreshAdvancedProviderState() {
        viewModelScope.launch {
            val tmdbProxyOverride = container.settingsStore.getTmdbProxyBaseUrlOverride().orEmpty()
            val enrichmentProxyOverride = container.settingsStore.getEnrichmentProxyBaseUrlOverride().orEmpty()
            val moviesAndTvOverride = container.settingsStore.getMoviesAndTvPrimaryUrlOverride().orEmpty()
            val anivexaOverride = container.settingsStore.getAnivexaBaseUrlOverride().orEmpty()
            val miruroOverride = container.settingsStore.getMiruroBaseUrlOverride().orEmpty()
            val configUrlOverride = container.settingsStore.getProvidersConfigUrlOverride().orEmpty()
            val userStremioAddons = container.settingsStore.getStremioAddonManifestUrls()
            val resolved = container.remoteProviderConfigRepository.getResolvedConfig()
            val remoteStremioAddons = resolved.stremioAddons
                .map { it.baseUrl }
                .filterNot { remote -> userStremioAddons.any { it.equals(remote, ignoreCase = true) } }
            advancedProvidersFlow.value = AdvancedProviderOverridesState(
                tmdbProxyOverrideUrl = tmdbProxyOverride,
                enrichmentProxyOverrideUrl = enrichmentProxyOverride,
                moviesAndTvOverrideUrl = moviesAndTvOverride,
                anivexaOverrideUrl = anivexaOverride,
                miruroOverrideUrl = miruroOverride,
                activeTmdbProxyUrl = resolved.tmdbProxyBaseUrl,
                activeEnrichmentProxyUrl = resolved.enrichmentProxyBaseUrl.orEmpty(),
                activeMoviesAndTvUrl = resolved.moviesAndTvPrimaryBaseUrl.orEmpty(),
                activeAnivexaUrl = resolved.primaryBaseUrl,
                activeMiruroUrl = resolved.fallbackBaseUrl,
                configSource = resolved.source,
                userStremioAddonUrls = userStremioAddons,
                remoteStremioAddonUrls = remoteStremioAddons,
            )
            val pluginCatalog = runCatching {
                container.jsPluginRepository.loadCatalog(forceRefresh = false)
            }.getOrNull()
            providerHealthFlow.update { current ->
                current.copy(
                    providersConfigUrlOverride = configUrlOverride,
                    activeProvidersConfigUrl = resolved.activeConfigUrl,
                    configSource = resolved.source,
                    schemaVersion = resolved.schemaVersion,
                    updatedAt = resolved.updatedAt,
                    lastSyncedAtMs = resolved.fetchedAtMs,
                    activeAddonCount = resolved.stremioAddons.size,
                    blockedRuleCount = resolved.filters.blockedAddonIds.size +
                        resolved.filters.blockedHostKeywords.size +
                        resolved.filters.blockedTitleKeywords.size,
                    jsPluginRepos = pluginCatalog?.repositories ?: current.jsPluginRepos,
                    jsPlugins = pluginCatalog?.plugins ?: current.jsPlugins,
                )
            }
        }
    }

    private val countsFlow = combine(
        container.catalogRepository.observeCachedItemCount(),
        container.libraryRepository.observeWatchlistCount(),
        container.libraryRepository.observeHistoryCount(),
        container.offlineDownloadRepository.observeAllDownloads(),
        container.offlineDownloadRepository.observeTotalBytes(),
    ) { cached, watchlist, history, downloads, dlBytes ->
        SettingsCountsSnapshot(
            cached = cached,
            watchlist = watchlist,
            history = history,
            downloadCount = downloads.size,
            downloadBytes = dlBytes,
            availableStorageBytes = container.offlineDownloadRepository.getAvailableStorageBytes(),
        )
    }

    private val preferencesFlow = combine(
        container.settingsStore.preferredAudioLanguage,
        container.settingsStore.preferredSubtitleLanguage,
        container.settingsStore.watchRegion,
        container.settingsStore.hasTmdbKey,
        container.settingsStore.wifiOnlyDownloads,
    ) { audioLang, subLang, region, hasKey, wifiOnly ->
        SettingsPrefsSnapshot(audioLang, subLang, region, hasKey, wifiOnly)
    }

    private val playbackSubPrefsFlow = combine(
        container.settingsStore.subtitleStyle,
        container.settingsStore.autoplayNextEpisode,
        container.settingsStore.skipIntroEnabled,
        container.settingsStore.autoSkipIntrosAndRecaps,
        combine(
            container.settingsStore.mobileDataSaverEnabled,
            container.settingsStore.mobileDataSaverMaxQuality,
            container.appUpdateRepository.state,
        ) { saverEnabled, saverCap, updateState -> Triple(saverEnabled, saverCap, updateState) },
    ) { subStyle, autoplayNext, skipIntro, autoSkip, (saverEnabled, saverCap, updateState) ->
        PlaybackSubPrefsSnapshot(
            subtitleStyle = subStyle,
            autoplayNext = autoplayNext,
            skipIntro = skipIntro,
            autoSkipIntrosAndRecaps = autoSkip,
            mobileDataSaverEnabled = saverEnabled,
            mobileDataSaverMaxQuality = saverCap,
            appUpdateState = updateState,
        )
    }

    private val consumerPrefsFlow = combine(
        container.settingsStore.amoledPureBlack,
        container.settingsStore.defaultVideoQuality,
        container.settingsStore.parentalLockEnabled,
        container.settingsStore.hasParentalPin,
        container.settingsStore.defaultEqPreset,
    ) { amoled, quality, parentalOn, hasPin, eqPreset ->
        ConsumerPrefsSnapshot(amoled, quality, parentalOn, hasPin, eqPreset)
    }

    private val extendedAdvancedFlow = combine(
        container.settingsStore.dohProvider,
        container.settingsStore.configuredDebridServices,
        container.settingsStore.hasFanartKey,
        container.settingsStore.hasOpenSubtitlesKey,
        combine(
            container.settingsStore.isTraktConnected,
            traktDeviceSessionFlow,
            container.settingsStore.customM3uPlaylistUrls,
        ) { traktConnected, traktSession, m3uUrls -> Triple(traktConnected, traktSession, m3uUrls) },
    ) { doh, debrid, hasFanart, hasOpenSubs, (traktConnected, traktSession, m3uUrls) ->
        ExtendedAdvancedSnapshot(
            doh = doh,
            debrid = debrid,
            hasFanart = hasFanart,
            hasOpenSubs = hasOpenSubs,
            traktConnected = traktConnected,
            traktSession = traktSession,
            m3uUrls = m3uUrls,
        )
    }

    val uiState: StateFlow<SettingsUiState> = combine(
        combine(preferencesFlow, consumerPrefsFlow, playbackSubPrefsFlow) { p, c, ps -> Triple(p, c, ps) },
        extendedAdvancedFlow,
        combine(advancedProvidersFlow, providerHealthFlow) { adv, health -> adv to health },
        providerTestsFlow,
        countsFlow,
    ) { (prefs, consumer, playbackSub), extAdv, (advanced, health), tests, counts ->
        SettingsUiState(
            preferredAudioLanguage = prefs.audioLang,
            preferredSubtitleLanguage = prefs.subLang,
            subtitleStyle = playbackSub.subtitleStyle,
            autoplayNextEpisode = playbackSub.autoplayNext,
            skipIntroEnabled = playbackSub.skipIntro,
            autoSkipIntrosAndRecaps = playbackSub.autoSkipIntrosAndRecaps,
            mobileDataSaverEnabled = playbackSub.mobileDataSaverEnabled,
            mobileDataSaverMaxQuality = playbackSub.mobileDataSaverMaxQuality,
            appUpdateState = playbackSub.appUpdateState,
            watchRegion = prefs.region,
            defaultVideoQuality = consumer.quality,
            amoledPureBlack = consumer.amoled,
            parentalLockEnabled = consumer.parentalOn,
            hasParentalPin = consumer.hasPin,
            defaultEqPreset = consumer.eqPreset,
            hasTmdbKey = prefs.hasKey,
            hasFanartKey = extAdv.hasFanart,
            hasOpenSubtitlesKey = extAdv.hasOpenSubs,
            isTraktConnected = extAdv.traktConnected,
            traktDeviceSession = extAdv.traktSession,
            customM3uPlaylistUrls = extAdv.m3uUrls,
            dohProvider = extAdv.doh,
            configuredDebridServices = extAdv.debrid,
            advancedProviders = advanced,
            providerHealth = health,
            anivexaTest = tests.first,
            miruroTest = tests.second,
            cachedItemCount = counts.cached,
            watchlistCount = counts.watchlist,
            historyCount = counts.history,
            wifiOnlyDownloads = prefs.wifiOnly,
            downloadCount = counts.downloadCount,
            downloadBytes = counts.downloadBytes,
            availableStorageBytes = counts.availableStorageBytes,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = SettingsUiState(),
    )

    // --- Level 1 Everyday Consumer Preferences ---

    fun setAmoledPureBlack(enabled: Boolean) {
        viewModelScope.launch { container.settingsStore.setAmoledPureBlack(enabled) }
    }

    fun setDefaultVideoQuality(quality: String) {
        viewModelScope.launch { container.settingsStore.setDefaultVideoQuality(quality) }
    }

    fun setAutoplayNextEpisode(enabled: Boolean) {
        viewModelScope.launch { container.settingsStore.setAutoplayNextEpisode(enabled) }
    }

    fun setSkipIntroEnabled(enabled: Boolean) {
        viewModelScope.launch { container.settingsStore.setSkipIntroEnabled(enabled) }
    }

    fun setAutoSkipIntrosAndRecaps(enabled: Boolean) {
        viewModelScope.launch { container.settingsStore.setAutoSkipIntrosAndRecaps(enabled) }
    }

    fun setMobileDataSaverEnabled(enabled: Boolean) {
        viewModelScope.launch { container.settingsStore.setMobileDataSaverEnabled(enabled) }
    }

    fun setMobileDataSaverMaxQuality(maxHeight: Int) {
        viewModelScope.launch { container.settingsStore.setMobileDataSaverMaxQuality(maxHeight) }
    }

    fun checkForAppUpdates(onMessage: (String) -> Unit) {
        viewModelScope.launch {
            when (val res = container.appUpdateRepository.checkForUpdate(force = true)) {
                is AppUpdateUiState.Available -> onMessage("Update available: ${res.update.tagName}")
                is AppUpdateUiState.UpToDate -> onMessage("You are on the latest version (v${res.currentVersion}).")
                is AppUpdateUiState.Error -> onMessage(res.message)
                else -> Unit
            }
        }
    }

    fun downloadAppUpdate(info: AppUpdateInfo, onMessage: (String) -> Unit) {
        viewModelScope.launch {
            when (val res = container.appUpdateRepository.downloadUpdateApk(info)) {
                is AppUpdateUiState.ReadyToInstall -> installAppUpdate(res.apkFile, onMessage)
                is AppUpdateUiState.Error -> onMessage(res.message)
                else -> Unit
            }
        }
    }

    fun installAppUpdate(apkFile: java.io.File, onMessage: (String) -> Unit) {
        when (val res = container.appUpdateRepository.installDownloadedApk(apkFile)) {
            ApkInstallLaunchResult.InstallerLaunched -> onMessage("Opening Android installer…")
            ApkInstallLaunchResult.NeedsUnknownSourcesPermission ->
                onMessage("Allow \"Install unknown apps\" for OmniStream, then tap Install APK.")
            is ApkInstallLaunchResult.Failed -> onMessage(res.reason)
        }
    }

    fun setSubtitleSize(size: SubtitleSizeOption) {
        viewModelScope.launch { container.settingsStore.saveSubtitleSize(size) }
    }

    fun setSubtitleColor(color: SubtitleColorOption) {
        viewModelScope.launch { container.settingsStore.saveSubtitleColor(color) }
    }

    fun setSubtitleBgOpacity(opacity: SubtitleBgOpacityOption) {
        viewModelScope.launch { container.settingsStore.saveSubtitleBgOpacity(opacity) }
    }

    fun setDefaultEqPreset(preset: String) {
        viewModelScope.launch { container.settingsStore.setDefaultEqPreset(preset) }
    }

    fun saveParentalPin(pin: String, onResult: (Boolean) -> Unit) {
        val clean = pin.trim()
        if (clean.length !in 4..8 || !clean.all { it.isDigit() }) {
            onResult(false)
            return
        }
        viewModelScope.launch {
            runCatching { container.settingsStore.saveParentalPin(clean) }
                .onSuccess { onResult(true) }
                .onFailure { onResult(false) }
        }
    }

    fun disableParentalLockWithPin(pin: String, onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            val ok = container.settingsStore.verifyParentalPin(pin)
            if (ok) {
                container.settingsStore.setParentalLockEnabled(false)
            }
            onResult(ok)
        }
    }

    fun selectPreferredAudioLanguage(language: AudioLanguagePreference) {
        viewModelScope.launch { container.settingsStore.savePreferredAudioLanguage(language) }
    }

    fun selectPreferredSubtitleLanguage(language: SubtitleLanguagePreference) {
        viewModelScope.launch { container.settingsStore.savePreferredSubtitleLanguage(language) }
    }

    fun selectWatchRegion(regionCode: String) {
        viewModelScope.launch { container.settingsStore.saveWatchRegion(regionCode) }
    }

    fun setWifiOnlyDownloads(enabled: Boolean) {
        viewModelScope.launch {
            container.settingsStore.setWifiOnlyDownloads(enabled)
            container.offlineDownloadRepository.setWifiOnlyDownloads(enabled)
        }
    }

    fun deleteAllDownloads(onDone: () -> Unit) {
        viewModelScope.launch {
            container.offlineDownloadRepository.deleteAllDownloads()
            onDone()
        }
    }

    // --- Level 2 Advanced (Technical Users) ---

    fun saveTmdbKey(key: String, onDone: () -> Unit) {
        val trimmed = key.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            container.settingsStore.saveTmdbApiKey(trimmed)
            onDone()
        }
    }

    fun removeTmdbKey(onDone: () -> Unit) {
        viewModelScope.launch {
            container.settingsStore.clearTmdbApiKey()
            onDone()
        }
    }

    fun saveFanartKey(key: String, onDone: () -> Unit) {
        val trimmed = key.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            container.settingsStore.saveFanartApiKey(trimmed)
            onDone()
        }
    }

    fun removeFanartKey(onDone: () -> Unit) {
        viewModelScope.launch {
            container.settingsStore.clearFanartApiKey()
            onDone()
        }
    }

    fun saveOpenSubtitlesKey(key: String, onDone: () -> Unit) {
        val trimmed = key.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            container.settingsStore.saveOpenSubtitlesApiKey(trimmed)
            onDone()
        }
    }

    fun removeOpenSubtitlesKey(onDone: () -> Unit) {
        viewModelScope.launch {
            container.settingsStore.clearOpenSubtitlesApiKey()
            onDone()
        }
    }

    fun selectDohProvider(option: DohProviderOption, onDone: () -> Unit = {}) {
        viewModelScope.launch {
            container.networkModule.dnsResolver.setProvider(option)
            container.settingsStore.saveDohProvider(option)
            onDone()
        }
    }

    fun saveDebridToken(service: DebridServiceType, rawToken: String, onDone: () -> Unit) {
        val trimmed = rawToken.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            container.settingsStore.saveDebridToken(service, trimmed)
            container.streamOrchestrator.clearCache()
            onDone()
        }
    }

    fun clearDebridToken(service: DebridServiceType, onDone: () -> Unit) {
        viewModelScope.launch {
            container.settingsStore.clearDebridToken(service)
            container.streamOrchestrator.clearCache()
            onDone()
        }
    }

    fun addCustomM3uPlaylist(rawUrl: String, onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            val ok = container.settingsStore.addCustomM3uPlaylistUrl(rawUrl)
            onResult(ok)
        }
    }

    fun removeCustomM3uPlaylist(url: String) {
        viewModelScope.launch {
            container.settingsStore.removeCustomM3uPlaylistUrl(url)
        }
    }

    fun startTraktDeviceAuth(clientId: String, onMessage: (String) -> Unit) {
        viewModelScope.launch {
            container.traktDeviceAuthClient.requestDeviceCode(clientId)
                .onSuccess { session ->
                    traktDeviceSessionFlow.value = session
                    onMessage("Enter code ${session.userCode} at ${session.verificationUrl}")
                }
                .onFailure { err ->
                    onMessage(err.message ?: "Could not start Trakt device authorization.")
                }
        }
    }

    fun pollTraktAuthorization(clientId: String, clientSecret: String, onMessage: (String) -> Unit) {
        val session = traktDeviceSessionFlow.value ?: return
        viewModelScope.launch {
            when (
                val res = container.traktDeviceAuthClient.pollForToken(
                    deviceCode = session.deviceCode,
                    clientId = clientId,
                    clientSecret = clientSecret,
                )
            ) {
                is TraktTokenPollResult.Authorized -> {
                    container.settingsStore.saveTraktTokens(res.accessToken, res.refreshToken)
                    traktDeviceSessionFlow.value = null
                    onMessage("Trakt account connected securely.")
                }
                TraktTokenPollResult.Pending -> onMessage("Still waiting for approval on trakt.tv/activate.")
                TraktTokenPollResult.Expired -> {
                    traktDeviceSessionFlow.value = null
                    onMessage("Device code expired. Start again.")
                }
                is TraktTokenPollResult.Error -> onMessage(res.message)
            }
        }
    }

    fun disconnectTrakt(onDone: () -> Unit) {
        viewModelScope.launch {
            container.settingsStore.clearTraktTokens()
            traktDeviceSessionFlow.value = null
            onDone()
        }
    }

    fun exportBackupToUri(uri: Uri, onMessage: (String) -> Unit) {
        viewModelScope.launch {
            container.settingsBackupManager.exportToUri(uri)
                .onSuccess { onMessage("Backup saved (secrets excluded for safety).") }
                .onFailure { err -> onMessage(err.message ?: "Backup export failed.") }
        }
    }

    fun importBackupFromUri(uri: Uri, onMessage: (String) -> Unit) {
        viewModelScope.launch {
            container.settingsBackupManager.importFromUri(uri)
                .onSuccess { summary ->
                    onMessage(summary.toUserMessage())
                }
                .onFailure { err -> onMessage(err.message ?: "Backup restore failed.") }
        }
    }

    fun saveProviderOverrides(
        tmdbProxyRaw: String,
        enrichmentProxyRaw: String = "",
        moviesAndTvRaw: String,
        anivexaRaw: String,
        miruroRaw: String,
        onResult: (valid: Boolean) -> Unit,
    ) {
        val cleanTmdbProxy = tmdbProxyRaw.trim()
        val cleanEnrichmentProxy = enrichmentProxyRaw.trim()
        val cleanMoviesAndTv = moviesAndTvRaw.trim()
        val cleanAnivexa = anivexaRaw.trim()
        val cleanMiruro = miruroRaw.trim()

        val allValid = listOf(
            cleanTmdbProxy,
            cleanEnrichmentProxy,
            cleanMoviesAndTv,
            cleanAnivexa,
            cleanMiruro,
        ).all { it.isEmpty() || UrlSecurity.isSafeHttpsUrl(it) }

        if (!allValid) {
            onResult(false)
            return
        }

        viewModelScope.launch {
            container.settingsStore.saveTmdbProxyBaseUrlOverride(cleanTmdbProxy.ifEmpty { null })
            container.settingsStore.saveEnrichmentProxyBaseUrlOverride(cleanEnrichmentProxy.ifEmpty { null })
            container.settingsStore.saveMoviesAndTvPrimaryUrlOverride(cleanMoviesAndTv.ifEmpty { null })
            container.settingsStore.saveAnivexaBaseUrlOverride(cleanAnivexa.ifEmpty { null })
            container.settingsStore.saveMiruroBaseUrlOverride(cleanMiruro.ifEmpty { null })
            container.animeStreamCoordinator.clearStreamCache()
            container.mediaStreamCoordinator.clearCache()
            container.mediaRatingsRepository.clearCaches()
            refreshAdvancedProviderState()
            onResult(true)
        }
    }

    fun addStremioAddon(rawManifestUrl: String, onResult: (added: Boolean, addonLabel: String?) -> Unit) {
        val normalized = StremioAddonProvider.normalizeManifestUrl(rawManifestUrl)
        if (normalized == null || StreamContentFilter.isBlockedAddonHost(normalized)) {
            onResult(false, null)
            return
        }
        viewModelScope.launch {
            advancedProvidersFlow.update { it.copy(isValidatingStremioAddon = true) }
            val probe = StremioAddonProvider(
                httpClient = container.networkModule.mediaHttpClient,
                moshi = container.networkModule.moshi,
                manifestUrlProvider = { normalized },
            )
            val manifest = runCatching { probe.fetchManifest(forceRefresh = true) }.getOrNull()
            if (manifest != null && StreamContentFilter.isBlockedAddonEndpoint(manifest.id, normalized)) {
                advancedProvidersFlow.update { it.copy(isValidatingStremioAddon = false) }
                onResult(false, null)
                return@launch
            }
            container.settingsStore.addStremioAddonManifestUrl(normalized)
            container.streamOrchestrator.clearCache()
            advancedProvidersFlow.update { it.copy(isValidatingStremioAddon = false) }
            refreshAdvancedProviderState()
            val label = manifest?.let { "${it.name} v${it.version}" } ?: normalized
            onResult(true, label)
        }
    }

    fun removeStremioAddon(manifestUrl: String, onDone: () -> Unit) {
        viewModelScope.launch {
            container.settingsStore.removeStremioAddonManifestUrl(manifestUrl)
            container.streamOrchestrator.clearCache()
            refreshAdvancedProviderState()
            onDone()
        }
    }

    fun toggleJsPluginEnabled(qualifiedPluginId: String, enabled: Boolean) {
        viewModelScope.launch {
            container.settingsStore.setJsPluginEnabled(qualifiedPluginId, enabled)
            container.streamOrchestrator.clearCache()
            container.animeStreamCoordinator.clearStreamCache()
            val updatedCatalog = runCatching {
                container.jsPluginRepository.loadCatalog(forceRefresh = false)
            }.getOrNull()
            if (updatedCatalog != null) {
                providerHealthFlow.update { current ->
                    current.copy(
                        jsPluginRepos = updatedCatalog.repositories,
                        jsPlugins = updatedCatalog.plugins,
                    )
                }
            }
        }
    }

    fun addCustomJsPluginRepo(rawManifestUrl: String, onResult: (Boolean, String) -> Unit) {
        val safeUrl = UrlSecurity.sanitizeHttpsUrlOrNull(rawManifestUrl)
        if (safeUrl == null || StreamContentFilter.isBlockedAddonHost(safeUrl)) {
            onResult(false, "Enter a valid HTTPS plugin repository manifest.json URL.")
            return
        }
        viewModelScope.launch {
            providerHealthFlow.update { it.copy(isAddingJsPluginRepo = true) }
            val added = container.settingsStore.addCustomJsPluginRepoUrl(safeUrl)
            if (!added) {
                providerHealthFlow.update { it.copy(isAddingJsPluginRepo = false) }
                onResult(false, "Repository URL is invalid or already added.")
                return@launch
            }
            val catalog = runCatching {
                container.jsPluginRepository.loadCatalog(forceRefresh = true)
            }.getOrNull()
            container.streamOrchestrator.clearCache()
            container.animeStreamCoordinator.clearStreamCache()
            providerHealthFlow.update { current ->
                current.copy(
                    isAddingJsPluginRepo = false,
                    jsPluginRepos = catalog?.repositories ?: current.jsPluginRepos,
                    jsPlugins = catalog?.plugins ?: current.jsPlugins,
                )
            }
            refreshAdvancedProviderState()
            val matchedRepo = catalog?.repositories?.firstOrNull { it.manifestUrl.equals(safeUrl, ignoreCase = true) }
            if (matchedRepo != null && matchedRepo.isLoaded) {
                onResult(true, "Added ${matchedRepo.displayName} (${matchedRepo.pluginCount} plugins).")
            } else {
                onResult(true, "Saved repository URL (${matchedRepo?.errorMessage ?: "syncing"}).")
            }
        }
    }

    fun removeCustomJsPluginRepo(manifestUrl: String, onDone: () -> Unit) {
        viewModelScope.launch {
            container.settingsStore.removeCustomJsPluginRepoUrl(manifestUrl)
            val catalog = runCatching {
                container.jsPluginRepository.loadCatalog(forceRefresh = true)
            }.getOrNull()
            container.streamOrchestrator.clearCache()
            container.animeStreamCoordinator.clearStreamCache()
            providerHealthFlow.update { current ->
                current.copy(
                    jsPluginRepos = catalog?.repositories ?: current.jsPluginRepos,
                    jsPlugins = catalog?.plugins ?: current.jsPlugins,
                )
            }
            refreshAdvancedProviderState()
            onDone()
        }
    }

    fun runProviderHealthCheck(
        forceRefreshConfig: Boolean = false,
        onComplete: ((String) -> Unit)? = null,
    ) {
        viewModelScope.launch {
            providerHealthFlow.update {
                it.copy(
                    isRunningCheck = true,
                    isRefreshingConfig = forceRefreshConfig,
                )
            }
            val report = runCatching {
                container.providerHealthDiagnosticsService.runDiagnostics(forceRefreshConfig = forceRefreshConfig)
            }.getOrNull()

            if (report != null) {
                providerHealthFlow.update { current ->
                    current.copy(
                        report = report,
                        isRunningCheck = false,
                        isRefreshingConfig = false,
                        activeProvidersConfigUrl = report.activeConfigUrl,
                        configSource = report.configSource,
                        schemaVersion = report.schemaVersion,
                        updatedAt = report.updatedAt,
                        lastSyncedAtMs = report.lastSyncedAtMs,
                        blockedRuleCount = report.filters.blockedAddonIds.size +
                            report.filters.blockedHostKeywords.size +
                            report.filters.blockedTitleKeywords.size,
                    )
                }
                refreshAdvancedProviderState()
                onComplete?.invoke(
                    "Health check finished: ${report.healthyCount} online, ${report.offlineCount} offline.",
                )
            } else {
                providerHealthFlow.update {
                    it.copy(isRunningCheck = false, isRefreshingConfig = false)
                }
                onComplete?.invoke("Health check failed. Check your network connection.")
            }
        }
    }

    fun runStreamResolutionTest(onComplete: ((String) -> Unit)? = null) {
        viewModelScope.launch {
            providerHealthFlow.update { it.copy(isRunningStreamTest = true) }
            val report = runCatching {
                val addons = container.getStremioAddonProviders()
                val extractors = buildList {
                    container.remoteProviderConfigRepository.getDirectEmbedMovieDomainEndpoints().forEach { ep ->
                        add(DirectEmbedMovieSeriesExtractor(ep, container.networkModule.mediaHttpClient))
                    }
                    container.remoteProviderConfigRepository.getHindiMovieDomainEndpoints().forEach { ep ->
                        add(HindiMovieSiteExtractor(ep, container.networkModule.mediaHttpClient))
                    }
                    container.remoteProviderConfigRepository.getHindiAnimeDomainEndpoints().forEach { ep ->
                        add(HindiAnimeSiteExtractor(ep, container.networkModule.mediaHttpClient))
                    }
                    container.remoteProviderConfigRepository.getAnimeMirrorDomainEndpoints().forEach { ep ->
                        add(OnDeviceAnimeMirrorProvider(ep, container.networkModule.mediaHttpClient, container.networkModule.moshi))
                    }
                }
                container.providerHealthDiagnosticsService.runStreamResolutionDiagnostic(
                    stremioAddons = addons,
                    onDeviceExtractors = extractors,
                    streamVerifier = container.streamProbeVerifier,
                )
            }.getOrNull()

            if (report != null) {
                providerHealthFlow.update {
                    it.copy(
                        streamResolutionReport = report,
                        isRunningStreamTest = false,
                    )
                }
                onComplete?.invoke(
                    "Stream test: ${report.totalVerifiedPlayable} verified / ${report.totalRawCandidates} raw across ${report.rows.size} sources.",
                )
            } else {
                providerHealthFlow.update { it.copy(isRunningStreamTest = false) }
                onComplete?.invoke("Stream resolution test failed. Check your network connection.")
            }
        }
    }

    fun refreshRemoteProviderConfig(onMessage: (String) -> Unit) {
        viewModelScope.launch {
            providerHealthFlow.update { it.copy(isRefreshingConfig = true) }
            val resolved = runCatching {
                container.remoteProviderConfigRepository.refreshIfStale(forceRefresh = true)
            }.getOrNull()
            val pluginCatalog = runCatching {
                container.jsPluginRepository.loadCatalog(forceRefresh = true)
            }.getOrNull()
            container.streamOrchestrator.clearCache()
            container.animeStreamCoordinator.clearStreamCache()
            providerHealthFlow.update { current ->
                current.copy(
                    isRefreshingConfig = false,
                    jsPluginRepos = pluginCatalog?.repositories ?: current.jsPluginRepos,
                    jsPlugins = pluginCatalog?.plugins ?: current.jsPlugins,
                )
            }
            refreshAdvancedProviderState()
            if (resolved != null) {
                val sourceLabel = when (resolved.source) {
                    ProviderConfigSource.REMOTE_CONFIG -> "Remote GitHub config"
                    ProviderConfigSource.DEVELOPER_OVERRIDE -> "Custom config"
                    ProviderConfigSource.BUNDLED_ASSET -> "Bundled fallback"
                    ProviderConfigSource.COMPILED_DEFAULT -> "Default config"
                }
                val activePlugins = pluginCatalog?.plugins?.count { it.isActive } ?: 0
                onMessage("Loaded $sourceLabel ($activePlugins JS plugins, ${resolved.stremioAddons.size} addons).")
            } else {
                onMessage("Could not sync remote providers.json; keeping cached fallback.")
            }
        }
    }

    fun saveProvidersConfigUrl(rawUrl: String, onResult: (Boolean, String) -> Unit) {
        val trimmed = rawUrl.trim()
        if (trimmed.isNotEmpty() && UrlSecurity.sanitizeConfiguredProviderUrlOrNull(trimmed) == null) {
            onResult(false, "Enter a valid HTTPS raw providers.json URL.")
            return
        }
        viewModelScope.launch {
            val ok = container.settingsStore.saveProvidersConfigUrlOverride(trimmed.ifEmpty { null })
            if (!ok) {
                onResult(false, "URL rejected. Use a direct HTTPS providers.json link.")
                return@launch
            }
            container.remoteProviderConfigRepository.clearCachedRemoteConfig()
            val resolved = runCatching {
                container.remoteProviderConfigRepository.refreshIfStale(forceRefresh = true)
            }.getOrNull()
            container.streamOrchestrator.clearCache()
            refreshAdvancedProviderState()
            if (trimmed.isEmpty()) {
                onResult(true, "Reset to default GitHub providers.json URL.")
            } else if (resolved != null && resolved.source != ProviderConfigSource.BUNDLED_ASSET) {
                onResult(true, "Synced custom providers.json (schema v${resolved.schemaVersion}).")
            } else {
                onResult(true, "Saved custom URL (using bundled fallback until reachable).")
            }
        }
    }

    fun resetProvidersConfigUrl(onDone: () -> Unit) {
        viewModelScope.launch {
            container.settingsStore.saveProvidersConfigUrlOverride(null)
            container.remoteProviderConfigRepository.clearCachedRemoteConfig()
            runCatching { container.remoteProviderConfigRepository.refreshIfStale(forceRefresh = true) }
            container.streamOrchestrator.clearCache()
            refreshAdvancedProviderState()
            onDone()
        }
    }

    fun resetAllProviderOverrides(onDone: () -> Unit) {
        viewModelScope.launch {
            container.settingsStore.resetAllProviderOverrides()
            container.remoteProviderConfigRepository.clearCachedRemoteConfig()
            container.jsPluginRepository.clearCache()
            container.animeStreamCoordinator.clearStreamCache()
            container.mediaStreamCoordinator.clearCache()
            container.streamOrchestrator.clearCache()
            container.mediaRatingsRepository.clearCaches()
            providerTestsFlow.value = ProviderTestUiState() to ProviderTestUiState()
            refreshAdvancedProviderState()
            onDone()
        }
    }

    fun testAnivexaConnection(rawOverrideUrl: String) {
        viewModelScope.launch {
            providerTestsFlow.update { (_, miruro) -> ProviderTestUiState(isTesting = true) to miruro }
            val result = container.animeRepository.testProviderConnection(
                providerId = AnivexaStreamProvider.PROVIDER_ID,
                overrideBaseUrl = rawOverrideUrl.trim().ifEmpty { null },
            )
            providerTestsFlow.update { (_, miruro) -> ProviderTestUiState(isTesting = false, result = result) to miruro }
        }
    }

    fun testMiruroConnection(rawOverrideUrl: String) {
        viewModelScope.launch {
            providerTestsFlow.update { (anivexa, _) -> anivexa to ProviderTestUiState(isTesting = true) }
            val result = container.animeRepository.testProviderConnection(
                providerId = MiruroStreamProvider.PROVIDER_ID,
                overrideBaseUrl = rawOverrideUrl.trim().ifEmpty { null },
            )
            providerTestsFlow.update { (anivexa, _) -> anivexa to ProviderTestUiState(isTesting = false, result = result) }
        }
    }

    fun clearCache(onDone: () -> Unit) {
        viewModelScope.launch {
            container.clearAllCaches()
            refreshAdvancedProviderState()
            onDone()
        }
    }

    fun clearHistory(onDone: () -> Unit) {
        viewModelScope.launch {
            container.libraryRepository.clearHistory()
            container.recommendationRepository.clearTelemetry()
            onDone()
        }
    }

    fun resetRecommendations(onDone: () -> Unit) {
        viewModelScope.launch {
            container.recommendationRepository.resetRecommendations()
            onDone()
        }
    }

    private data class SettingsPrefsSnapshot(
        val audioLang: AudioLanguagePreference,
        val subLang: SubtitleLanguagePreference,
        val region: String,
        val hasKey: Boolean,
        val wifiOnly: Boolean,
    )

    private data class ConsumerPrefsSnapshot(
        val amoled: Boolean,
        val quality: String,
        val parentalOn: Boolean,
        val hasPin: Boolean,
        val eqPreset: String,
    )

    private data class PlaybackSubPrefsSnapshot(
        val subtitleStyle: SubtitleStylePreferences,
        val autoplayNext: Boolean,
        val skipIntro: Boolean,
        val autoSkipIntrosAndRecaps: Boolean,
        val mobileDataSaverEnabled: Boolean,
        val mobileDataSaverMaxQuality: Int,
        val appUpdateState: AppUpdateUiState,
    )

    private data class ExtendedAdvancedSnapshot(
        val doh: DohProviderOption,
        val debrid: Set<DebridServiceType>,
        val hasFanart: Boolean,
        val hasOpenSubs: Boolean,
        val traktConnected: Boolean,
        val traktSession: TraktDeviceCodeSession?,
        val m3uUrls: List<String>,
    )

    private data class SettingsCountsSnapshot(
        val cached: Int,
        val watchlist: Int,
        val history: Int,
        val downloadCount: Int,
        val downloadBytes: Long,
        val availableStorageBytes: Long,
    )

    companion object {
        val VIDEO_QUALITY_OPTIONS = listOf("Auto", "1080p", "720p", "Data Saver")
        val EQ_PRESET_OPTIONS = listOf("FLAT" to "Flat", "CINEMA" to "Cinema", "VOCAL" to "Vocal Clarity", "BASS" to "Bass Boost", "NIGHT" to "Night Mode")
        val SUPPORTED_WATCH_REGIONS = listOf(
            "IN" to "India (IN)",
            "US" to "United States (US)",
            "GB" to "United Kingdom (GB)",
            "CA" to "Canada (CA)",
            "AU" to "Australia (AU)",
            "JP" to "Japan (JP)",
            "KR" to "South Korea (KR)",
            "DE" to "Germany (DE)",
            "FR" to "France (FR)",
            "BR" to "Brazil (BR)",
        )
    }

    class Factory(
        private val container: AppContainer,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            SettingsViewModel(container) as T
    }
}
