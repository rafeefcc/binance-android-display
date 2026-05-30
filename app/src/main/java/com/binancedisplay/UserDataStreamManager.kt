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
                try {
                    val json = JsonParser.parseString(text).asJsonObject
                    // Check for subscription result
                    if (json.has("result")) {
                        Log.d("UserStream", "Subscribe ack: ${json.get("result")}")
                        return
                    }
                    // Stream events arrive under "result" or top-level "e"
                    val event = json.get("e")?.asString
                        ?: json.getAsJsonObject("result")?.get("e")?.asString
                        ?: return
                    when (event) {
                        "outboundAccountPosition" -> handleBalances(json)
                        "executionReport" -> handleOrder(json)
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
            onBalanceUpdate?.invoke(
                obj.get("a").asString,
                obj.get("f").asDouble,
                obj.get("l").asDouble
            )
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
