package tv.streamhub.core.network

import kotlinx.serialization.json.Json
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Dispatcher
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class InMemoryCookieJar(
    private val maxHosts: Int = MAX_COOKIE_HOSTS,
) : CookieJar {
    private val store = LinkedHashMap<String, List<Cookie>>()

    @Volatile
    private var isEmptyFast: Boolean = true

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
                if (url.host !in store && store.size >= maxHosts) {
                    store.keys.firstOrNull()?.let { store.remove(it) }
                }
                store[url.host] = active.values.toList()
            }
            isEmptyFast = store.isEmpty()
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        if (isEmptyFast) return emptyList()
        val now = System.currentTimeMillis()
        synchronized(store) {
            if (store.isEmpty()) {
                isEmptyFast = true
                return emptyList()
            }
            val matched = mutableListOf<Cookie>()
            val expiredHosts = mutableListOf<String>()
            val updated = mutableListOf<Pair<String, List<Cookie>>>()
            for ((host, hostCookies) in store) {
                val valid = hostCookies.filter { it.expiresAt >= now }
                if (valid.isEmpty()) {
                    expiredHosts += host
                } else {
                    if (valid.size != hostCookies.size) {
                        updated += host to valid
                    }
                    valid.filterTo(matched) { it.matches(url) }
                }
            }
            expiredHosts.forEach { store.remove(it) }
            updated.forEach { (host, valid) -> store[host] = valid }
            isEmptyFast = store.isEmpty()
            return matched
        }
    }

    private fun cookieKey(cookie: Cookie): String = "${cookie.domain}|${cookie.path}|${cookie.name}"

    companion object {
        private const val MAX_COOKIE_HOSTS = 64
    }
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
        .dispatcher(
            Dispatcher().apply {
                maxRequests = 64
                maxRequestsPerHost = 12
            },
        )
        .cookieJar(cookieJar)
        .dns(dns)
        .connectTimeout(connectTimeoutSeconds, TimeUnit.SECONDS)
        .readTimeout(readTimeoutSeconds, TimeUnit.SECONDS)
        .pingInterval(25, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()
}
