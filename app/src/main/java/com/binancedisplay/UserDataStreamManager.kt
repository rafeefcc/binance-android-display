package com.binancedisplay

import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.*
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Authenticated WebSocket to wss://ws-api.binance.com:443/ws-api/v3
 * Subscribes using userDataStream.subscribe.signature for account/order updates.
 */
class UserDataStreamManager(
    private val apiKey: String,
    private val secretKey: String
) {
    private val client = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private var webSocket: WebSocket? = null
    private var isRunning = false
    private val reconnectHandler = Handler(Looper.getMainLooper())

    var onBalanceUpdate: ((asset: String, free: Double, locked: Double) -> Unit)? = null
    var onOrderFill: ((symbol: String, side: String, status: String, price: Double, qty: Double) -> Unit)? = null
    var onConnected: (() -> Unit)? = null

    fun connect() {
        if (apiKey.isBlank() || secretKey.isBlank()) return
        isRunning = true
        val request = Request.Builder()
            .url("wss://ws-api.binance.com:443/ws-api/v3")
            .build()

        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Log.d("UserStream", "Connected, subscribing...")
                sendSubscribe(webSocket)
                onConnected?.invoke()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                Log.d("UserStream", "RAW: ${text.take(300)}")
                try {
                    val json = JsonParser.parseString(text).asJsonObject
                    // Subscription ACK: has "result" but no "e"
                    if (json.has("result") && !json.has("e")) {
                        Log.d("UserStream", "Subscribe ack: ${json.get("result")}")
                        return
                    }
                    // Stream events have top-level "e"; also check inside "result" wrapper
                    val eventJson = if (json.has("e")) json
                        else json.getAsJsonObject("result") ?: run {
                            Log.w("UserStream", "No event found in: ${text.take(120)}")
                            return
                        }
                    val event = eventJson.get("e")?.asString ?: return
                    Log.d("UserStream", "Event: $event")
                    when (event) {
                        "outboundAccountPosition" -> handleBalances(eventJson)
                        "executionReport" -> handleOrder(eventJson)
                        "balanceUpdate" -> { /* delta update — ignored, full account refresh handles this */ }
                    }
                } catch (e: Exception) {
                    Log.w("UserStream", "Parse error: ${e.message}")
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.w("UserStream", "Failure: ${t.message}")
                scheduleReconnect()
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                if (code != 1000 && isRunning) scheduleReconnect()
            }
        })
    }

    private fun sendSubscribe(ws: WebSocket) {
        val ts = BinanceTimeSync.now()
        val payload = "apiKey=$apiKey&timestamp=$ts"
        val sig = hmac(payload)
        val msg = """{"id":"${UUID.randomUUID()}","method":"userDataStream.subscribe.signature","params":{"apiKey":"$apiKey","timestamp":$ts,"signature":"$sig"}}"""
        ws.send(msg)
    }

    private fun handleBalances(json: JsonObject) {
        val arr = json.getAsJsonArray("B") ?: return
        for (b in arr) {
            val obj = b.asJsonObject
            val asset = obj.get("a").asString
            val free = obj.get("f").asDouble
            val locked = obj.get("l").asDouble
            Log.d("UserStream", "Balance update: $asset free=$free locked=$locked")
            onBalanceUpdate?.invoke(asset, free, locked)
        }
    }

    private fun handleOrder(json: JsonObject) {
        onOrderFill?.invoke(
            json.get("s").asString,
            json.get("S").asString,
            json.get("X").asString,
            json.get("p").asDouble,
            json.get("q").asDouble
        )
    }

    private fun hmac(data: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secretKey.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(data.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    private fun scheduleReconnect() {
        if (!isRunning) return
        reconnectHandler.postDelayed({ connect() }, 4000)
    }

    fun disconnect() {
        isRunning = false
        reconnectHandler.removeCallbacksAndMessages(null)
        webSocket?.close(1000, null)
        webSocket = null
    }
}
