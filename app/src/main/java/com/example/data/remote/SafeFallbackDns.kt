package com.example.data.remote

import com.example.core.AppLogger
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Supported DNS-over-HTTPS (DoH) resolver profiles configurable in Settings -> Advanced.
 */
enum class DohProviderOption(
    val id: String,
    val label: String,
    val dohUrl: String?,
    val bootstrapIps: List<String>,
) {
    SYSTEM(
        id = "system",
        label = "System DNS (Off)",
        dohUrl = null,
        bootstrapIps = emptyList(),
    ),
    CLOUDFLARE(
        id = "cloudflare",
        label = "Cloudflare (1.1.1.1)",
        dohUrl = "https://cloudflare-dns.com/dns-query",
        bootstrapIps = listOf("1.1.1.1", "1.0.0.1"),
    ),
    GOOGLE(
        id = "google",
        label = "Google (8.8.8.8)",
        dohUrl = "https://dns.google/dns-query",
        bootstrapIps = listOf("8.8.8.8", "8.8.4.4"),
    ),
    ADGUARD(
        id = "adguard",
        label = "AdGuard DNS",
        dohUrl = "https://dns.adguard-dns.com/dns-query",
        bootstrapIps = listOf("94.140.14.14", "94.140.15.15"),
    ),
    QUAD9(
        id = "quad9",
        label = "Quad9 (9.9.9.9)",
        dohUrl = "https://dns.quad9.net/dns-query",
        bootstrapIps = listOf("9.9.9.9", "149.112.112.112"),
    );

    companion object {
        fun fromIdOrDefault(raw: String?): DohProviderOption {
            val clean = raw?.trim()?.lowercase().orEmpty()
            return entries.firstOrNull { it.id == clean || it.name.equals(clean, ignoreCase = true) }
                ?: CLOUDFLARE
        }
    }
}

/**
 * Factory for building encrypted DNS-over-HTTPS (DoH) [Dns] resolvers with automatic fallback
 * to [Dns.SYSTEM] so ISP-level DNS blocks on streaming domains are bypassed transparently.
 */
object SecureDnsProvider {

    fun createBootstrapClient(): OkHttpClient = OkHttpClient.Builder()
        .connectionSpecs(listOf(NetworkSecurity.strictTlsConnectionSpec))
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .build()

    fun buildDns(
        option: DohProviderOption = DohProviderOption.CLOUDFLARE,
        bootstrapClient: OkHttpClient = createBootstrapClient(),
        fallbackDns: Dns = Dns.SYSTEM,
    ): Dns {
        val url = option.dohUrl ?: return fallbackDns
        val bootstrapAddresses = option.bootstrapIps.mapNotNull { ip ->
            runCatching { InetAddress.getByName(ip) }.getOrNull()
        }
        val doh = DnsOverHttps.Builder()
            .client(bootstrapClient)
            .url(url.toHttpUrl())
            .bootstrapDnsHosts(bootstrapAddresses)
            .includeIPv6(false)
            .build()
        return SafeFallbackDns(primaryDns = doh, fallbackDns = fallbackDns)
    }
}

/**
 * Fault-tolerant DNS wrapper around OkHttp DNS-over-HTTPS (DoH).
 * Immediately falls back to [fallbackDns] (`Dns.SYSTEM`) whenever the primary DoH resolver
 * throws [IOException] or [UnknownHostException] or returns an empty address list.
 */
class SafeFallbackDns(
    private val primaryDns: Dns,
    private val fallbackDns: Dns = Dns.SYSTEM,
) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        if (hostname.isBlank()) {
            throw UnknownHostException("Hostname is blank")
        }
        return try {
            val resolved = primaryDns.lookup(hostname)
            if (resolved.isNotEmpty()) {
                resolved
            } else {
                fallbackDns.lookup(hostname)
            }
        } catch (e: UnknownHostException) {
            AppLogger.w("SafeFallbackDns", "Primary DoH UnknownHostException for $hostname; falling back to system DNS", e)
            fallbackDns.lookup(hostname)
        } catch (e: IOException) {
            AppLogger.w("SafeFallbackDns", "Primary DoH IOException for $hostname; falling back to system DNS", e)
            fallbackDns.lookup(hostname)
        } catch (e: RuntimeException) {
            AppLogger.w("SafeFallbackDns", "Primary DoH runtime error for $hostname; falling back to system DNS", e)
            fallbackDns.lookup(hostname)
        }
    }
}

/**
 * Hot-swappable DNS delegate used by [NetworkModule] so changing DoH provider in Settings
 * updates live OkHttp lookups immediately without restarting the app.
 */
class DynamicSafeFallbackDns(
    initialOption: DohProviderOption = DohProviderOption.CLOUDFLARE,
    private val fallbackDns: Dns = Dns.SYSTEM,
) : Dns {

    private val bootstrapClient: OkHttpClient = SecureDnsProvider.createBootstrapClient()

    private val activeOptionRef = AtomicReference(initialOption)
    private val activeDnsRef = AtomicReference<Dns>(buildDelegate(initialOption))

    val currentOption: DohProviderOption
        get() = activeOptionRef.get()

    fun setProvider(option: DohProviderOption) {
        if (activeOptionRef.getAndSet(option) != option) {
            activeDnsRef.set(buildDelegate(option))
        }
    }

    override fun lookup(hostname: String): List<InetAddress> =
        activeDnsRef.get().lookup(hostname)

    private fun buildDelegate(option: DohProviderOption): Dns =
        SecureDnsProvider.buildDns(
            option = option,
            bootstrapClient = bootstrapClient,
            fallbackDns = fallbackDns,
        )
}
