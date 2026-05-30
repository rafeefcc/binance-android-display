package com.binancedisplay

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * WireGuard connectivity verifier.
 *
 * The WireGuard tunnel is managed externally by the official WireGuard Android app
 * (install from F-Droid, import the config, connect before launching this app).
 * This class only checks whether Binance is reachable through the tunnel.
 */
object WireGuardManager {

    private val client = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .build()

    /**
     * Returns true if Binance API is reachable (i.e. WireGuard tunnel is active).
     * Retries up to [retries] times with [delayMs] ms between attempts.
     */
    suspend fun isConnected(retries: Int = 3, delayMs: Long = 2000): Boolean =
        withContext(Dispatchers.IO) {
            repeat(retries) { attempt ->
                try {
                    val ok = client.newCall(
                        Request.Builder().url("https://api.binance.com/api/v3/ping").build()
                    ).execute().use { it.isSuccessful }
                    if (ok) return@withContext true
                } catch (_: Exception) {}
                if (attempt < retries - 1) kotlinx.coroutines.delay(delayMs)
            }
            false
        }

    /** Returns the current public IP address (shows VPN IP when tunnel is active). */
    suspend fun getPublicIp(): String = withContext(Dispatchers.IO) {
        try {
            client.newCall(
                Request.Builder().url("https://api4.my-ip.io/v2/ip.txt").build()
            ).execute().use { resp ->
                resp.body?.string()?.lines()
                    ?.firstOrNull { it.matches(Regex("""\d+\.\d+\.\d+\.\d+""")) }
                    ?: "?.?.?.?"
            }
        } catch (_: Exception) {
            try {
                client.newCall(
                    Request.Builder().url("https://ifconfig.me/ip").build()
                ).execute().use { resp ->
                    resp.body?.string()?.trim()
                        ?.takeIf { it.matches(Regex("""\d+\.\d+\.\d+\.\d+""")) } ?: "?.?.?.?"
                }
            } catch (_: Exception) { "?.?.?.?" }
        }
    }
}
