package tv.streamhub.core.network

import java.net.Inet4Address
import java.net.InetAddress
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import tv.streamhub.core.domain.model.DnsOverHttpsMode

/**
 * Runtime-switchable DNS-over-HTTPS resolver (Cloudflare / Google / Quad9 / System) with short
 * DoH timeouts, 60-second circuit-breaker cooldown, IPv4-first ordering, and local LAN/IP bypass.
 */
class DynamicDohDns(
    private val bootstrapClient: OkHttpClient = defaultBootstrapClient(),
    private val systemDns: Dns = Dns.SYSTEM,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val customDohResolver: ((DnsOverHttpsMode) -> Dns)? = null,
) : Dns {

    @Volatile
    private var activeMode: DnsOverHttpsMode = DnsOverHttpsMode.SYSTEM

    @Volatile
    var isFallbackActive: Boolean = false
        private set

    private val dohCooldownUntilMs = AtomicLong(0L)

    private val cloudflareDoh: Dns by lazy {
        DnsOverHttps.Builder()
            .client(bootstrapClient)
            .url("https://cloudflare-dns.com/dns-query".toHttpUrl())
            .bootstrapDnsHosts(
                InetAddress.getByName("1.1.1.1"),
                InetAddress.getByName("1.0.0.1"),
            )
            .includeIPv6(true)
            .build()
    }

    private val googleDoh: Dns by lazy {
        DnsOverHttps.Builder()
            .client(bootstrapClient)
            .url("https://dns.google/dns-query".toHttpUrl())
            .bootstrapDnsHosts(
                InetAddress.getByName("8.8.8.8"),
                InetAddress.getByName("8.8.4.4"),
            )
            .includeIPv6(true)
            .build()
    }

    private val quad9Doh: Dns by lazy {
        DnsOverHttps.Builder()
            .client(bootstrapClient)
            .url("https://dns.quad9.net/dns-query".toHttpUrl())
            .bootstrapDnsHosts(
                InetAddress.getByName("9.9.9.9"),
                InetAddress.getByName("149.112.112.112"),
            )
            .includeIPv6(true)
            .build()
    }

    fun setMode(mode: DnsOverHttpsMode): Boolean {
        val changed = activeMode != mode
        activeMode = mode
        if (mode == DnsOverHttpsMode.SYSTEM || changed) {
            isFallbackActive = false
            dohCooldownUntilMs.set(0L)
        }
        return changed
    }

    override fun lookup(hostname: String): List<InetAddress> {
        val mode = activeMode
        if (isLocalOrIpHost(hostname)) {
            return systemDns.lookup(hostname)
        }
        if (mode == DnsOverHttpsMode.SYSTEM) {
            isFallbackActive = false
            return systemDns.lookup(hostname)
        }
        if (clockMs() < dohCooldownUntilMs.get()) {
            isFallbackActive = true
            return systemDns.lookup(hostname)
        }
        val delegate = resolveDelegate(mode)
        val dohResult = runCatching { delegate.lookup(hostname) }.getOrNull()
        return if (!dohResult.isNullOrEmpty()) {
            dohCooldownUntilMs.set(0L)
            isFallbackActive = false
            prioritizeIpv4(dohResult)
        } else {
            dohCooldownUntilMs.set(clockMs() + DOH_COOLDOWN_MS)
            isFallbackActive = true
            systemDns.lookup(hostname)
        }
    }

    private fun resolveDelegate(mode: DnsOverHttpsMode): Dns =
        customDohResolver?.invoke(mode) ?: when (mode) {
            DnsOverHttpsMode.SYSTEM -> systemDns
            DnsOverHttpsMode.CLOUDFLARE -> cloudflareDoh
            DnsOverHttpsMode.GOOGLE -> googleDoh
            DnsOverHttpsMode.QUAD9 -> quad9Doh
        }

    companion object {
        const val DOH_COOLDOWN_MS = 60_000L
        private const val DOH_TIMEOUT_SEC = 4L
        private const val DOH_CALL_TIMEOUT_SEC = 5L

        internal fun defaultBootstrapClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(DOH_TIMEOUT_SEC, TimeUnit.SECONDS)
            .readTimeout(DOH_TIMEOUT_SEC, TimeUnit.SECONDS)
            .callTimeout(DOH_CALL_TIMEOUT_SEC, TimeUnit.SECONDS)
            .build()

        internal fun isLocalOrIpHost(hostname: String): Boolean {
            val lower = hostname.trim().lowercase(Locale.ROOT)
            return lower == "localhost" ||
                lower.endsWith(".local") ||
                lower.endsWith(".lan") ||
                lower.contains(':') ||
                CustomHlsRelayResolver.parseIpv4Octets(lower) != null
        }

        internal fun prioritizeIpv4(addresses: List<InetAddress>): List<InetAddress> =
            addresses.sortedBy { if (it is Inet4Address) 0 else 1 }
    }
}
