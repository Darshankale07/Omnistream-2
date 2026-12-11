package com.example.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

data class TraktDeviceCodeSession(
    val deviceCode: String,
    val userCode: String,
    val verificationUrl: String,
    val expiresInSec: Int,
    val intervalSec: Int,
)

sealed interface TraktTokenPollResult {
    data class Authorized(val accessToken: String, val refreshToken: String) : TraktTokenPollResult
    data object Pending : TraktTokenPollResult
    data object Expired : TraktTokenPollResult
    data class Error(val message: String) : TraktTokenPollResult
}

/**
 * Real Trakt.tv OAuth2 Device Code client (RFC 8628).
 * Never embeds hardcoded OAuth secrets; requires user-supplied Trakt app credentials
 * and persists tokens exclusively via SecureSettingsStore (AES-256-GCM).
 */
class TraktDeviceAuthClient(
    private val httpClient: OkHttpClient,
) {
    suspend fun requestDeviceCode(clientId: String): Result<TraktDeviceCodeSession> =
        withContext(Dispatchers.IO) {
            val cleanClientId = clientId.trim()
            if (cleanClientId.isEmpty()) {
                return@withContext Result.failure(IllegalArgumentException("Trakt Client ID is required."))
            }
            runCatching {
                val payload = JSONObject().put("client_id", cleanClientId).toString()
                val req = Request.Builder()
                    .url(DEVICE_CODE_URL)
                    .header("Content-Type", "application/json")
                    .header("trakt-api-version", "2")
                    .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful || body.isBlank()) {
                        error("Trakt returned HTTP ${resp.code}")
                    }
                    parseDeviceCodeResponse(body)
                }
            }
        }

    suspend fun pollForToken(
        deviceCode: String,
        clientId: String,
        clientSecret: String,
    ): TraktTokenPollResult = withContext(Dispatchers.IO) {
        val cleanCode = deviceCode.trim()
        val cleanId = clientId.trim()
        val cleanSecret = clientSecret.trim()
        if (cleanCode.isEmpty() || cleanId.isEmpty() || cleanSecret.isEmpty()) {
            return@withContext TraktTokenPollResult.Error("Client ID, Secret, and Device Code are required.")
        }
        runCatching {
            val payload = JSONObject()
                .put("code", cleanCode)
                .put("client_id", cleanId)
                .put("client_secret", cleanSecret)
                .toString()
            val req = Request.Builder()
                .url(DEVICE_TOKEN_URL)
                .header("Content-Type", "application/json")
                .header("trakt-api-version", "2")
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                when (resp.code) {
                    200 -> {
                        val json = JSONObject(resp.body?.string().orEmpty())
                        val access = json.optString("access_token").trim()
                        val refresh = json.optString("refresh_token").trim()
                        if (access.isNotBlank()) {
                            TraktTokenPollResult.Authorized(access, refresh)
                        } else {
                            TraktTokenPollResult.Error("Missing access token in response.")
                        }
                    }
                    400 -> TraktTokenPollResult.Pending
                    410, 418 -> TraktTokenPollResult.Expired
                    429 -> TraktTokenPollResult.Pending
                    else -> TraktTokenPollResult.Error("Authorization failed (HTTP ${resp.code}).")
                }
            }
        }.getOrElse { TraktTokenPollResult.Error("Network error while contacting Trakt.") }
    }

    internal fun parseDeviceCodeResponse(body: String): TraktDeviceCodeSession {
        val json = JSONObject(body)
        val deviceCode = json.optString("device_code").trim()
        val userCode = json.optString("user_code").trim()
        val verificationUrl = UrlSecurity.sanitizeHttpsUrlOrNull(json.optString("verification_url"))
            ?: "https://trakt.tv/activate"
        require(deviceCode.isNotBlank() && userCode.isNotBlank()) {
            "Invalid Trakt device code payload"
        }
        return TraktDeviceCodeSession(
            deviceCode = deviceCode,
            userCode = userCode,
            verificationUrl = verificationUrl,
            expiresInSec = json.optInt("expires_in", 600).coerceAtLeast(60),
            intervalSec = json.optInt("interval", 5).coerceIn(2, 30),
        )
    }

    companion object {
        private const val DEVICE_CODE_URL = "https://api.trakt.tv/oauth/device/code"
        private const val DEVICE_TOKEN_URL = "https://api.trakt.tv/oauth/device/token"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
