package com.example.core

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

import com.example.anime.domain.model.AnimeAudioTrack
import com.example.data.remote.DohProviderOption
import com.example.domain.model.AudioLanguagePreference
import com.example.domain.model.SubtitleLanguagePreference
import com.example.ui.player.SubtitleBgOpacityOption
import com.example.ui.player.SubtitleColorOption
import com.example.ui.player.SubtitleSizeOption
import com.example.ui.player.SubtitleStylePreferences

enum class DebridServiceType(
    val id: String,
    val displayName: String,
) {
    REAL_DEBRID("real_debrid", "Real-Debrid"),
    TORBOX("torbox", "TorBox"),
    ALLDEBRID("alldebrid", "AllDebrid"),
}

private val Context.omniSettingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "omnistream_secure_prefs",
)

interface SecretCrypto {
    fun encrypt(plainText: String): String
    fun decrypt(cipherPayload: String): String?
}

/**
 * Hardware/OS-backed AES-256-GCM encryption via AndroidKeyStore.
 */
class AndroidKeystoreCrypto(
    private val keyAlias: String = "omnistream_tmdb_key_v1",
) : SecretCrypto {

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(keyAlias, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    override fun encrypt(plainText: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val iv = cipher.iv
        val cipherBytes = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP)
        val dataB64 = Base64.encodeToString(cipherBytes, Base64.NO_WRAP)
        return "$ivB64:$dataB64"
    }

    override fun decrypt(cipherPayload: String): String? {
        return try {
            val parts = cipherPayload.split(':')
            if (parts.size != 2) return null
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val data = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            val spec = GCMParameterSpec(GCM_TAG_BITS, iv)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), spec)
            String(cipher.doFinal(data), Charsets.UTF_8)
        } catch (e: Exception) {
            AppLogger.w("EncryptedKeyStore", "Failed to decrypt stored key", e)
            null
        }
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
    }
}

/**
 * Stores user settings and the encrypted personal TMDB API key in DataStore Preferences.
 */
class SecureSettingsStore(
    context: Context,
    private val crypto: SecretCrypto = AndroidKeystoreCrypto(),
) {
    private val dataStore = context.applicationContext.omniSettingsDataStore

    val hasCompletedSetup: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[KEY_SETUP_COMPLETED] ?: false
    }

    val hasTmdbKey: Flow<Boolean> = dataStore.data.map { prefs ->
        !prefs[KEY_TMDB_ENCRYPTED].isNullOrBlank()
    }

    suspend fun getTmdbApiKey(): String? = withContext(Dispatchers.IO) {
        val encrypted = dataStore.data.first()[KEY_TMDB_ENCRYPTED] ?: return@withContext null
        crypto.decrypt(encrypted)?.trim()?.takeIf { it.isNotEmpty() }
    }

    suspend fun saveTmdbApiKey(rawKey: String) = withContext(Dispatchers.IO) {
        val trimmed = rawKey.trim()
        require(trimmed.isNotEmpty()) { "TMDB key must not be blank" }
        val encrypted = crypto.encrypt(trimmed)
        dataStore.edit { prefs ->
            prefs[KEY_TMDB_ENCRYPTED] = encrypted
            prefs[KEY_SETUP_COMPLETED] = true
        }
    }

    suspend fun clearTmdbApiKey() = withContext(Dispatchers.IO) {
        dataStore.edit { prefs ->
            prefs.remove(KEY_TMDB_ENCRYPTED)
        }
    }

    // --- Optional AES-256-GCM Encrypted OpenSubtitles REST v1 API Key ---

    val hasOpenSubtitlesKey: Flow<Boolean> = dataStore.data.map { prefs ->
        !prefs[KEY_OPENSUBTITLES_ENCRYPTED].isNullOrBlank()
    }

    suspend fun getOpenSubtitlesApiKey(): String? = withContext(Dispatchers.IO) {
        val encrypted = dataStore.data.first()[KEY_OPENSUBTITLES_ENCRYPTED] ?: return@withContext null
        crypto.decrypt(encrypted)?.trim()?.takeIf { it.isNotEmpty() }
    }

    suspend fun saveOpenSubtitlesApiKey(rawKey: String) = withContext(Dispatchers.IO) {
        val trimmed = rawKey.trim()
        require(trimmed.isNotEmpty()) { "OpenSubtitles API key must not be blank" }
        val encrypted = crypto.encrypt(trimmed)
        dataStore.edit { prefs ->
            prefs[KEY_OPENSUBTITLES_ENCRYPTED] = encrypted
        }
    }

    suspend fun clearOpenSubtitlesApiKey() = withContext(Dispatchers.IO) {
        dataStore.edit { prefs ->
            prefs.remove(KEY_OPENSUBTITLES_ENCRYPTED)
        }
    }

    // --- AES-256-GCM Encrypted Debrid Token Vault (Real-Debrid, TorBox, AllDebrid) ---

    val configuredDebridServices: Flow<Set<DebridServiceType>> = dataStore.data.map { prefs ->
        buildSet {
            if (!prefs[KEY_REAL_DEBRID_ENCRYPTED].isNullOrBlank()) add(DebridServiceType.REAL_DEBRID)
            if (!prefs[KEY_TORBOX_ENCRYPTED].isNullOrBlank()) add(DebridServiceType.TORBOX)
            if (!prefs[KEY_ALLDEBRID_ENCRYPTED].isNullOrBlank()) add(DebridServiceType.ALLDEBRID)
        }
    }

    suspend fun getDebridToken(service: DebridServiceType): String? = withContext(Dispatchers.IO) {
        val encrypted = dataStore.data.first()[debridPrefKey(service)] ?: return@withContext null
        crypto.decrypt(encrypted)?.trim()?.takeIf { it.isNotEmpty() }
    }

    suspend fun saveDebridToken(service: DebridServiceType, rawToken: String) = withContext(Dispatchers.IO) {
        val trimmed = rawToken.trim()
        require(trimmed.isNotEmpty()) { "${service.displayName} token must not be blank" }
        val encrypted = crypto.encrypt(trimmed)
        dataStore.edit { prefs ->
            prefs[debridPrefKey(service)] = encrypted
        }
    }

    suspend fun clearDebridToken(service: DebridServiceType) = withContext(Dispatchers.IO) {
        dataStore.edit { prefs ->
            prefs.remove(debridPrefKey(service))
        }
    }

    private fun debridPrefKey(service: DebridServiceType): Preferences.Key<String> = when (service) {
        DebridServiceType.REAL_DEBRID -> KEY_REAL_DEBRID_ENCRYPTED
        DebridServiceType.TORBOX -> KEY_TORBOX_ENCRYPTED
        DebridServiceType.ALLDEBRID -> KEY_ALLDEBRID_ENCRYPTED
    }

    // --- DNS-over-HTTPS (DoH) Provider Preference ---

    val dohProvider: Flow<DohProviderOption> = dataStore.data.map { prefs ->
        DohProviderOption.fromIdOrDefault(prefs[KEY_DOH_PROVIDER])
    }

    suspend fun getDohProvider(): DohProviderOption = withContext(Dispatchers.IO) {
        DohProviderOption.fromIdOrDefault(dataStore.data.first()[KEY_DOH_PROVIDER])
    }

    suspend fun saveDohProvider(option: DohProviderOption) = withContext(Dispatchers.IO) {
        dataStore.edit { prefs ->
            prefs[KEY_DOH_PROVIDER] = option.id
        }
    }

    suspend fun markSetupCompleted() = withContext(Dispatchers.IO) {
        dataStore.edit { prefs ->
            prefs[KEY_SETUP_COMPLETED] = true
        }
    }

    suspend fun getAnivexaBaseUrlOverride(): String? = withContext(Dispatchers.IO) {
        UrlSecurity.sanitizeHttpsUrlOrNull(dataStore.data.first()[KEY_ANIVEXA_BASE_URL])
    }

    suspend fun saveAnivexaBaseUrlOverride(rawUrl: String?) = withContext(Dispatchers.IO) {
        val safe = UrlSecurity.sanitizeHttpsUrlOrNull(rawUrl)
        dataStore.edit { prefs ->
            if (safe != null) prefs[KEY_ANIVEXA_BASE_URL] = safe else prefs.remove(KEY_ANIVEXA_BASE_URL)
        }
    }

    suspend fun getMiruroBaseUrlOverride(): String? = withContext(Dispatchers.IO) {
        UrlSecurity.sanitizeHttpsUrlOrNull(dataStore.data.first()[KEY_MIRURO_BASE_URL])
    }

    suspend fun saveMiruroBaseUrlOverride(rawUrl: String?) = withContext(Dispatchers.IO) {
        val safe = UrlSecurity.sanitizeHttpsUrlOrNull(rawUrl)
        dataStore.edit { prefs ->
            if (safe != null) prefs[KEY_MIRURO_BASE_URL] = safe else prefs.remove(KEY_MIRURO_BASE_URL)
        }
    }

    val subtitleStyle: Flow<SubtitleStylePreferences> = dataStore.data.map { prefs ->
        SubtitleStylePreferences(
            size = SubtitleSizeOption.fromNameOrDefault(prefs[KEY_SUBTITLE_SIZE]),
            color = SubtitleColorOption.fromNameOrDefault(prefs[KEY_SUBTITLE_COLOR]),
            backgroundOpacity = SubtitleBgOpacityOption.fromNameOrDefault(prefs[KEY_SUBTITLE_BG_OPACITY]),
        )
    }

    suspend fun getSubtitleStyle(): SubtitleStylePreferences = withContext(Dispatchers.IO) {
        subtitleStyle.first()
    }

    suspend fun saveSubtitleStyle(style: SubtitleStylePreferences) = withContext(Dispatchers.IO) {
        dataStore.edit { prefs ->
            prefs[KEY_SUBTITLE_SIZE] = style.size.name
            prefs[KEY_SUBTITLE_COLOR] = style.color.name
            prefs[KEY_SUBTITLE_BG_OPACITY] = style.backgroundOpacity.name
        }
    }

    suspend fun saveSubtitleSize(size: SubtitleSizeOption) = withContext(Dispatchers.IO) {
        dataStore.edit { prefs ->
            prefs[KEY_SUBTITLE_SIZE] = size.name
        }
    }

    suspend fun saveSubtitleColor(color: SubtitleColorOption) = withContext(Dispatchers.IO) {
        dataStore.edit { prefs ->
            prefs[KEY_SUBTITLE_COLOR] = color.name
        }
    }

    suspend fun saveSubtitleBgOpacity(opacity: SubtitleBgOpacityOption) = withContext(Dispatchers.IO) {
        dataStore.edit { prefs ->
            prefs[KEY_SUBTITLE_BG_OPACITY] = opacity.name
        }
    }

    val preferredAudioLanguage: Flow<AudioLanguagePreference> = dataStore.data.map { prefs ->
        val raw = prefs[KEY_MOVIES_SERIES_AUDIO_LANG] ?: prefs[KEY_PREFERRED_AUDIO_LANG]
        if (raw.isNullOrBlank()) {
            AudioLanguagePreference.HINDI
        } else {
            AudioLanguagePreference.fromNameOrDefault(raw)
        }
    }

    val moviesSeriesAudioLanguage: Flow<AudioLanguagePreference> = preferredAudioLanguage

    suspend fun getPreferredAudioLanguage(): AudioLanguagePreference = withContext(Dispatchers.IO) {
        preferredAudioLanguage.first()
    }

    suspend fun getMoviesSeriesAudioLanguage(): AudioLanguagePreference = getPreferredAudioLanguage()

    suspend fun savePreferredAudioLanguage(preference: AudioLanguagePreference) = withContext(Dispatchers.IO) {
        dataStore.edit { prefs ->
            prefs[KEY_PREFERRED_AUDIO_LANG] = preference.name
            prefs[KEY_MOVIES_SERIES_AUDIO_LANG] = preference.name
        }
    }

    suspend fun saveMoviesSeriesAudioLanguage(preference: AudioLanguagePreference) =
        savePreferredAudioLanguage(preference)

    val animeAudioMode: Flow<AnimeAudioTrack> = dataStore.data.map { prefs ->
        AnimeAudioTrack.fromNameOrDefault(prefs[KEY_ANIME_AUDIO_MODE])
    }

    suspend fun getAnimeAudioMode(): AnimeAudioTrack = withContext(Dispatchers.IO) {
        animeAudioMode.first()
    }

    suspend fun saveAnimeAudioMode(track: AnimeAudioTrack) = withContext(Dispatchers.IO) {
        dataStore.edit { prefs ->
            prefs[KEY_ANIME_AUDIO_MODE] = track.name
        }
    }

    val preferredSubtitleLanguage: Flow<SubtitleLanguagePreference> = dataStore.data.map { prefs ->
        SubtitleLanguagePreference.fromNameOrDefault(prefs[KEY_PREFERRED_SUBTITLE_LANG])
    }

    suspend fun getPreferredSubtitleLanguage(): SubtitleLanguagePreference = withContext(Dispatchers.IO) {
        preferredSubtitleLanguage.first()
    }

    suspend fun savePreferredSubtitleLanguage(preference: SubtitleLanguagePreference) = withContext(Dispatchers.IO) {
        dataStore.edit { prefs ->
            prefs[KEY_PREFERRED_SUBTITLE_LANG] = preference.name
        }
    }

    val audioSyncOffsetMs: Flow<Long> = dataStore.data.map { prefs ->
        val raw = prefs[KEY_AUDIO_SYNC_OFFSET_MS]?.toLongOrNull() ?: 0L
        com.example.ui.player.AudioSyncOffsetHelper.clampOffsetMs(raw)
    }

    suspend fun getAudioSyncOffsetMs(): Long = withContext(Dispatchers.IO) {
        audioSyncOffsetMs.first()
    }

    suspend fun saveAudioSyncOffsetMs(offsetMs: Long) = withContext(Dispatchers.IO) {
        val clamped = com.example.ui.player.AudioSyncOffsetHelper.clampOffsetMs(offsetMs)
        dataStore.edit { prefs ->
            prefs[KEY_AUDIO_SYNC_OFFSET_MS] = clamped.toString()
        }
    }

    val wifiOnlyDownloads: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[KEY_WIFI_ONLY_DOWNLOADS] ?: true
    }

    suspend fun getWifiOnlyDownloads(): Boolean = withContext(Dispatchers.IO) {
        wifiOnlyDownloads.first()
    }

    suspend fun setWifiOnlyDownloads(enabled: Boolean) = withContext(Dispatchers.IO) {
        dataStore.edit { prefs ->
            prefs[KEY_WIFI_ONLY_DOWNLOADS] = enabled
        }
    }

    val watchRegion: Flow<String> = dataStore.data.map { prefs ->
        normalizeRegionCode(prefs[KEY_WATCH_REGION])
    }

    suspend fun getWatchRegion(): String = withContext(Dispatchers.IO) {
        normalizeRegionCode(dataStore.data.first()[KEY_WATCH_REGION])
    }

    suspend fun saveWatchRegion(rawCode: String) = withContext(Dispatchers.IO) {
        val normalized = normalizeRegionCode(rawCode)
        dataStore.edit { prefs ->
            prefs[KEY_WATCH_REGION] = normalized
        }
    }

    suspend fun getTmdbProxyBaseUrlOverride(): String? = withContext(Dispatchers.IO) {
        UrlSecurity.sanitizeHttpsUrlOrNull(dataStore.data.first()[KEY_TMDB_PROXY_BASE_URL])
    }

    suspend fun saveTmdbProxyBaseUrlOverride(rawUrl: String?) = withContext(Dispatchers.IO) {
        val safe = UrlSecurity.sanitizeHttpsUrlOrNull(rawUrl)
        dataStore.edit { prefs ->
            if (safe != null) prefs[KEY_TMDB_PROXY_BASE_URL] = safe else prefs.remove(KEY_TMDB_PROXY_BASE_URL)
        }
    }

    suspend fun getMoviesAndTvPrimaryUrlOverride(): String? = withContext(Dispatchers.IO) {
        UrlSecurity.sanitizeHttpsUrlOrNull(dataStore.data.first()[KEY_MOVIES_TV_PRIMARY_URL])
    }

    suspend fun saveMoviesAndTvPrimaryUrlOverride(rawUrl: String?) = withContext(Dispatchers.IO) {
        val safe = UrlSecurity.sanitizeHttpsUrlOrNull(rawUrl)
        dataStore.edit { prefs ->
            if (safe != null) prefs[KEY_MOVIES_TV_PRIMARY_URL] = safe else prefs.remove(KEY_MOVIES_TV_PRIMARY_URL)
        }
    }

    suspend fun getEnrichmentProxyBaseUrlOverride(): String? = withContext(Dispatchers.IO) {
        UrlSecurity.sanitizeHttpsUrlOrNull(dataStore.data.first()[KEY_ENRICHMENT_PROXY_BASE_URL])
    }

    suspend fun saveEnrichmentProxyBaseUrlOverride(rawUrl: String?) = withContext(Dispatchers.IO) {
        val safe = UrlSecurity.sanitizeHttpsUrlOrNull(rawUrl)
        dataStore.edit { prefs ->
            if (safe != null) prefs[KEY_ENRICHMENT_PROXY_BASE_URL] = safe else prefs.remove(KEY_ENRICHMENT_PROXY_BASE_URL)
        }
    }

    val stremioAddonManifestUrls: Flow<List<String>> = dataStore.data.map { prefs ->
        decodeManifestUrls(prefs[KEY_STREMIO_ADDONS])
    }

    suspend fun getStremioAddonManifestUrls(): List<String> = withContext(Dispatchers.IO) {
        stremioAddonManifestUrls.first()
    }

    suspend fun addStremioAddonManifestUrl(rawUrl: String): Boolean = withContext(Dispatchers.IO) {
        val safe = UrlSecurity.sanitizeHttpsUrlOrNull(rawUrl)?.trimEnd('/') ?: return@withContext false
        val normalized = if (safe.endsWith("/manifest.json", ignoreCase = true)) safe else "$safe/manifest.json"
        dataStore.edit { prefs ->
            val current = decodeManifestUrls(prefs[KEY_STREMIO_ADDONS]).toMutableList()
            if (current.none { it.equals(normalized, ignoreCase = true) }) {
                current.add(normalized)
            }
            prefs[KEY_STREMIO_ADDONS] = current.joinToString("\n")
        }
        true
    }

    suspend fun removeStremioAddonManifestUrl(url: String) = withContext(Dispatchers.IO) {
        dataStore.edit { prefs ->
            val remaining = decodeManifestUrls(prefs[KEY_STREMIO_ADDONS])
                .filterNot { it.equals(url.trim(), ignoreCase = true) }
            if (remaining.isEmpty()) {
                prefs.remove(KEY_STREMIO_ADDONS)
            } else {
                prefs[KEY_STREMIO_ADDONS] = remaining.joinToString("\n")
            }
        }
    }

    private fun decodeManifestUrls(raw: String?): List<String> = raw
        .orEmpty()
        .lineSequence()
        .mapNotNull { UrlSecurity.sanitizeHttpsUrlOrNull(it.trim())?.trimEnd('/') }
        .distinct()
        .toList()

    // --- Custom JS Plugin Repository Manifests & Per-Plugin Toggles ---

    val customJsPluginRepoUrls: Flow<List<String>> = dataStore.data.map { prefs ->
        decodeManifestUrls(prefs[KEY_CUSTOM_JS_PLUGIN_REPOS])
    }

    suspend fun getCustomJsPluginRepoUrls(): List<String> = withContext(Dispatchers.IO) {
        customJsPluginRepoUrls.first()
    }

    suspend fun addCustomJsPluginRepoUrl(rawUrl: String): Boolean = withContext(Dispatchers.IO) {
        val safe = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(rawUrl)?.trimEnd('/')
            ?: return@withContext false
        dataStore.edit { prefs ->
            val current = decodeManifestUrls(prefs[KEY_CUSTOM_JS_PLUGIN_REPOS]).toMutableList()
            if (current.none { it.equals(safe, ignoreCase = true) }) {
                current.add(safe)
            }
            prefs[KEY_CUSTOM_JS_PLUGIN_REPOS] = current.joinToString("\n")
        }
        true
    }

    suspend fun removeCustomJsPluginRepoUrl(url: String) = withContext(Dispatchers.IO) {
        dataStore.edit { prefs ->
            val remaining = decodeManifestUrls(prefs[KEY_CUSTOM_JS_PLUGIN_REPOS])
                .filterNot { it.equals(url.trim(), ignoreCase = true) }
            if (remaining.isEmpty()) {
                prefs.remove(KEY_CUSTOM_JS_PLUGIN_REPOS)
            } else {
                prefs[KEY_CUSTOM_JS_PLUGIN_REPOS] = remaining.joinToString("\n")
            }
        }
    }

    val disabledJsPluginIds: Flow<Set<String>> = dataStore.data.map { prefs ->
        decodePluginIdSet(prefs[KEY_DISABLED_JS_PLUGIN_IDS])
    }

    suspend fun getDisabledJsPluginIds(): Set<String> = withContext(Dispatchers.IO) {
        disabledJsPluginIds.first()
    }

    suspend fun setJsPluginEnabled(pluginId: String, enabled: Boolean) = withContext(Dispatchers.IO) {
        val cleanId = pluginId.trim().lowercase()
        if (cleanId.isEmpty()) return@withContext
        dataStore.edit { prefs ->
            val current = decodePluginIdSet(prefs[KEY_DISABLED_JS_PLUGIN_IDS]).toMutableSet()
            if (enabled) {
                current.remove(cleanId)
            } else {
                current.add(cleanId)
            }
            if (current.isEmpty()) {
                prefs.remove(KEY_DISABLED_JS_PLUGIN_IDS)
            } else {
                prefs[KEY_DISABLED_JS_PLUGIN_IDS] = current.sorted().joinToString("\n")
            }
        }
    }

    private fun decodePluginIdSet(raw: String?): Set<String> = raw
        .orEmpty()
        .lineSequence()
        .map { it.trim().lowercase() }
        .filter { it.isNotEmpty() }
        .toSet()

    val providersConfigUrlOverride: Flow<String?> = dataStore.data.map { prefs ->
        UrlSecurity.sanitizeConfiguredProviderUrlOrNull(prefs[KEY_PROVIDERS_CONFIG_URL])
    }

    suspend fun getProvidersConfigUrlOverride(): String? = withContext(Dispatchers.IO) {
        providersConfigUrlOverride.first()
    }

    suspend fun saveProvidersConfigUrlOverride(rawUrl: String?): Boolean = withContext(Dispatchers.IO) {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            dataStore.edit { prefs -> prefs.remove(KEY_PROVIDERS_CONFIG_URL) }
            return@withContext true
        }
        val safe = UrlSecurity.sanitizeConfiguredProviderUrlOrNull(trimmed) ?: return@withContext false
        dataStore.edit { prefs -> prefs[KEY_PROVIDERS_CONFIG_URL] = safe }
        true
    }

    suspend fun resetAnimeProviderOverrides() = resetAllProviderOverrides()

    suspend fun resetAllProviderOverrides() = withContext(Dispatchers.IO) {
        dataStore.edit { prefs ->
            prefs.remove(KEY_ANIVEXA_BASE_URL)
            prefs.remove(KEY_MIRURO_BASE_URL)
            prefs.remove(KEY_LEGACY_AMVSTRM_BASE_URL)
            prefs.remove(KEY_TMDB_PROXY_BASE_URL)
            prefs.remove(KEY_MOVIES_TV_PRIMARY_URL)
            prefs.remove(KEY_ENRICHMENT_PROXY_BASE_URL)
            prefs.remove(KEY_STREMIO_ADDONS)
            prefs.remove(KEY_PROVIDERS_CONFIG_URL)
            prefs.remove(KEY_CUSTOM_JS_PLUGIN_REPOS)
            prefs.remove(KEY_DISABLED_JS_PLUGIN_IDS)
        }
    }

    // --- Mainstream Cinema & Consumer Preferences ---

    val amoledPureBlack: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[KEY_AMOLED_PURE_BLACK] ?: false
    }

    suspend fun setAmoledPureBlack(enabled: Boolean) = withContext(Dispatchers.IO) {
        dataStore.edit { prefs -> prefs[KEY_AMOLED_PURE_BLACK] = enabled }
    }

    val defaultVideoQuality: Flow<String> = dataStore.data.map { prefs ->
        prefs[KEY_DEFAULT_VIDEO_QUALITY] ?: "Auto"
    }

    suspend fun setDefaultVideoQuality(quality: String) = withContext(Dispatchers.IO) {
        val allowed = setOf("Auto", "1080p", "720p", "Data Saver")
        val safe = if (quality in allowed) quality else "Auto"
        dataStore.edit { prefs -> prefs[KEY_DEFAULT_VIDEO_QUALITY] = safe }
    }

    val autoplayNextEpisode: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[KEY_AUTOPLAY_NEXT_EPISODE] ?: true
    }

    suspend fun setAutoplayNextEpisode(enabled: Boolean) = withContext(Dispatchers.IO) {
        dataStore.edit { prefs -> prefs[KEY_AUTOPLAY_NEXT_EPISODE] = enabled }
    }

    val skipIntroEnabled: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[KEY_SKIP_INTRO_ENABLED] ?: true
    }

    suspend fun setSkipIntroEnabled(enabled: Boolean) = withContext(Dispatchers.IO) {
        dataStore.edit { prefs -> prefs[KEY_SKIP_INTRO_ENABLED] = enabled }
    }

    val autoSkipIntrosAndRecaps: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[KEY_AUTO_SKIP_INTROS_RECAPS] ?: false
    }

    suspend fun setAutoSkipIntrosAndRecaps(enabled: Boolean) = withContext(Dispatchers.IO) {
        dataStore.edit { prefs -> prefs[KEY_AUTO_SKIP_INTROS_RECAPS] = enabled }
    }

    // --- Mobile Data Saver Preferences ---

    val mobileDataSaverEnabled: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[KEY_MOBILE_DATA_SAVER_ENABLED] ?: false
    }

    suspend fun getMobileDataSaverEnabled(): Boolean = withContext(Dispatchers.IO) {
        mobileDataSaverEnabled.first()
    }

    suspend fun setMobileDataSaverEnabled(enabled: Boolean) = withContext(Dispatchers.IO) {
        dataStore.edit { prefs -> prefs[KEY_MOBILE_DATA_SAVER_ENABLED] = enabled }
    }

    val mobileDataSaverMaxQuality: Flow<Int> = dataStore.data.map { prefs ->
        val raw = prefs[KEY_MOBILE_DATA_SAVER_MAX_QUALITY]?.toIntOrNull()
            ?: MobileDataSaverPolicy.DEFAULT_CAP_HEIGHT
        MobileDataSaverPolicy.sanitizeCapHeight(raw)
    }

    suspend fun getMobileDataSaverMaxQuality(): Int = withContext(Dispatchers.IO) {
        mobileDataSaverMaxQuality.first()
    }

    suspend fun setMobileDataSaverMaxQuality(maxHeight: Int) = withContext(Dispatchers.IO) {
        val safe = MobileDataSaverPolicy.sanitizeCapHeight(maxHeight)
        dataStore.edit { prefs -> prefs[KEY_MOBILE_DATA_SAVER_MAX_QUALITY] = safe.toString() }
    }

    // --- In-App GitHub Releases Updater Throttle & Dismiss State ---

    suspend fun getLastUpdateCheckMs(): Long = withContext(Dispatchers.IO) {
        dataStore.data.first()[KEY_LAST_UPDATE_CHECK_MS]?.toLongOrNull() ?: 0L
    }

    suspend fun saveLastUpdateCheckMs(timestampMs: Long) = withContext(Dispatchers.IO) {
        dataStore.edit { prefs -> prefs[KEY_LAST_UPDATE_CHECK_MS] = timestampMs.toString() }
    }

    suspend fun getDismissedUpdateTag(): String? = withContext(Dispatchers.IO) {
        dataStore.data.first()[KEY_DISMISSED_UPDATE_TAG]?.trim()?.takeIf { it.isNotEmpty() }
    }

    suspend fun saveDismissedUpdateTag(tag: String?) = withContext(Dispatchers.IO) {
        val clean = tag?.trim().orEmpty()
        dataStore.edit { prefs ->
            if (clean.isEmpty()) prefs.remove(KEY_DISMISSED_UPDATE_TAG)
            else prefs[KEY_DISMISSED_UPDATE_TAG] = clean
        }
    }

    val parentalLockEnabled: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[KEY_PARENTAL_LOCK_ENABLED] ?: false
    }

    val hasParentalPin: Flow<Boolean> = dataStore.data.map { prefs ->
        !prefs[KEY_PARENTAL_PIN_HASH].isNullOrBlank()
    }

    suspend fun setParentalLockEnabled(enabled: Boolean) = withContext(Dispatchers.IO) {
        dataStore.edit { prefs -> prefs[KEY_PARENTAL_LOCK_ENABLED] = enabled }
    }

    suspend fun saveParentalPin(rawPin: String) = withContext(Dispatchers.IO) {
        val clean = rawPin.trim()
        require(clean.length in 4..8 && clean.all { it.isDigit() }) { "PIN must be 4-8 digits" }
        val hash = sha256Hex("omnistream_pin_salt_v1:$clean")
        dataStore.edit { prefs ->
            prefs[KEY_PARENTAL_PIN_HASH] = hash
            prefs[KEY_PARENTAL_LOCK_ENABLED] = true
        }
    }

    suspend fun verifyParentalPin(rawPin: String): Boolean = withContext(Dispatchers.IO) {
        val stored = dataStore.data.first()[KEY_PARENTAL_PIN_HASH] ?: return@withContext false
        val candidate = sha256Hex("omnistream_pin_salt_v1:${rawPin.trim()}")
        stored == candidate
    }

    val defaultEqPreset: Flow<String> = dataStore.data.map { prefs ->
        prefs[KEY_DEFAULT_EQ_PRESET] ?: "FLAT"
    }

    suspend fun setDefaultEqPreset(presetName: String) = withContext(Dispatchers.IO) {
        dataStore.edit { prefs -> prefs[KEY_DEFAULT_EQ_PRESET] = presetName.take(24) }
    }

    // --- Recent Searches (Consumer Search Empty State) ---

    val recentSearches: Flow<List<String>> = dataStore.data.map { prefs ->
        prefs[KEY_RECENT_SEARCHES]
            .orEmpty()
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(10)
            .toList()
    }

    suspend fun recordRecentSearch(query: String) = withContext(Dispatchers.IO) {
        val clean = query.trim().replace("\n", " ").take(80)
        if (clean.length < 2) return@withContext
        dataStore.edit { prefs ->
            val current = prefs[KEY_RECENT_SEARCHES]
                .orEmpty()
                .lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.equals(clean, ignoreCase = true) }
                .toList()
            val updated = (listOf(clean) + current).take(10)
            prefs[KEY_RECENT_SEARCHES] = updated.joinToString("\n")
        }
    }

    suspend fun clearRecentSearches() = withContext(Dispatchers.IO) {
        dataStore.edit { prefs -> prefs.remove(KEY_RECENT_SEARCHES) }
    }

    // --- Optional Encrypted Fanart.tv API Key ---

    val hasFanartKey: Flow<Boolean> = dataStore.data.map { prefs ->
        !prefs[KEY_FANART_ENCRYPTED].isNullOrBlank()
    }

    suspend fun getFanartApiKey(): String? = withContext(Dispatchers.IO) {
        val encrypted = dataStore.data.first()[KEY_FANART_ENCRYPTED] ?: return@withContext null
        crypto.decrypt(encrypted)?.trim()?.takeIf { it.isNotEmpty() }
    }

    suspend fun saveFanartApiKey(rawKey: String) = withContext(Dispatchers.IO) {
        val trimmed = rawKey.trim()
        require(trimmed.isNotEmpty()) { "Fanart.tv API key must not be blank" }
        val encrypted = crypto.encrypt(trimmed)
        dataStore.edit { prefs -> prefs[KEY_FANART_ENCRYPTED] = encrypted }
    }

    suspend fun clearFanartApiKey() = withContext(Dispatchers.IO) {
        dataStore.edit { prefs -> prefs.remove(KEY_FANART_ENCRYPTED) }
    }

    // --- Encrypted Trakt.tv OAuth2 Device Code Tokens ---

    val isTraktConnected: Flow<Boolean> = dataStore.data.map { prefs ->
        !prefs[KEY_TRAKT_ACCESS_ENCRYPTED].isNullOrBlank()
    }

    suspend fun saveTraktTokens(accessToken: String, refreshToken: String?) = withContext(Dispatchers.IO) {
        val encAccess = crypto.encrypt(accessToken.trim())
        val encRefresh = refreshToken?.trim()?.takeIf { it.isNotEmpty() }?.let { crypto.encrypt(it) }
        dataStore.edit { prefs ->
            prefs[KEY_TRAKT_ACCESS_ENCRYPTED] = encAccess
            if (encRefresh != null) prefs[KEY_TRAKT_REFRESH_ENCRYPTED] = encRefresh
        }
    }

    suspend fun getTraktAccessToken(): String? = withContext(Dispatchers.IO) {
        val enc = dataStore.data.first()[KEY_TRAKT_ACCESS_ENCRYPTED] ?: return@withContext null
        crypto.decrypt(enc)?.trim()?.takeIf { it.isNotEmpty() }
    }

    suspend fun clearTraktTokens() = withContext(Dispatchers.IO) {
        dataStore.edit { prefs ->
            prefs.remove(KEY_TRAKT_ACCESS_ENCRYPTED)
            prefs.remove(KEY_TRAKT_REFRESH_ENCRYPTED)
        }
    }

    // --- Custom M3U8 Live Playlist Imports (Advanced) ---

    val customM3uPlaylistUrls: Flow<List<String>> = dataStore.data.map { prefs ->
        decodeManifestUrls(prefs[KEY_CUSTOM_M3U_URLS])
    }

    suspend fun addCustomM3uPlaylistUrl(rawUrl: String): Boolean = withContext(Dispatchers.IO) {
        val safe = UrlSecurity.sanitizeHttpsUrlOrNull(rawUrl) ?: return@withContext false
        dataStore.edit { prefs ->
            val current = decodeManifestUrls(prefs[KEY_CUSTOM_M3U_URLS]).toMutableList()
            if (current.none { it.equals(safe, ignoreCase = true) }) {
                current.add(safe)
            }
            prefs[KEY_CUSTOM_M3U_URLS] = current.joinToString("\n")
        }
        true
    }

    suspend fun removeCustomM3uPlaylistUrl(url: String) = withContext(Dispatchers.IO) {
        dataStore.edit { prefs ->
            val remaining = decodeManifestUrls(prefs[KEY_CUSTOM_M3U_URLS])
                .filterNot { it.equals(url.trim(), ignoreCase = true) }
            if (remaining.isEmpty()) prefs.remove(KEY_CUSTOM_M3U_URLS)
            else prefs[KEY_CUSTOM_M3U_URLS] = remaining.joinToString("\n")
        }
    }

    private fun sha256Hex(input: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun normalizeRegionCode(raw: String?): String {
        val clean = raw?.trim()?.uppercase().orEmpty()
        return if (clean.length == 2 && clean.all { it in 'A'..'Z' }) clean else DEFAULT_WATCH_REGION
    }

    companion object {
        const val DEFAULT_WATCH_REGION = "IN"

        private val KEY_TMDB_ENCRYPTED = stringPreferencesKey("tmdb_key_aes_gcm")
        private val KEY_SETUP_COMPLETED = booleanPreferencesKey("first_run_setup_completed")
        private val KEY_WATCH_REGION = stringPreferencesKey("tmdb_watch_region")
        private val KEY_ANIVEXA_BASE_URL = stringPreferencesKey("anime_anivexa_base_url")
        private val KEY_MIRURO_BASE_URL = stringPreferencesKey("anime_miruro_base_url")
        private val KEY_LEGACY_AMVSTRM_BASE_URL = stringPreferencesKey("anime_amvstrm_base_url")
        private val KEY_TMDB_PROXY_BASE_URL = stringPreferencesKey("tmdb_proxy_base_url")
        private val KEY_MOVIES_TV_PRIMARY_URL = stringPreferencesKey("movies_tv_primary_base_url")
        private val KEY_ENRICHMENT_PROXY_BASE_URL = stringPreferencesKey("enrichment_proxy_base_url")
        private val KEY_SUBTITLE_SIZE = stringPreferencesKey("subtitle_size_option")
        private val KEY_SUBTITLE_COLOR = stringPreferencesKey("subtitle_color_option")
        private val KEY_SUBTITLE_BG_OPACITY = stringPreferencesKey("subtitle_bg_opacity_option")
        private val KEY_PREFERRED_AUDIO_LANG = stringPreferencesKey("preferred_audio_language")
        private val KEY_PREFERRED_SUBTITLE_LANG = stringPreferencesKey("preferred_subtitle_language")
        private val KEY_WIFI_ONLY_DOWNLOADS = booleanPreferencesKey("wifi_only_downloads")
        private val KEY_STREMIO_ADDONS = stringPreferencesKey("stremio_addon_manifest_urls")
        private val KEY_REAL_DEBRID_ENCRYPTED = stringPreferencesKey("debrid_real_debrid_aes_gcm")
        private val KEY_TORBOX_ENCRYPTED = stringPreferencesKey("debrid_torbox_aes_gcm")
        private val KEY_ALLDEBRID_ENCRYPTED = stringPreferencesKey("debrid_alldebrid_aes_gcm")
        private val KEY_OPENSUBTITLES_ENCRYPTED = stringPreferencesKey("opensubtitles_key_aes_gcm")
        private val KEY_DOH_PROVIDER = stringPreferencesKey("doh_dns_provider")
        private val KEY_AMOLED_PURE_BLACK = booleanPreferencesKey("amoled_pure_black_theme")
        private val KEY_DEFAULT_VIDEO_QUALITY = stringPreferencesKey("default_video_quality")
        private val KEY_PARENTAL_LOCK_ENABLED = booleanPreferencesKey("parental_lock_enabled")
        private val KEY_PARENTAL_PIN_HASH = stringPreferencesKey("parental_pin_sha256")
        private val KEY_DEFAULT_EQ_PRESET = stringPreferencesKey("default_eq_preset")
        private val KEY_RECENT_SEARCHES = stringPreferencesKey("recent_search_queries")
        private val KEY_FANART_ENCRYPTED = stringPreferencesKey("fanart_key_aes_gcm")
        private val KEY_TRAKT_ACCESS_ENCRYPTED = stringPreferencesKey("trakt_access_aes_gcm")
        private val KEY_TRAKT_REFRESH_ENCRYPTED = stringPreferencesKey("trakt_refresh_aes_gcm")
        private val KEY_CUSTOM_M3U_URLS = stringPreferencesKey("custom_m3u_playlist_urls")
        private val KEY_AUTOPLAY_NEXT_EPISODE = booleanPreferencesKey("autoplay_next_episode")
        private val KEY_SKIP_INTRO_ENABLED = booleanPreferencesKey("skip_intro_enabled")
        private val KEY_AUTO_SKIP_INTROS_RECAPS = booleanPreferencesKey("auto_skip_intros_recaps")
        private val KEY_AUDIO_SYNC_OFFSET_MS = stringPreferencesKey("player_audio_sync_offset_ms")
        private val KEY_MOVIES_SERIES_AUDIO_LANG = stringPreferencesKey("movies_series_audio_language")
        private val KEY_ANIME_AUDIO_MODE = stringPreferencesKey("anime_audio_mode")
        private val KEY_PROVIDERS_CONFIG_URL = stringPreferencesKey("providers_config_override_url")
        private val KEY_MOBILE_DATA_SAVER_ENABLED = booleanPreferencesKey("mobile_data_saver_enabled")
        private val KEY_MOBILE_DATA_SAVER_MAX_QUALITY = stringPreferencesKey("mobile_data_saver_max_quality")
        private val KEY_LAST_UPDATE_CHECK_MS = stringPreferencesKey("github_updater_last_check_ms")
        private val KEY_DISMISSED_UPDATE_TAG = stringPreferencesKey("github_updater_dismissed_tag")
        private val KEY_CUSTOM_JS_PLUGIN_REPOS = stringPreferencesKey("custom_js_plugin_repo_urls")
        private val KEY_DISABLED_JS_PLUGIN_IDS = stringPreferencesKey("disabled_js_plugin_ids")
    }
}
