package tv.streamhub.core.network

import java.net.InetAddress
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import tv.streamhub.core.domain.model.DnsOverHttpsMode

/**
 * Runtime-switchable DNS-over-HTTPS resolver (Cloudflare / Google / System) with automatic fallback
 * to [Dns.SYSTEM] for local LAN addresses or transient DoH failures.
 */
class DynamicDohDns(
    private val bootstrapClient: OkHttpClient = OkHttpClient(),
) : Dns {

    @Volatile
    private var activeMode: DnsOverHttpsMode = DnsOverHttpsMode.SYSTEM

    private val cloudflareDoh: Dns by lazy {
        DnsOverHttps.Builder()
            .client(bootstrapClient)
            .url("https://cloudflare-dns.com/dns-query".toHttpUrl())
            .bootstrapDnsHosts(
                InetAddress.getByName("1.1.1.1"),
                InetAddress.getByName("1.0.0.1"),
            )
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
            .build()
    }

    fun setMode(mode: DnsOverHttpsMode) {
        activeMode = mode
    }

    override fun lookup(hostname: String): List<InetAddress> {
        val delegate = when (activeMode) {
            DnsOverHttpsMode.SYSTEM -> return Dns.SYSTEM.lookup(hostname)
            DnsOverHttpsMode.CLOUDFLARE -> cloudflareDoh
            DnsOverHttpsMode.GOOGLE -> googleDoh
        }
        return runCatching { delegate.lookup(hostname) }
            .getOrElse { Dns.SYSTEM.lookup(hostname) }
    }
}
