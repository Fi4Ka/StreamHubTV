package tv.streamhub.core.network

import java.net.Inet4Address
import java.net.InetAddress
import java.util.Locale
import java.util.concurrent.TimeUnit
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import tv.streamhub.core.domain.model.DnsOverHttpsMode

/**
 * Runtime-switchable DNS-over-HTTPS resolver (Cloudflare / Google / System) with short DoH timeouts,
 * IPv4-first ordering, local LAN/IP bypass, and fallback visibility.
 */
class DynamicDohDns(
    private val bootstrapClient: OkHttpClient = defaultBootstrapClient(),
) : Dns {

    @Volatile
    private var activeMode: DnsOverHttpsMode = DnsOverHttpsMode.SYSTEM

    @Volatile
    var isFallbackActive: Boolean = false
        private set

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

    fun setMode(mode: DnsOverHttpsMode): Boolean {
        val changed = activeMode != mode
        activeMode = mode
        if (mode == DnsOverHttpsMode.SYSTEM || changed) {
            isFallbackActive = false
        }
        return changed
    }

    override fun lookup(hostname: String): List<InetAddress> {
        if (isLocalOrIpHost(hostname)) {
            return Dns.SYSTEM.lookup(hostname)
        }
        val delegate = when (activeMode) {
            DnsOverHttpsMode.SYSTEM -> {
                isFallbackActive = false
                return Dns.SYSTEM.lookup(hostname)
            }
            DnsOverHttpsMode.CLOUDFLARE -> cloudflareDoh
            DnsOverHttpsMode.GOOGLE -> googleDoh
        }
        val dohResult = runCatching { delegate.lookup(hostname) }.getOrNull()
        return if (!dohResult.isNullOrEmpty()) {
            isFallbackActive = false
            prioritizeIpv4(dohResult)
        } else {
            isFallbackActive = true
            Dns.SYSTEM.lookup(hostname)
        }
    }

    companion object {
        private const val DOH_TIMEOUT_SEC = 4L
        private const val DOH_CALL_TIMEOUT_SEC = 5L
        private val IPV4_LITERAL_REGEX = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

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
                IPV4_LITERAL_REGEX.matches(lower)
        }

        internal fun prioritizeIpv4(addresses: List<InetAddress>): List<InetAddress> =
            addresses.sortedBy { if (it is Inet4Address) 0 else 1 }
    }
}
