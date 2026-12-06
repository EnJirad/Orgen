package com.orqen.harness.runtime

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.delay

/**
 * Answers "is there a network right now?" for the resume supervisor.
 *
 * Without this, a resume attempted while the phone is offline wastes an attempt
 * and fails immediately, which is exactly the "stopped in the middle" behaviour
 * this exists to remove. Failures to read the state are treated as online, so an
 * OEM without the expected service can still retry rather than give up.
 */
object NetworkStatus {

    fun isOnline(context: Context): Boolean = runCatching {
        val manager = context.getSystemService(ConnectivityManager::class.java)
            ?: return@runCatching true
        val network = manager.activeNetwork ?: return@runCatching false
        val capabilities = manager.getNetworkCapabilities(network) ?: return@runCatching false
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }.getOrDefault(true)

    /**
     * Waits for connectivity to come back, polling rather than holding a lock.
     *
     * The poll interval is deliberately coarse: this runs in the background and
     * must not keep the CPU busy while the phone is in a tunnel.
     */
    suspend fun awaitOnline(
        context: Context,
        timeoutMillis: Long,
        pollMillis: Long = 2_000L,
    ): Boolean {
        if (isOnline(context)) return true
        val deadline = System.currentTimeMillis() + timeoutMillis.coerceAtLeast(0L)
        while (System.currentTimeMillis() < deadline) {
            delay(pollMillis)
            if (isOnline(context)) return true
        }
        return isOnline(context)
    }
}
