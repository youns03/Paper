package com.example.data.ai

import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.Inet4Address
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/**
 * Optional DNS-over-HTTPS fallback interface used strictly for
 * [GeminiApiDns.GEMINI_API_HOST] when system DNS fails (e.g. broken ISP DNS,
 * Private DNS timeout, or transient resolver failure).
 *
 * No API key, document content, or user data is ever sent to a DoH resolver.
 */
internal interface DohResolver {
    fun resolveIpv4(hostname: String): List<InetAddress>
}

/**
 * Public DNS-over-HTTPS JSON resolver using IP-literal TLS endpoints
 * (Google 8.8.8.8 and Cloudflare 1.1.1.1, both covered by valid IP SAN certs).
 */
internal class PublicDohResolver(
    private val clientProvider: () -> OkHttpClient = { defaultDohClient }
) : DohResolver {

    constructor(httpClient: OkHttpClient) : this({ httpClient })

    override fun resolveIpv4(hostname: String): List<InetAddress> {
        if (!hostname.equals(GeminiApiDns.GEMINI_API_HOST, ignoreCase = true)) return emptyList()
        val endpoints = listOf(
            "https://8.8.8.8/resolve?name=$hostname&type=A",
            "https://1.1.1.1/dns-query?name=$hostname&type=A"
        )
        for (url in endpoints) {
            val resolved = runCatching { queryEndpoint(url) }.getOrDefault(emptyList())
            if (resolved.isNotEmpty()) return resolved
        }
        return emptyList()
    }

    private fun queryEndpoint(url: String): List<InetAddress> {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/dns-json")
            .get()
            .build()
        return clientProvider().newCall(request).execute().use { response ->
            if (!response.isSuccessful) return emptyList()
            val body = response.body?.string().orEmpty()
            parseIpv4Answers(body)
        }
    }

    companion object {
        private val defaultDohClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.SECONDS)
                .callTimeout(8, TimeUnit.SECONDS)
                .build()
        }
        // Escape ']' and '}' explicitly for Android's ICU regex engine (OpenJDK allows bare '}'
        // while Android throws PatternSyntaxException in <clinit>).
        private val ANSWER_ARRAY_REGEX = Regex(
            "\"Answer\"\\s*:\\s*\\[(.*?)\\]",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        )
        private val ANSWER_OBJECT_REGEX = Regex("\\{[^{}]+\\}")
        private val TYPE_ONE_REGEX = Regex("\"type\"\\s*:\\s*1\\b")
        private val DATA_IP_REGEX = Regex("\"data\"\\s*:\\s*\"([0-9]{1,3}(?:\\.[0-9]{1,3}){3})\"")

        internal fun parseIpv4Answers(jsonBody: String): List<InetAddress> {
            val answerSection = ANSWER_ARRAY_REGEX.find(jsonBody)?.groupValues?.getOrNull(1)
                ?: return emptyList()
            return buildList {
                ANSWER_OBJECT_REGEX.findAll(answerSection).forEach { match ->
                    val obj = match.value
                    if (!TYPE_ONE_REGEX.containsMatchIn(obj)) return@forEach
                    val ip = DATA_IP_REGEX.find(obj)?.groupValues?.getOrNull(1) ?: return@forEach
                    if (!isPublicIpv4Literal(ip)) return@forEach
                    runCatching { InetAddress.getByName(ip) }
                        .getOrNull()
                        ?.takeIf { it is Inet4Address }
                        ?.let { add(it) }
                }
            }.distinct()
        }

        internal fun isPublicIpv4Literal(ip: String): Boolean {
            val parts = ip.split('.')
            if (parts.size != 4) return false
            val octets = parts.map { it.toIntOrNull() ?: return false }
            if (octets.any { it !in 0..255 }) return false
            val (a, b) = octets[0] to octets[1]
            // Reject unspecified, loopback, private, link-local, carrier-grade NAT, and multicast/reserved.
            if (a == 0 || a == 10 || a == 127 || a >= 224) return false
            if (a == 169 && b == 254) return false
            if (a == 172 && b in 16..31) return false
            if (a == 192 && b == 168) return false
            if (a == 100 && b in 64..127) return false
            return true
        }
    }
}

/**
 * Resilient DNS policy exclusively for Gemini Developer API:
 *
 * 1. System DNS first, preferring IPv4 ahead of IPv6 while retaining IPv6 fallback
 *    (IPv6-only networks are preserved untouched).
 * 2. One brief system DNS retry on transient UnknownHostException.
 * 3. Optional DNS-over-HTTPS fallback (Google 8.8.8.8 / Cloudflare 1.1.1.1) when
 *    system DNS fails due to broken ISP DNS or Private DNS issues.
 * 4. Bounded stale-cache reuse during short mid-job DNS blips on long PDFs.
 */
internal class GeminiApiDns(
    private val delegate: Dns = Dns.SYSTEM,
    private val dohResolver: DohResolver? = null,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val retryPauseMs: Long = 150L,
    private val cacheTtlMs: Long = 5 * 60_000L,
    private val staleMaxAgeMs: Long = 15 * 60_000L
) : Dns {

    private data class CachedEntry(val addresses: List<InetAddress>, val savedAtMs: Long)

    @Volatile
    private var cachedGeminiAddresses: CachedEntry? = null

    fun clearCache() {
        cachedGeminiAddresses = null
    }

    override fun lookup(hostname: String): List<InetAddress> {
        if (!hostname.equals(GEMINI_API_HOST, ignoreCase = true)) {
            return delegate.lookup(hostname)
        }

        val now = clockMs()
        val cached = cachedGeminiAddresses
        if (cached != null && (now - cached.savedAtMs) in 0 until cacheTtlMs) {
            return cached.addresses
        }

        var lastError: UnknownHostException? = null
        repeat(2) { attempt ->
            try {
                val systemAddresses = delegate.lookup(hostname)
                if (systemAddresses.isNotEmpty()) {
                    val ordered = preferIpv4(systemAddresses)
                    cachedGeminiAddresses = CachedEntry(ordered, clockMs())
                    return ordered
                }
            } catch (error: UnknownHostException) {
                lastError = error
                if (attempt == 0 && retryPauseMs > 0L) {
                    runCatching { Thread.sleep(retryPauseMs) }
                }
            }
        }

        // System DNS failed — try DNS-over-HTTPS fallback if configured.
        val dohAddresses = runCatching { dohResolver?.resolveIpv4(hostname).orEmpty() }
            .getOrDefault(emptyList())
        if (dohAddresses.isNotEmpty()) {
            val ordered = preferIpv4(dohAddresses)
            cachedGeminiAddresses = CachedEntry(ordered, clockMs())
            return ordered
        }

        // Last resort during a brief DNS blip mid-job: reuse recently verified addresses.
        if (cached != null && (clockMs() - cached.savedAtMs) in 0 until staleMaxAgeMs) {
            return cached.addresses
        }

        throw UnknownHostException(
            lastError?.message
                ?: "Unable to resolve host \"$hostname\": No address associated with hostname"
        )
    }

    private fun preferIpv4(addresses: List<InetAddress>): List<InetAddress> {
        val ipv4 = addresses.filterIsInstance<Inet4Address>()
        if (ipv4.isEmpty()) return addresses
        val ipv6AndOther = addresses.filterNot { it is Inet4Address }
        return ipv4 + ipv6AndOther
    }

    companion object {
        const val GEMINI_API_HOST = "generativelanguage.googleapis.com"
    }
}
