package tv.streamhub.core.network

import kotlinx.serialization.json.Json
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class InMemoryCookieJar : CookieJar {
    private val store = ConcurrentHashMap<String, List<Cookie>>()

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        val now = System.currentTimeMillis()
        synchronized(store) {
            val previous = store[url.host]
            val active = previous.orEmpty()
                .filter { it.expiresAt >= now }
                .associateBy { cookieKey(it) }
                .toMutableMap()
            cookies.forEach { cookie ->
                if (cookie.expiresAt < now) {
                    active.remove(cookieKey(cookie))
                } else {
                    active[cookieKey(cookie)] = cookie
                }
            }
            if (active.isEmpty()) {
                store.remove(url.host)
            } else {
                store[url.host] = active.values.toList()
            }
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        val matched = mutableListOf<Cookie>()
        val expiredHosts = mutableListOf<String>()
        for ((host, hostCookies) in store) {
            val valid = hostCookies.filter { it.expiresAt >= now }
            if (valid.isEmpty()) {
                expiredHosts += host
            } else {
                updateHostStoreIfPruned(host, hostCookies, valid)
                valid.filterTo(matched) { it.matches(url) }
            }
        }
        expiredHosts.forEach { store.remove(it) }
        return matched
    }

    private fun updateHostStoreIfPruned(host: String, original: List<Cookie>, valid: List<Cookie>) {
        if (valid.size != original.size) {
            store[host] = valid
        }
    }

    private fun cookieKey(cookie: Cookie): String = "${cookie.domain}|${cookie.path}|${cookie.name}"
}

object NetworkClientFactory {
    val defaultJson: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    fun createOkHttpClient(
        cookieJar: CookieJar = InMemoryCookieJar(),
        connectTimeoutSeconds: Long = 15,
        readTimeoutSeconds: Long = 20,
        dns: Dns = Dns.SYSTEM,
    ): OkHttpClient = OkHttpClient.Builder()
        .cookieJar(cookieJar)
        .dns(dns)
        .connectTimeout(connectTimeoutSeconds, TimeUnit.SECONDS)
        .readTimeout(readTimeoutSeconds, TimeUnit.SECONDS)
        .pingInterval(25, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()
}
