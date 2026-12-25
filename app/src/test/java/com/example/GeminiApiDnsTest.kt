package com.example

import com.example.data.ai.DohResolver
import com.example.data.ai.GeminiApiDns
import com.example.data.ai.PublicDohResolver
import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress
import java.net.UnknownHostException

class GeminiApiDnsTest {

    @Test
    fun geminiHostTriesIpv4BeforeIpv6WhenBothAreAvailable() {
        val ipv6 = InetAddress.getByName("2001:db8::10")
        val ipv4 = InetAddress.getByName("192.0.2.10")
        assertTrue(ipv4 is Inet4Address)

        val dns = GeminiApiDns(delegate = FakeDns(listOf(ipv6, ipv4)), retryPauseMs = 0L)

        assertEquals(
            listOf(ipv4, ipv6),
            dns.lookup(GeminiApiDns.GEMINI_API_HOST)
        )
    }

    @Test
    fun ipv6OnlyNetworkKeepsItsIpv6Address() {
        val ipv6 = InetAddress.getByName("2001:db8::20")
        val dns = GeminiApiDns(delegate = FakeDns(listOf(ipv6)), retryPauseMs = 0L)

        assertEquals(listOf(ipv6), dns.lookup(GeminiApiDns.GEMINI_API_HOST))
    }

    @Test
    fun otherHostsKeepSystemDnsOrder() {
        val ipv6 = InetAddress.getByName("2001:db8::30")
        val ipv4 = InetAddress.getByName("192.0.2.30")
        val original = listOf(ipv6, ipv4)
        val dns = GeminiApiDns(delegate = FakeDns(original), retryPauseMs = 0L)

        assertEquals(original, dns.lookup("example.org"))
    }

    @Test
    fun transientSystemDnsFailureRecoversOnImmediateRetry() {
        val ipv4 = InetAddress.getByName("142.250.185.10")
        var calls = 0
        val flakyDns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                calls++
                if (calls == 1) throw UnknownHostException("Unable to resolve host \"$hostname\": No address associated with hostname")
                return listOf(ipv4)
            }
        }
        val dns = GeminiApiDns(delegate = flakyDns, retryPauseMs = 0L)

        assertEquals(listOf(ipv4), dns.lookup(GeminiApiDns.GEMINI_API_HOST))
        assertEquals(2, calls)
    }

    @Test
    fun persistentSystemDnsFailureFallsBackToValidatedDoh() {
        val dohIp = InetAddress.getByName("142.250.185.11")
        val failingDns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                throw UnknownHostException("Unable to resolve host \"$hostname\": No address associated with hostname")
            }
        }
        var dohCalls = 0
        val fakeDoh = object : DohResolver {
            override fun resolveIpv4(hostname: String): List<InetAddress> {
                dohCalls++
                return listOf(dohIp)
            }
        }
        val dns = GeminiApiDns(delegate = failingDns, dohResolver = fakeDoh, retryPauseMs = 0L)

        assertEquals(listOf(dohIp), dns.lookup(GeminiApiDns.GEMINI_API_HOST))
        assertEquals(1, dohCalls)
    }

    @Test
    fun staleCacheSurvivesBriefMidJobDnsOutageAndClearsOnNetworkChange() {
        var now = 1_000L
        val goodIp = InetAddress.getByName("142.250.185.12")
        var systemWorks = true
        val dns = GeminiApiDns(
            delegate = object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    if (!systemWorks) throw UnknownHostException("No address associated with hostname")
                    return listOf(goodIp)
                }
            },
            dohResolver = object : DohResolver {
                override fun resolveIpv4(hostname: String): List<InetAddress> = emptyList()
            },
            clockMs = { now },
            retryPauseMs = 0L,
            cacheTtlMs = 5_000L,
            staleMaxAgeMs = 60_000L
        )

        // Populate verified cache.
        assertEquals(listOf(goodIp), dns.lookup(GeminiApiDns.GEMINI_API_HOST))

        // System DNS + DoH fail after TTL but within stale window -> still returns verified IP.
        systemWorks = false
        now = 20_000L
        assertEquals(listOf(goodIp), dns.lookup(GeminiApiDns.GEMINI_API_HOST))

        // After network change clears cache, lookup fails loudly as UnknownHostException.
        dns.clearCache()
        var threwUnknownHost = false
        try {
            dns.lookup(GeminiApiDns.GEMINI_API_HOST)
        } catch (_: UnknownHostException) {
            threwUnknownHost = true
        }
        assertTrue(threwUnknownHost)
    }

    @Test
    fun dohParserAcceptsPublicIpv4AndRejectsPrivateOrLoopbackAnswers() {
        val sampleJson = """
            {
              "Status": 0,
              "Answer": [
                {"name": "generativelanguage.googleapis.com", "type": 1, "data": "127.0.0.1"},
                {"name": "generativelanguage.googleapis.com", "type": 1, "data": "10.0.0.5"},
                {"name": "generativelanguage.googleapis.com", "type": 1, "data": "169.254.1.1"},
                {"name": "generativelanguage.googleapis.com", "type": 1, "data": "192.168.1.2"},
                {"name": "generativelanguage.googleapis.com", "type": 1, "data": "142.250.185.10"},
                {"name": "generativelanguage.googleapis.com", "type": 5, "data": "alias.google.com"}
              ]
            }
        """.trimIndent()

        val parsed = PublicDohResolver.parseIpv4Answers(sampleJson)
        assertEquals(listOf("142.250.185.10"), parsed.map { it.hostAddress })
        assertFalse(PublicDohResolver.isPublicIpv4Literal("172.16.0.1"))
        assertTrue(PublicDohResolver.isPublicIpv4Literal("142.250.185.10"))
    }

    private class FakeDns(private val addresses: List<InetAddress>) : Dns {
        override fun lookup(hostname: String): List<InetAddress> = addresses
    }
}
