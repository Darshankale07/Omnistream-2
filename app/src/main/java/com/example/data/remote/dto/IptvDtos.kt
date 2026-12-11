package com.example.data.remote.dto

import com.squareup.moshi.Json

data class IptvChannelDto(
    val id: String,
    val name: String,
    val country: String? = null,
    val languages: List<String> = emptyList(),
    val categories: List<String> = emptyList(),
    @Json(name = "is_nsfw") val isNsfw: Boolean? = false,
    val logo: String? = null,
    val website: String? = null,
)

data class IptvStreamDto(
    val channel: String? = null,
    val title: String? = null,
    val url: String? = null,
    val quality: String? = null,
    val status: String? = null,
)
