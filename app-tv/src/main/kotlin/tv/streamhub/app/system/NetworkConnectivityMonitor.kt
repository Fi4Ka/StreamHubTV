package tv.streamhub.app.system

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * GMS-free Android [ConnectivityManager.NetworkCallback] monitor (API 23+).
 * Tracks validated default network connectivity and emits [reconnectEvents] on offline -> online transitions.
 */
class NetworkConnectivityMonitor(context: Context) {
    private val connectivityManager =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val activeDefaultNetwork = AtomicReference<Network?>(null)

    private val mutableIsOnline = MutableStateFlow(checkCurrentlyOnline())
    val isOnline: StateFlow<Boolean> = mutableIsOnline.asStateFlow()

    private val mutableReconnectEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    val reconnectEvents: SharedFlow<Unit> = mutableReconnectEvents.asSharedFlow()

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            activeDefaultNetwork.set(network)
            updateOnlineState(hasValidatedInternet(network))
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            if (activeDefaultNetwork.get() == null || activeDefaultNetwork.get() == network) {
                activeDefaultNetwork.set(network)
                updateOnlineState(isValidatedInternet(networkCapabilities))
            }
        }

        override fun onLost(network: Network) {
            if (activeDefaultNetwork.compareAndSet(network, null)) {
                updateOnlineState(checkCurrentlyOnline())
            }
        }
    }

    init {
        registerCallbackSafely()
    }

    private fun updateOnlineState(onlineNow: Boolean) {
        val wasOffline = !mutableIsOnline.value
        mutableIsOnline.value = onlineNow
        if (wasOffline && onlineNow) {
            mutableReconnectEvents.tryEmit(Unit)
        }
    }

    private fun registerCallbackSafely() {
        val manager = connectivityManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            runCatching { manager.registerDefaultNetworkCallback(callback) }
        } else {
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            runCatching { manager.registerNetworkCallback(request, callback) }
        }
    }

    private fun hasValidatedInternet(network: Network): Boolean {
        val manager = connectivityManager ?: return true
        val capabilities = runCatching { manager.getNetworkCapabilities(network) }.getOrNull() ?: return false
        return isValidatedInternet(capabilities)
    }

    private fun checkCurrentlyOnline(): Boolean {
        val manager = connectivityManager ?: return true
        val activeNetwork = runCatching { manager.activeNetwork }.getOrNull() ?: return false
        val capabilities = runCatching { manager.getNetworkCapabilities(activeNetwork) }.getOrNull() ?: return false
        return isValidatedInternet(capabilities)
    }

    private fun isValidatedInternet(capabilities: NetworkCapabilities): Boolean =
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}
