package com.example.data.ai

import okhttp3.Dns
import java.net.Inet4Address
import java.net.InetAddress

/**
 * DNS policy for Gemini only.
 *
 * Prefer IPv4 addresses first when both families are available. Keep IPv6
 * addresses as connection fallbacks, and preserve IPv6-only networks unchanged.
 */
internal class GeminiApiDns(
    private val delegate: Dns = Dns.SYSTEM
) : Dns {

    override fun lookup(hostname: String): List<InetAddress> {
        val addresses = delegate.lookup(hostname)
        if (!hostname.equals(GEMINI_API_HOST, ignoreCase = true)) return addresses

        val ipv4 = addresses.filterIsInstance<Inet4Address>()
        if (ipv4.isEmpty()) return addresses

        val ipv6AndOther = addresses.filterNot { it is Inet4Address }
        return ipv4 + ipv6AndOther
    }

    companion object {
        const val GEMINI_API_HOST = "generativelanguage.googleapis.com"
    }
}
