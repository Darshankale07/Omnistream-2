package com.example.data.remote.dto

import com.squareup.moshi.FromJson
import com.squareup.moshi.JsonQualifier
import com.squareup.moshi.JsonReader
import com.squareup.moshi.ToJson

@Retention(AnnotationRetention.RUNTIME)
@JsonQualifier
annotation class FlexibleString

@Retention(AnnotationRetention.RUNTIME)
@JsonQualifier
annotation class FlexibleStringList

/**
 * Archive.org metadata fields can arrive as either a JSON string or an array of strings.
 */
class FlexibleStringAdapter {
    @FromJson
    @FlexibleString
    fun fromJson(reader: JsonReader): String? {
        return when (reader.peek()) {
            JsonReader.Token.STRING -> reader.nextString()
            JsonReader.Token.NUMBER -> reader.nextString()
            JsonReader.Token.BEGIN_ARRAY -> {
                val values = mutableListOf<String>()
                reader.beginArray()
                while (reader.hasNext()) {
                    when (reader.peek()) {
                        JsonReader.Token.STRING, JsonReader.Token.NUMBER -> values.add(reader.nextString())
                        else -> reader.skipValue()
                    }
                }
                reader.endArray()
                values.firstOrNull()
            }
            JsonReader.Token.NULL -> {
                reader.nextNull<Unit>()
                null
            }
            else -> {
                reader.skipValue()
                null
            }
        }
    }

    @ToJson
    fun toJson(@FlexibleString value: String?): String? = value
}

/**
 * Parses Archive.org multi-value fields (`collection`, `subject`) that arrive as either a string or array.
 */
class FlexibleStringListAdapter {
    @FromJson
    @FlexibleStringList
    fun fromJson(reader: JsonReader): List<String> {
        return when (reader.peek()) {
            JsonReader.Token.STRING -> listOf(reader.nextString())
            JsonReader.Token.NUMBER -> listOf(reader.nextString())
            JsonReader.Token.BEGIN_ARRAY -> {
                val values = mutableListOf<String>()
                reader.beginArray()
                while (reader.hasNext()) {
                    when (reader.peek()) {
                        JsonReader.Token.STRING, JsonReader.Token.NUMBER -> values.add(reader.nextString())
                        else -> reader.skipValue()
                    }
                }
                reader.endArray()
                values
            }
            JsonReader.Token.NULL -> {
                reader.nextNull<Unit>()
                emptyList()
            }
            else -> {
                reader.skipValue()
                emptyList()
            }
        }
    }

    @ToJson
    fun toJson(@FlexibleStringList value: List<String>): List<String> = value
}

data class ArchiveSearchResponseDto(
    val response: ArchiveSearchBodyDto? = null,
)

data class ArchiveSearchBodyDto(
    val docs: List<ArchiveSearchDocDto> = emptyList(),
)

data class ArchiveSearchDocDto(
    val identifier: String,
    @FlexibleString val title: String? = null,
    @FlexibleString val description: String? = null,
    @FlexibleString val year: String? = null,
    @FlexibleString val runtime: String? = null,
    @FlexibleString val mediatype: String? = null,
    @FlexibleStringList val collection: List<String> = emptyList(),
    @FlexibleStringList val subject: List<String> = emptyList(),
)

data class ArchiveMetadataResponseDto(
    val server: String? = null,
    val dir: String? = null,
    val metadata: ArchiveItemMetadataDto? = null,
    val files: List<ArchiveFileDto> = emptyList(),
)

data class ArchiveItemMetadataDto(
    val identifier: String? = null,
    @FlexibleString val title: String? = null,
    @FlexibleString val description: String? = null,
    @FlexibleString val mediatype: String? = null,
    @FlexibleString val year: String? = null,
    @FlexibleString val runtime: String? = null,
    @FlexibleStringList val collection: List<String> = emptyList(),
    @FlexibleStringList val subject: List<String> = emptyList(),
)

data class ArchiveFileDto(
    val name: String? = null,
    val source: String? = null,
    val format: String? = null,
    @FlexibleString val length: String? = null,
    @FlexibleString val size: String? = null,
)
