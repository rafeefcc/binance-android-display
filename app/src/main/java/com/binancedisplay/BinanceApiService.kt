package com.binancedisplay

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import com.google.gson.JsonParser
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * All calls go through the WireGuard tunnel automatically once it is up —
 * no special routing needed since AllowedIPs = 0.0.0.0/0 routes all traffic.
 *
 * Credentials come from BuildConfig (injected from local.properties at build time).
 * Time uses BinanceTimeSync.now() for server-synced timestamps.
 */
class BinanceApiService {

    val apiKey: String = BuildConfig.BINANCE_API_KEY
    private val secretKey: String = BuildConfig.BINANCE_SECRET_KEY

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    private val BASE = "https://api.binance.com"

    private fun sign(data: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secretKey.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(data.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    /**
     * Returns sum of all asset values in USDT.
     * Fetches account balances and current prices to calculate full portfolio value.
     */
    suspend fun getTotalUsdtValue(): Double = withContext(Dispatchers.IO) {
        if (apiKey.isBlank() || secretKey.isBlank()) return@withContext 0.0
        try {
            val ts = BinanceTimeSync.now()
            val params = "timestamp=$ts"
            val req = Request.Builder()
                .url("$BASE/api/v3/account?$params&signature=${sign(params)}")
                .header("X-MBX-APIKEY", apiKey)
                .build()
            val body = client.newCall(req).execute().use { it.body?.string() } ?: return@withContext 0.0
            val balances = JsonParser.parseString(body).asJsonObject.getAsJsonArray("balances")

            var total = 0.0
            val nonZero = mutableListOf<Pair<String, Double>>() // (asset, amount)

            for (b in balances) {
                val obj = b.asJsonObject
                val asset = obj.get("asset").asString
                val amount = obj.get("free").asDouble + obj.get("locked").asDouble
                if (amount <= 0) continue
                if (asset == "USDT") { total += amount; continue }
                nonZero.add(Pair(asset, amount))
            }

            // Fetch prices for non-USDT assets
            if (nonZero.isNotEmpty()) {
                val priceReq = Request.Builder().url("$BASE/api/v3/ticker/price").build()
                val priceBody = client.newCall(priceReq).execute().use { it.body?.string() } ?: ""
                val priceArr = JsonParser.parseString(priceBody).asJsonArray
                val priceMap = mutableMapOf<String, Double>()
                for (p in priceArr) {
                    val obj = p.asJsonObject
                    priceMap[obj.get("symbol").asString] = obj.get("price").asDouble
                }
                for ((asset, amount) in nonZero) {
                    val price = priceMap["${asset}USDT"] ?: priceMap["${asset}BTC"]?.let {
                        it * (priceMap["BTCUSDT"] ?: 0.0)
                    } ?: 0.0
                    total += amount * price
                }
            }
            total
        } catch (_: Exception) { 0.0 }
    }

    /** Returns % change of the most recently completed 1h candle for [symbol]. */
    suspend fun get1hChange(symbol: String): Double = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url("$BASE/api/v3/klines?symbol=$symbol&interval=1h&limit=2")
                .build()
            val body = client.newCall(req).execute().use { it.body?.string() } ?: return@withContext 0.0
            val arr = JsonParser.parseString(body).asJsonArray
            if (arr.size() < 1) return@withContext 0.0
            val candle = arr.get(0).asJsonArray
            val open = candle.get(1).asDouble
            val close = candle.get(4).asDouble
            if (open > 0) (close - open) / open * 100.0 else 0.0
        } catch (_: Exception) { 0.0 }
    }

    /**
     * Places a Binance order.
     * TP  → side=BUY,  type=LIMIT,          no stopPrice
     * SL  → side=SELL, type=STOP_LOSS_LIMIT, stopPrice=sl, price=sl*0.999
     * Returns (success, message).
     */
    suspend fun placeOrder(
        symbol: String,
        side: String,
        type: String,
        price: Double,
        stopPrice: Double?,
        quantity: Double
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank() || secretKey.isBlank()) return@withContext Pair(false, "No API keys")
        try {
            val ts = BinanceTimeSync.now()
            val sb = StringBuilder()
            sb.append("symbol=$symbol&side=$side&type=$type")
            sb.append("&quantity=${fmt(quantity)}")
            if (type == "LIMIT" || type == "STOP_LOSS_LIMIT") {
                sb.append("&price=${fmt(price)}&timeInForce=GTC")
            }
            stopPrice?.let { sb.append("&stopPrice=${fmt(it)}") }
            sb.append("&timestamp=$ts")

            val params = sb.toString()
            val body = "$params&signature=${sign(params)}"
                .toRequestBody("application/x-www-form-urlencoded".toMediaType())

            val resp = client.newCall(
                Request.Builder()
                    .url("$BASE/api/v3/order")
                    .header("X-MBX-APIKEY", apiKey)
                    .post(body)
                    .build()
            ).execute()

            val respBody = resp.use { it.body?.string() } ?: ""
            if (resp.isSuccessful) {
                Pair(true, "Order placed")
            } else {
                val msg = try {
                    JsonParser.parseString(respBody).asJsonObject.get("msg")?.asString ?: respBody
                } catch (_: Exception) { respBody }
                Pair(false, msg)
            }
        } catch (e: Exception) {
            Pair(false, e.message ?: "Error")
        }
    }

    /** Sends a Telegram alert message. Fire-and-forget. */
    suspend fun sendTelegramAlert(token: String, chatId: String, message: String) =
        withContext(Dispatchers.IO) {
            try {
                val encoded = URLEncoder.encode(message, "UTF-8")
                client.newCall(
                    Request.Builder()
                        .url("https://api.telegram.org/bot$token/sendMessage?chat_id=$chatId&text=$encoded")
                        .build()
                ).execute().close()
            } catch (_: Exception) {}
        }

    private fun fmt(n: Double) = "%.8f".format(n).trimEnd('0').trimEnd('.')
}
