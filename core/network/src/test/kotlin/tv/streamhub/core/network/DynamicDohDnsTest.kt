package tv.streamhub.core.network

import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import okhttp3.Cookie
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.streamhub.core.domain.model.DnsOverHttpsMode

@OptIn(ExperimentalCoroutinesApi::class)
class DynamicDohDnsTest {

    @Test
    fun `supports Quad9, prioritizes IPv4 over IPv6, and bypasses local hosts`() {
        val ipv6 = InetAddress.getByAddress("gql.twitch.tv", ByteArray(16) { 1 })
        val ipv4 = InetAddress.getByAddress("gql.twitch.tv", byteArrayOf(9, 9, 9, 9))
        val systemIp = InetAddress.getByAddress("local.box", byteArrayOf(192.toByte(), 168.toByte(), 1, 10))
        val requestedModes = mutableListOf<DnsOverHttpsMode>()

        val dns = DynamicDohDns(
            systemDns = fixedDns(systemIp),
            customDohResolver = { mode ->
                object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> {
                        requestedModes += mode
                        return listOf(ipv6, ipv4)
                    }
                }
            },
        )

        dns.setMode(DnsOverHttpsMode.QUAD9)
        val resolved = dns.lookup("gql.twitch.tv")
        assertEquals(listOf(DnsOverHttpsMode.QUAD9), requestedModes)
        assertEquals(listOf(ipv4, ipv6), resolved)
        assertFalse(dns.isFallbackActive)

        // Local LAN and literal IPs bypass DoH completely
        assertEquals(listOf(systemIp), dns.lookup("tv.local"))
        assertEquals(listOf(systemIp), dns.lookup("192.168.1.55"))
        assertEquals(1, requestedModes.size)
    }

    @Test
    fun `60-second circuit breaker avoids repeated DoH timeouts and resets on mode change`() {
        var nowMs = 1_000_000L
        val dohAttempts = AtomicInteger(0)
        var failDoh = true
        val dohIp = InetAddress.getByAddress("api.vkvideo.ru", byteArrayOf(87, 1, 2, 3))
        val sysIp = InetAddress.getByAddress("api.vkvideo.ru", byteArrayOf(87, 1, 2, 4))

        val dns = DynamicDohDns(
            systemDns = fixedDns(sysIp),
            clockMs = { nowMs },
            customDohResolver = {
                object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> {
                        dohAttempts.incrementAndGet()
                        if (failDoh) throw UnknownHostException("DoH timeout")
                        return listOf(dohIp)
                    }
                }
            },
        )

        dns.setMode(DnsOverHttpsMode.CLOUDFLARE)
        // First failure trips the 60s circuit breaker and falls back to system DNS
        assertEquals(listOf(sysIp), dns.lookup("api.vkvideo.ru"))
        assertTrue(dns.isFallbackActive)
        assertEquals(1, dohAttempts.get())

        // Subsequent lookups within 60s skip DoH immediately without blocking
        nowMs += 15_000L
        assertEquals(listOf(sysIp), dns.lookup("kick.com"))
        assertEquals(listOf(sysIp), dns.lookup("7tv.io"))
        assertEquals(1, dohAttempts.get())

        // After 60s cooldown expires, DoH is retried automatically
        failDoh = false
        nowMs += DynamicDohDns.DOH_COOLDOWN_MS
        assertEquals(listOf(dohIp), dns.lookup("api.vkvideo.ru"))
        assertFalse(dns.isFallbackActive)
        assertEquals(2, dohAttempts.get())

        // Switching mode during an active cooldown resets the cooldown immediately
        failDoh = true
        dns.lookup("api.vkvideo.ru")
        assertTrue(dns.isFallbackActive)
        assertEquals(3, dohAttempts.get())

        failDoh = false
        dns.setMode(DnsOverHttpsMode.QUAD9)
        assertFalse(dns.isFallbackActive)
        assertEquals(listOf(dohIp), dns.lookup("api.vkvideo.ru"))
        assertEquals(4, dohAttempts.get())
    }

    @Test
    fun `HttpResponseGuards enforces bounded read, HTML Cloudflare detection, and call cancellation`() = runTest {
        assertEquals("1.4.3", AppVersionConstants.APP_VERSION)
        assertTrue(AppVersionConstants.USER_AGENT.endsWith("StreamHubTV/1.4.3"))

        val smallBody = """{"ok":true}""".toResponseBody("application/json".toMediaType())
        assertEquals("""{"ok":true}""", ensureJsonPayload(smallBody.readBoundedUtf8(maxBytes = 128), "Twitch"))

        // Declared Content-Length exceeding maxBytes throws IOException immediately
        val declaredTooLarge = ByteArray(256) { 'a'.code.toByte() }.toResponseBody("text/plain".toMediaType())
        assertThrows(IOException::class.java) {
            declaredTooLarge.readBoundedUtf8(maxBytes = 128)
        }

        // Chunked body (contentLength = -1) exceeding maxBytes throws IOException during streaming
        val chunkedBuffer = Buffer().writeUtf8("x".repeat(300))
        val chunkedBody = object : okhttp3.ResponseBody() {
            override fun contentType() = "application/json".toMediaType()
            override fun contentLength(): Long = -1L
            override fun source() = chunkedBuffer
        }
        assertThrows(IOException::class.java) {
            chunkedBody.readBoundedUtf8(maxBytes = 100)
        }

        // HTML Cloudflare / Captive Portal page throws readable Russian IOException
        val htmlErr = assertThrows(IOException::class.java) {
            ensureJsonPayload("<!DOCTYPE html><html>Just a moment...</html>", sourceLabel = "Kick")
        }
        assertTrue(htmlErr.message!!.contains("Kick вернул HTML/ошибку"))

        // executeAsync cancels the underlying OkHttp Call when the coroutine is cancelled
        val enteredInterceptor = CountDownLatch(1)
        val releaseInterceptor = CountDownLatch(1)
        val callObservedCancelled = AtomicBoolean(false)
        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    enteredInterceptor.countDown()
                    releaseInterceptor.await(3, TimeUnit.SECONDS)
                    callObservedCancelled.set(chain.call().isCanceled())
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("{}".toResponseBody("application/json".toMediaType()))
                        .build()
                },
            )
            .build()

        val call = client.newCall(Request.Builder().url("https://example.com/test").build())
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            call.executeAsync().close()
        }
        assertTrue(enteredInterceptor.await(2, TimeUnit.SECONDS))
        job.cancel()
        assertTrue(call.isCanceled())
        releaseInterceptor.countDown()

        // InMemoryCookieJar fast-path returns emptyList when empty and stores/loads valid cookies
        val jar = InMemoryCookieJar()
        val url = "https://live.vkvideo.ru/segment.ts".toHttpUrl()
        assertTrue(jar.loadForRequest(url).isEmpty())
        val cookie = Cookie.Builder()
            .domain("live.vkvideo.ru")
            .path("/")
            .name("sid")
            .value("123")
            .expiresAt(System.currentTimeMillis() + 60_000L)
            .build()
        jar.saveFromResponse(url, listOf(cookie))
        assertEquals(1, jar.loadForRequest(url).size)
    }

    private fun fixedDns(vararg ips: InetAddress): Dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> = ips.toList()
    }
}
