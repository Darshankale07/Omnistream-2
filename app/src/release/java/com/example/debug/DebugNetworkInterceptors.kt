package com.example.debug

import okhttp3.OkHttpClient

/**
 * Release no-op stub: OkHttp logging interceptor is excluded from release builds.
 */
object DebugNetworkInterceptors {
    fun attachDebugLogging(builder: OkHttpClient.Builder): OkHttpClient.Builder = builder
}
