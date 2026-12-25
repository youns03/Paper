package com.example

import com.example.data.ai.GeminiApiDns
import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress

class GeminiApiDnsTest {

    @Test
    fun geminiHostTriesIpv4BeforeIpv6WhenBothAreAvailable() {
        val ipv6 = InetAddress.getByName("2001:db8::10")
        val ipv4 = InetAddress.getByName("192.0.2.10")
        assertTrue(ipv4 is Inet4Address)

        val dns = GeminiApiDns(FakeDns(listOf(ipv6, ipv4)))

        assertEquals(
            listOf(ipv4, ipv6),
            dns.lookup(GeminiApiDns.GEMINI_API_HOST)
        )
    }

    @Test
    fun ipv6OnlyNetworkKeepsItsIpv6Address() {
        val ipv6 = InetAddress.getByName("2001:db8::20")
        val dns = GeminiApiDns(FakeDns(listOf(ipv6)))

        assertEquals(listOf(ipv6), dns.lookup(GeminiApiDns.GEMINI_API_HOST))
    }

    @Test
    fun otherHostsKeepSystemDnsOrder() {
        val ipv6 = InetAddress.getByName("2001:db8::30")
        val ipv4 = InetAddress.getByName("192.0.2.30")
        val original = listOf(ipv6, ipv4)
        val dns = GeminiApiDns(FakeDns(original))

        assertEquals(original, dns.lookup("example.org"))
    }

    private class FakeDns(private val addresses: List<InetAddress>) : Dns {
        override fun lookup(hostname: String): List<InetAddress> = addresses
    }
}
