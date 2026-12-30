package com.fenyx.jtv.player

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Whether the internet can be used, from what Android reports about the current network. A network Android could never
 * confirm (its check is blocked, or a home network without internet playing a local playlist) counts as usable: only
 * one that was confirmed before and no longer is counts as gone.
 */
internal class InternetState(private var connected: Boolean) {
    private var confirmed = false
    private var everConfirmed = false
    private var blocked = false

    val usable: Boolean get() = connected && !blocked && (confirmed || !everConfirmed)

    fun lost() { connected = false; confirmed = false }
    fun blocked(now: Boolean) { blocked = now }
    fun network(confirmedNow: Boolean) {
        connected = true
        confirmed = confirmedNow
        if (confirmedNow) everConfirmed = true
    }
}

/** True while the internet can be used; a new value each time that changes. Never fails: without reports it stays true. */
internal fun internetUsable(context: Context): Flow<Boolean> = callbackFlow {
    val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)
    if (cm == null) { trySend(true); awaitClose { }; return@callbackFlow }
    val state = InternetState(connected = runCatching { cm.activeNetwork != null }.getOrDefault(true))
    // Called one at a time, on the system's own thread.
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            state.network(caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)); trySend(state.usable)
        }
        // Before Android 8 a new network's capabilities are not always reported on their own.
        override fun onAvailable(network: Network) {
            if (android.os.Build.VERSION.SDK_INT >= 26) return
            state.network(runCatching { cm.getNetworkCapabilities(network) }.getOrNull()?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true)
            trySend(state.usable)
        }
        override fun onLost(network: Network) { state.lost(); trySend(state.usable) }
        // Android 10+: a data saver or firewall holds the app back.
        override fun onBlockedStatusChanged(network: Network, blocked: Boolean) { state.blocked(blocked); trySend(state.usable) }
    }
    trySend(state.usable)
    val registered = runCatching { cm.registerDefaultNetworkCallback(callback) }.isSuccess
    if (!registered) trySend(true)
    awaitClose { if (registered) runCatching { cm.unregisterNetworkCallback(callback) } }
}.conflate().distinctUntilChanged()
