package com.binancedisplay

import android.os.Handler
import android.os.Looper
import okhttp3.*
import com.google.gson.JsonParser
import java.util.concurrent.TimeUnit

class BinanceWebSocketManager(
    private val onTick: (symbol: String, price: Double, change24h: Double) -> Unit,
    private val onAlarm: (symbol: String, changePct: Double, elapsedMinutes: Long, currentPrice: Double) -> Unit,
    private val onDisconnect: (() -> Unit)? = null
) {
    private val client = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)  // Binance expects pong within 60s; we ping every 20s
        .build()

    private var webSocket: WebSocket? = null
    private var currentSymbols: List<String> = emptyList()

    // Rolling 15-min price history per symbol for spike detection
    private val priceHistory = mutableMapOf<String, ArrayDeque<Pair<Long, Double>>>()
    private val lastAlarmTime = mutableMapOf<String, Long>()

    private val mainHandler = Handler(Looper.getMainLooper())
    private var reconnectAttempt = 0

    fun connect(symbols: List<String>) {
        currentSymbols = symbols
        webSocket?.close(1000, null)
        if (symbols.isEmpty()) return

        val streams = symbols.joinToString("/") { "${it.lowercase()}@miniTicker" }
        val url = "wss://stream.binance.com:9443/stream?streams=$streams"
        val request = Request.Builder().url(url).build()

        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                reconnectAttempt = 0
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val json = JsonParser.parseString(text).asJsonObject
                    val data = json.getAsJsonObject("data") ?: return
                    val symbol = data.get("s").asString
                    val price = data.get("c").asDouble
                    val open24h = data.get("o").asDouble
                    val change24h = if (open24h > 0) (price - open24h) / open24h * 100.0 else 0.0

                    mainHandler.post { onTick(symbol, price, change24h) }
                    checkPriceSpike(symbol, price)
                } catch (_: Exception) {}
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                mainHandler.post { onDisconnect?.invoke() }
                val delay = minOf(3000L * (1 shl reconnectAttempt), 30_000L)
                reconnectAttempt = (reconnectAttempt + 1).coerceAtMost(5)
                mainHandler.postDelayed({ connect(currentSymbols) }, delay)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                if (code != 1000) {
                    mainHandler.postDelayed({ connect(currentSymbols) }, 3000)
                }
            }
        })
    }

    /**
     * On every tick, checks if price moved ≥ 2% from any point in the last 15 minutes.
     * If yes, fires alarm immediately (not after 15 min).
     * 60-second cooldown per symbol to avoid spam.
     */
    private fun checkPriceSpike(symbol: String, currentPrice: Double) {
        val now = System.currentTimeMillis()
        val history = priceHistory.getOrPut(symbol) { ArrayDeque() }

        history.addLast(Pair(now, currentPrice))

        // Prune entries older than 15 minutes
        val cutoff = now - 15 * 60 * 1000L
        while (history.isNotEmpty() && history.first().first < cutoff) {
            history.removeFirst()
        }

        // Enforce 60-second cooldown per symbol
        val lastAlarm = lastAlarmTime[symbol] ?: 0L
        if (now - lastAlarm < 60_000L) return

        // Scan all retained prices for >= 2% movement vs current
        for ((ts, oldPrice) in history) {
            if (oldPrice <= 0) continue
            val pct = (currentPrice - oldPrice) / oldPrice * 100.0
            if (Math.abs(pct) >= 2.0) {
                lastAlarmTime[symbol] = now
                val elapsedMin = (now - ts) / 60_000L
                mainHandler.post { onAlarm(symbol, pct, elapsedMin, currentPrice) }
                break
            }
        }
    }

    fun disconnect() {
        webSocket?.close(1000, "App closed")
        webSocket = null
    }
}
