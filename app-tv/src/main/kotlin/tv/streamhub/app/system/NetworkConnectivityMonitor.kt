package tv.streamhub.app.system

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * GMS-free Android [ConnectivityManager.NetworkCallback] monitor (API 23+).
 * Emits live connectivity state and fires [reconnectEvents] whenever the TV transitions offline -> online.
 */
class NetworkConnectivityMonitor(context: Context) {
    private val connectivityManager =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val mutableIsOnline = MutableStateFlow(checkCurrentlyOnline())
    val isOnline: StateFlow<Boolean> = mutableIsOnline.asStateFlow()

    private val mutableReconnectEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    val reconnectEvents: SharedFlow<Unit> = mutableReconnectEvents.asSharedFlow()

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val wasOffline = !mutableIsOnline.value
            mutableIsOnline.value = true
            if (wasOffline) {
                mutableReconnectEvents.tryEmit(Unit)
            }
        }

        override fun onLost(network: Network) {
            mutableIsOnline.value = checkCurrentlyOnline()
        }
    }

    init {
        registerCallbackSafely()
    }

    private fun registerCallbackSafely() {
        val manager = connectivityManager ?: return
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        runCatching { manager.registerNetworkCallback(request, callback) }
    }

    private fun checkCurrentlyOnline(): Boolean {
        val manager = connectivityManager ?: return true
        val activeNetwork = runCatching { manager.activeNetwork }.getOrNull() ?: return false
        val capabilities = runCatching { manager.getNetworkCapabilities(activeNetwork) }.getOrNull() ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
}
