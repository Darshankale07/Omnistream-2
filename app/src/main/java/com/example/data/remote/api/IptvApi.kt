package com.example.data.remote.api

import com.example.data.remote.dto.IptvChannelDto
import com.example.data.remote.dto.IptvStreamDto
import retrofit2.http.GET

interface IptvApi {
    @GET("channels.json")
    suspend fun getChannels(): List<IptvChannelDto>

    @GET("streams.json")
    suspend fun getStreams(): List<IptvStreamDto>
}
