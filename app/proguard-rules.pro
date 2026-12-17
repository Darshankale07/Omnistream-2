# OmniStream ProGuard / R8 Rules

# Strip all android.util.Log and AppLogger calls in release builds
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
    public static int e(...);
    public static int wtf(...);
}
-assumenosideeffects class com.example.core.AppLogger {
    public void d(...);
    public void w(...);
    public void e(...);
}

# Preserve generic signatures and runtime annotations required by Retrofit & Moshi KotlinJsonAdapterFactory
-keepattributes Signature, InnerClasses, EnclosingMethod, RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations, AnnotationDefault
-keep class kotlin.Metadata { *; }

# Keep Retrofit service interfaces (TMDB, Archive.org, IPTV-org, AniList)
-keep interface com.example.data.remote.api.** { *; }
-keep interface com.example.anime.data.remote.anilist.** { *; }

# Keep all Moshi DTOs (Cinemeta, IMDb Suggestion, TMDB, TVmaze, Archive, IPTV), AniList GraphQL models, RemoteConfig/StreamOrchestrator/Enrichment models, and cached domain models
-keep class com.example.data.remote.dto.** { *; }
-keep class com.example.data.remote.enrichment.** { *; }
-keep class com.example.data.remote.provider.** { *; }
-keep class com.example.data.remote.provider.Stremio* { *; }
-keep class com.example.data.remote.subtitles.** { *; }
-keep class com.example.data.remote.DohProviderOption { *; }
-keep class com.example.core.DebridServiceType { *; }
-keep class com.example.data.repository.Cached*Dto { *; }
-keep class com.example.data.repository.*Dto { *; }
-keep class com.example.anime.data.remote.** { *; }
-keep class com.example.anime.data.remote.anilist.** { *; }
-keep class com.example.anime.data.remote.config.** { *; }
-keep class com.example.anime.data.remote.provider.** { *; }
-keep class com.example.domain.model.** { *; }
-keep class com.example.anime.domain.model.** { *; }
-keep class com.example.ui.player.Subtitle*Option { *; }
-keep class com.example.ui.player.Embedded*Option { *; }
-keep class com.example.ui.player.OttAspectRatioMode { *; }
-keepclassmembers enum com.example.domain.model.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepclassmembers enum com.example.anime.domain.model.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Keep Moshi reflective & generated adapters and @Json / @JsonClass / @JsonQualifier / @FromJson / @ToJson annotated types
-keep class * extends com.squareup.moshi.JsonAdapter { *; }
-keep class com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory { *; }
-keep @com.squareup.moshi.JsonClass class * { *; }
-keep @com.squareup.moshi.JsonQualifier interface * { *; }
-keepclassmembers class * {
    @com.squareup.moshi.Json <fields>;
    @com.squareup.moshi.Json <methods>;
    @com.squareup.moshi.FromJson *;
    @com.squareup.moshi.ToJson *;
}

# Keep Media3 player, download service, audio background service, WorkManager workers, and HTTP data source classes
-keep class androidx.media3.** { *; }
-keep class androidx.media3.exoplayer.offline.** { *; }
-keep class com.example.data.download.DownloadedSubtitleTrack { *; }
-keep class com.example.data.download.PendingSubtitleDownloadDto { *; }
-keep class com.example.data.download.DownloadCustomHeadersDto { *; }
-keep class com.example.data.download.DownloadStreamKeySpec { *; }
-keep class com.example.data.download.OmniDownloadService { *; }
-keep class com.example.data.download.OmniDownloadEngine { *; }
-keep class com.example.data.download.DownloadTrackInspector { *; }
-keep class com.example.data.download.InspectedAdaptiveTracks { *; }
-keep class com.example.data.download.SubtitleDownloadWorker { *; }
-keep class com.example.data.download.OfflineDownload* { *; }
-keep class com.example.data.download.Download* { *; }
-keep class com.example.data.local.entity.OfflineDownloadEntity { *; }
-keep class com.example.data.remote.provider.MovieBox* { *; }
-keep class com.example.ui.player.OmniAudioPlaybackService { *; }
-keep class com.example.ui.player.PlayerUiState { *; }
-keep class com.example.ui.player.WatchPresentationMode { *; }
-keep class com.example.ui.player.SubtitleStylePreferences { *; }
-keep class com.example.ui.player.WatchParty* { *; }
-keep class com.example.ui.player.AudioDsp* { *; }
-keep class com.example.ui.player.VideoCalibrationState { *; }
-keep class com.example.ui.player.AbRepeatLoopState { *; }
-keep class com.example.ui.player.SleepTimerOption { *; }
-keep class com.example.data.remote.subtitles.OpenSubtitlesV1* { *; }

# Keep Room database, entities, and DAOs
-keep class * extends androidx.room.RoomDatabase { *; }
-keep class com.example.data.local.OmniDatabase { *; }
-keep class com.example.data.local.entity.** { *; }
-keep class com.example.data.local.dao.** { *; }
-keep class com.example.anime.data.local.entity.** { *; }
-keep class com.example.anime.data.local.dao.** { *; }
-keepclassmembers enum com.example.data.local.entity.ContentReactionType {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Keep on-device recommendation & EWMA mirror health models
-keep class com.example.domain.recommendation.** { *; }
-keepclassmembers enum com.example.domain.recommendation.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keep class com.example.data.remote.provider.MirrorHealthScorer { *; }
-keep class com.example.data.remote.provider.MirrorHealthScorer$** { *; }

# Keep NextLib FFmpeg software decoder extensions & JNI hooks
-keep class io.github.anilbeesetti.nextlib.** { *; }
-dontwarn io.github.anilbeesetti.nextlib.**

# Keep OkHttp DNS-over-HTTPS and OmniStream Encrypted DNS resolvers
-keep class okhttp3.dnsoverhttps.** { *; }
-keep class com.example.data.remote.SecureDnsProvider { *; }
-keep class com.example.data.remote.DynamicSafeFallbackDns { *; }
-keep class com.example.data.remote.SafeFallbackDns { *; }

# Keep offline AniList/MAL/Kitsu/IMDb mapping table and bundled providers.json models
-keep class com.example.anime.data.remote.anilist.AnimeCrossIdMapping { *; }
-keep class com.example.anime.data.remote.anilist.AnimeIdMappingRepository { *; }
-keepclassmembers enum com.example.anime.data.remote.config.ProviderConfigSource {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepclassmembers enum com.example.data.remote.provider.ProviderHealthItemStatus {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepclassmembers enum com.example.data.remote.provider.ProviderHealthCategory {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Keep AniSkip, IntroDB skip-segment DTOs, Room cache DTOs, and Next-Episode pre-resolution models
-keep class com.example.data.remote.subtitles.AniSkipResponseDto { *; }
-keep class com.example.data.remote.subtitles.AniSkipResultItemDto { *; }
-keep class com.example.data.remote.subtitles.AniSkipIntervalDto { *; }
-keep class com.example.data.remote.subtitles.IntroDbSegmentsResponseDto { *; }
-keep class com.example.data.remote.subtitles.IntroDbSegmentDto { *; }
-keep class com.example.data.remote.subtitles.CachedSkipSegmentDto { *; }
-keep class com.example.data.remote.subtitles.SkipSegment { *; }
-keep class com.example.data.remote.subtitles.SkipSegmentsRepository { *; }
-keepclassmembers enum com.example.data.remote.subtitles.SkipSegmentType {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keep class com.example.ui.player.NextEpisodePreloadCache { *; }
-keep class com.example.ui.player.PreResolvedEpisodeEntry { *; }

# Keep GitHub Releases In-App Updater DTOs, Backup/Restore models, Mobile Data Saver, and PiP Action bus
-keep class com.example.core.GitHubReleaseDto { *; }
-keep class com.example.core.GitHubReleaseAssetDto { *; }
-keep class com.example.core.AppUpdateInfo { *; }
-keep class com.example.core.AppUpdateUiState { *; }
-keep class com.example.core.AppUpdateUiState$** { *; }
-keep class com.example.core.AppUpdateRepository { *; }
-keep class com.example.core.AppUpdateInstaller { *; }
-keep class com.example.core.ApkInstallStatusReceiver { *; }
-keep class com.example.core.ApkInstallSessionEvent { *; }
-keep class com.example.core.ApkInstallSessionEvent$** { *; }
-keep class com.example.core.InstalledAppVersion { *; }
-keep class com.example.core.ApkArchiveMetadata { *; }
-keep class com.example.core.ApkValidationResult { *; }
-keep class com.example.core.ApkValidationResult$** { *; }
-keep class com.example.core.SemverComparator { *; }
-keep class com.example.core.ApkInstallerHelper { *; }
-keep class com.example.core.ApkInstallLaunchResult { *; }
-keep class com.example.core.ApkInstallLaunchResult$** { *; }
-keep class com.example.core.SettingsBackupManager { *; }
-keep class com.example.core.BackupRestoreSummary { *; }
-keep class com.example.core.MobileDataSaverPolicy { *; }
-keep class com.example.core.NetworkMeteredSnapshot { *; }
-keep class com.example.ui.player.PipActionController { *; }
-keepclassmembers enum com.example.ui.player.PipRemoteCommand {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Keep QuickJS-kt native JNI bridge, kotlin.Unit, Jsoup HTML parser, org.json, and OmniStream Nuvio JS Plugin Engine & models
-keep class kotlin.Unit { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}
-keep class com.dokar.quickjs.** { *; }
-keepclassmembers class com.dokar.quickjs.** { *; }
-dontwarn com.dokar.quickjs.**
-keep class org.jsoup.** { *; }
-dontwarn org.jsoup.**
-keep class org.json.** { *; }
-keep class com.example.data.remote.provider.jsplugin.** { *; }
-keepclassmembers class com.example.data.remote.provider.jsplugin.** { *; }
-keepclassmembers enum com.example.data.remote.provider.jsplugin.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}




