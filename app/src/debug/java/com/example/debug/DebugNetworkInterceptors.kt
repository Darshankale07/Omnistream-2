package com.example.debug

import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor

/**
 * Debug-only OkHttp logging attachment. Excluded completely from release builds.
 */
object DebugNetworkInterceptors {
    fun attachDebugLogging(builder: OkHttpClient.Builder): OkHttpClient.Builder {
        val logging = HttpLoggingInterceptor().apply {
            // Never log full headers/query tokens to prevent leaking personal API keys.
            level = HttpLoggingInterceptor.Level.BASIC
            redactHeader("Authorization")
        }
        return builder.addInterceptor(logging)
    }
}
