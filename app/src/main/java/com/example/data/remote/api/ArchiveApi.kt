package com.example.data.remote.api

import com.example.data.remote.dto.ArchiveMetadataResponseDto
import com.example.data.remote.dto.ArchiveSearchResponseDto
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query

interface ArchiveApi {
    @GET("advancedsearch.php")
    suspend fun searchMovies(
        @Query("q") query: String,
        @Query("fl[]") fields: List<String> = DEFAULT_FIELDS,
        @Query("sort[]") sort: String = "downloads desc",
        @Query("rows") rows: Int = 25,
        @Query("page") page: Int = 1,
        @Query("output") output: String = "json",
    ): ArchiveSearchResponseDto

    @GET("metadata/{identifier}")
    suspend fun getMetadata(
        @Path("identifier") identifier: String,
    ): ArchiveMetadataResponseDto

    companion object {
        const val ANTI_CLIP_AND_BORROW_FIREWALL: String =
            "NOT collection:(inlibrary OR printdisabled) " +
                "NOT subject:(gameplay OR gaming OR walkthrough OR amv OR review OR reaction)"

        fun buildCleanMovieSearchQuery(userQuery: String? = null): String {
            val cleaned = userQuery?.trim()?.replace("\"", "")?.takeIf { it.isNotEmpty() }
            val base = "mediatype:(movies) AND format:(\"MPEG4\" OR \"h.264\" OR \"Matroska\") $ANTI_CLIP_AND_BORROW_FIREWALL"
            return if (cleaned != null) {
                "$base AND (title:($cleaned) OR description:($cleaned))"
            } else {
                "collection:(feature_films OR classic_tv) AND $base"
            }
        }

        val DEFAULT_FIELDS = listOf(
            "identifier",
            "title",
            "description",
            "year",
            "runtime",
            "mediatype",
            "collection",
            "subject",
        )
    }
}
