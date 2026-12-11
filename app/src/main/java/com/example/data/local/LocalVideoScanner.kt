package com.example.data.local

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.example.data.repository.CinemetaRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class CleanedVideoMeta(
    val title: String,
    val year: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
)

data class LocalVideoItem(
    val uriString: String,
    val rawFileName: String,
    val cleanTitle: String,
    val year: String? = null,
    val folderName: String = "Device Videos",
    val durationMs: Long = 0L,
    val sizeBytes: Long = 0L,
    val posterUrl: String? = null,
    val matchedSubtitleUri: String? = null,
    val matchedSubtitleName: String? = null,
)

/**
 * Privacy-first, zero-permission-compliant local device video scanner.
 * - Uses Android Photo Picker (PickMultipleVisualMedia) and Storage Access Framework (SAF)
 *   for user-selected videos, folders, and sibling .srt/.vtt subtitle files.
 * - Also performs a safe non-crashing MediaStore query for app-accessible videos without
 *   requesting prohibited broad storage permissions.
 * - Cleans filenames and auto-matches posters via CinemetaRepository.
 */
class LocalVideoScanner(
    private val context: Context,
    private val cinemetaRepository: CinemetaRepository? = null,
) {
    suspend fun scanAccessibleMediaStoreVideos(): List<LocalVideoItem> = withContext(Dispatchers.IO) {
        val results = mutableListOf<LocalVideoItem>()
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
        )
        runCatching {
            context.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                "${MediaStore.Video.Media.DATE_MODIFIED} DESC",
            )?.use { cursor ->
                val idCol = cursor.getColumnIndex(MediaStore.Video.Media._ID)
                val nameCol = cursor.getColumnIndex(MediaStore.Video.Media.DISPLAY_NAME)
                val durCol = cursor.getColumnIndex(MediaStore.Video.Media.DURATION)
                val sizeCol = cursor.getColumnIndex(MediaStore.Video.Media.SIZE)
                val bucketCol = cursor.getColumnIndex(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)

                var count = 0
                while (cursor.moveToNext() && count < 100) {
                    if (idCol < 0 || nameCol < 0) break
                    val id = cursor.getLong(idCol)
                    val displayName = cursor.getString(nameCol).orEmpty()
                    if (displayName.isBlank()) continue
                    val contentUri = ContentUris.withAppendedId(
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                        id,
                    )
                    val cleaned = cleanVideoFilename(displayName)
                    val folder = if (bucketCol >= 0) {
                        cursor.getString(bucketCol)?.takeIf { it.isNotBlank() } ?: "Device Videos"
                    } else {
                        "Device Videos"
                    }
                    results += LocalVideoItem(
                        uriString = contentUri.toString(),
                        rawFileName = displayName,
                        cleanTitle = cleaned.title,
                        year = cleaned.year,
                        folderName = folder,
                        durationMs = if (durCol >= 0) cursor.getLong(durCol).coerceAtLeast(0L) else 0L,
                        sizeBytes = if (sizeCol >= 0) cursor.getLong(sizeCol).coerceAtLeast(0L) else 0L,
                    )
                    count++
                }
            }
        }
        results
    }

    suspend fun inspectPickedUris(uris: List<Uri>, folderLabel: String = "Picked Videos"): List<LocalVideoItem> =
        withContext(Dispatchers.IO) {
            uris.mapNotNull { uri ->
                runCatching {
                    val info = queryOpenableMeta(uri)
                    val rawName = info.first.ifBlank { uri.lastPathSegment.orEmpty().substringAfterLast('/') }
                    val cleaned = cleanVideoFilename(rawName)
                    LocalVideoItem(
                        uriString = uri.toString(),
                        rawFileName = rawName,
                        cleanTitle = cleaned.title,
                        year = cleaned.year,
                        folderName = folderLabel,
                        sizeBytes = info.second,
                    )
                }.getOrNull()
            }
        }

    suspend fun scanDocumentTree(treeUri: Uri): List<LocalVideoItem> = withContext(Dispatchers.IO) {
        val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?: return@withContext emptyList()
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
        val folderName = docId.substringAfterLast(':').substringAfterLast('/').ifBlank { "Selected Folder" }

        val videoRows = mutableListOf<Triple<Uri, String, Long>>()
        val subtitleByBaseName = mutableMapOf<String, Pair<String, String>>()

        runCatching {
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
            )
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                while (cursor.moveToNext()) {
                    if (idIdx < 0 || nameIdx < 0) continue
                    val childDocId = cursor.getString(idIdx) ?: continue
                    val name = cursor.getString(nameIdx).orEmpty()
                    val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx).orEmpty() else ""
                    val size = if (sizeIdx >= 0) cursor.getLong(sizeIdx).coerceAtLeast(0L) else 0L
                    val childUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childDocId)
                    val lower = name.lowercase()
                    when {
                        lower.endsWith(".srt") || lower.endsWith(".vtt") -> {
                            val base = name.substringBeforeLast('.').lowercase()
                            subtitleByBaseName[base] = childUri.toString() to name
                        }
                        mime.startsWith("video/") || VIDEO_EXTENSIONS.any { lower.endsWith(it) } -> {
                            videoRows += Triple(childUri, name, size)
                        }
                    }
                }
            }
        }

        videoRows.map { (uri, name, size) ->
            val cleaned = cleanVideoFilename(name)
            val base = name.substringBeforeLast('.').lowercase()
            val matchedSub = subtitleByBaseName[base]
            LocalVideoItem(
                uriString = uri.toString(),
                rawFileName = name,
                cleanTitle = cleaned.title,
                year = cleaned.year,
                folderName = folderName,
                sizeBytes = size,
                matchedSubtitleUri = matchedSub?.first,
                matchedSubtitleName = matchedSub?.second,
            )
        }
    }

    suspend fun hydratePosterForItem(item: LocalVideoItem): LocalVideoItem = withContext(Dispatchers.IO) {
        if (!item.posterUrl.isNullOrBlank() || cinemetaRepository == null) return@withContext item
        val query = item.cleanTitle.trim()
        if (query.length < 2) return@withContext item
        val movieHit = runCatching {
            cinemetaRepository.search(query, isSeries = false, limit = 5)
                .firstOrNull { !it.posterUrl.isNullOrBlank() }
        }.getOrNull()
        val seriesHit = if (movieHit == null) {
            runCatching {
                cinemetaRepository.search(query, isSeries = true, limit = 5)
                    .firstOrNull { !it.posterUrl.isNullOrBlank() }
            }.getOrNull()
        } else {
            null
        }
        val match = movieHit ?: seriesHit
        if (match?.posterUrl != null) item.copy(posterUrl = match.posterUrl) else item
    }

    private fun queryOpenableMeta(uri: Uri): Pair<String, Long> {
        var name = ""
        var size = 0L
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
            null,
            null,
            null,
        )?.use { c ->
            if (c.moveToFirst()) {
                val nIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sIdx = c.getColumnIndex(OpenableColumns.SIZE)
                if (nIdx >= 0) name = c.getString(nIdx).orEmpty()
                if (sIdx >= 0) size = c.getLong(sIdx).coerceAtLeast(0L)
            }
        }
        return name to size
    }

    companion object {
        private val VIDEO_EXTENSIONS = listOf(".mp4", ".mkv", ".webm", ".avi", ".mov", ".m4v", ".ts")
        private val YEAR_REGEX = Regex("""\b(19\d{2}|20\d{2})\b""")
        private val EPISODE_REGEX = Regex("""(?i)\bS(\d{1,2})E(\d{1,2})\b""")
        private val JUNK_TOKENS = Regex(
            """(?i)\b(2160p|1080p|720p|480p|4k|uhd|hdr|hdr10|dv|web[-.\s]?dl|webrip|bluray|brrip|dvdrip|hdrip|remux|x264|x265|h264|h265|hevc|av1|aac|ac3|ddp5\.?1|atmos|10bit|dual[\s.-]?audio|hindi|english|subbed|dubbed|yts|rarbg|amzn|nf|proper|repack|extended|uncut)\b.*""",
        )

        /**
         * Strips file extensions, release tags, resolutions, codecs, and brackets from local video filenames.
         * Example: "Dune.Part.Two.2024.1080p.WEB-DL.x264.mkv" -> CleanedVideoMeta("Dune Part Two", "2024")
         */
        fun cleanVideoFilename(rawFileName: String): CleanedVideoMeta {
            val withoutExt = rawFileName.substringBeforeLast('.')
            val normalized = withoutExt
                .replace(Regex("""\[[^\]]*]"""), " ")
                .replace(Regex("""\([^)]*\)"""), " ")
                .replace('.', ' ')
                .replace('_', ' ')
                .replace('-', ' ')
                .replace(Regex("""\s+"""), " ")
                .trim()

            val epMatch = EPISODE_REGEX.find(normalized)
            val season = epMatch?.groupValues?.getOrNull(1)?.toIntOrNull()
            val episode = epMatch?.groupValues?.getOrNull(2)?.toIntOrNull()

            val yearMatch = YEAR_REGEX.find(normalized)
            val year = yearMatch?.groupValues?.getOrNull(1)

            var cut = normalized
            if (epMatch != null) {
                cut = cut.substring(0, epMatch.range.first).trim()
            }
            val yearInCut = YEAR_REGEX.find(cut)
            if (yearInCut != null && yearInCut.range.first > 1) {
                cut = cut.substring(0, yearInCut.range.first).trim()
            }
            cut = cut.replace(JUNK_TOKENS, "").replace(Regex("""\s+"""), " ").trim()

            val finalTitle = cut.ifBlank { withoutExt.ifBlank { "Local Video" } }
            return CleanedVideoMeta(
                title = finalTitle,
                year = year,
                season = season,
                episode = episode,
            )
        }
    }
}
