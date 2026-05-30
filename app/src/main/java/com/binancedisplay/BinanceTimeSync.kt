package com.binancedisplay

import android.util.Log
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

object BinanceTimeSync {

    @Volatile private var offsetMs = 0L

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()

    /**
     * Syncs with Binance server time.
     * Computes offset = serverTime - localTime and stores it.
     * All subsequent calls to [now] return server-adjusted time.
     */
    suspend fun sync() = withContext(Dispatchers.IO) {
        try {
            val localBefore = System.currentTimeMillis()
            val body = client.newCall(
                Request.Builder().url("https://api.binance.com/api/v3/time").build()
            ).execute().use { it.body?.string() } ?: return@withContext

            val localAfter = System.currentTimeMillis()
            val serverTime = JsonParser.parseString(body).asJsonObject.get("serverTime").asLong
            offsetMs = serverTime - (localBefore + localAfter) / 2
            Log.d("TimeSync", "Offset: ${offsetMs}ms")
        } catch (e: Exception) {
            Log.w("TimeSync", "Sync failed, using local time: ${e.message}")
        }
    }

    /** Returns server-adjusted current time in milliseconds. */
    fun now(): Long = System.currentTimeMillis() + offsetMs
}
