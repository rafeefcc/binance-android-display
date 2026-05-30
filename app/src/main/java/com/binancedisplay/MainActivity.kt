package com.binancedisplay

import android.animation.ObjectAnimator
import android.content.Intent
import android.graphics.Color
import android.media.RingtoneManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.viewpager2.widget.ViewPager2
import com.binancedisplay.models.CoinData
import kotlinx.coroutines.*
import java.text.SimpleDateFormat
import java.util.*

class MainActivity : AppCompatActivity() {

    companion object {
        private const val PREF_PORTFOLIO_HISTORY = "portfolio_history"
    }

    // ── Views ──────────────────────────────────────────────────────────────
    private lateinit var viewPager: ViewPager2
    private lateinit var tvPortfolio: TextView
    private lateinit var tvPortfolio1h: TextView
    private lateinit var tvPortfolio1m: TextView
    private lateinit var tvClock: TextView
    private lateinit var tvPageIndicator: TextView
    private lateinit var tvSettingsBtn: TextView
    private lateinit var tvPublicIp: TextView

    // ── State ──────────────────────────────────────────────────────────────
    val symbols = mutableListOf<String>()
    val coinDataMap = mutableMapOf<String, CoinData>()

    @Volatile var isReady = false

    lateinit var apiService: BinanceApiService
    lateinit var wsManager: BinanceWebSocketManager
    private lateinit var userStream: UserDataStreamManager

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val handler = Handler(Looper.getMainLooper())
    private val timeFormat = SimpleDateFormat("hh:mm:ss a", Locale.getDefault())

    private val portfolioHistory = ArrayDeque<Pair<Long, Double>>()
    // Live balances fed by outboundAccountPosition user stream events
    private val balanceMap = mutableMapOf<String, Double>()

    private val clockTick = object : Runnable {
        override fun run() {
            tvClock.text = timeFormat.format(Date())
            handler.postDelayed(this, 1000)
        }
    }

    // ── Lifecycle ──────────────────────────────────────────────────────────

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            )

        setContentView(R.layout.activity_main)
        bindViews()
        loadSettings()
        loadPortfolioHistory()
        setupViewPager()

        tvSettingsBtn.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        handler.post(clockTick)

        // ── Startup sequence ───────────────────────────────────────────────
        scope.launch { startupSequence() }
    }

    private suspend fun startupSequence() {
        // 1. Verify WireGuard tunnel is active (user pre-connects via WireGuard app)
        setVpnLabel("CONNECTING", Color.parseColor("#FFD600"))
        tvPortfolio.text = "Checking tunnel..."

        val tunnelOk = WireGuardManager.isConnected()
        if (!tunnelOk) {
            setVpnLabel("DISCONNECTED", Color.parseColor("#FF1744"))
            tvPortfolio.text = "Connect WireGuard app, then reopen"
            // Keep checking in background
            scope.launch { waitForTunnel() }
            return
        }

        refreshPublicIp()

        // 2. Sync Binance server time
        tvPortfolio.text = "Syncing..."
        BinanceTimeSync.sync()

        // 3. Init services (credentials from BuildConfig / local.properties)
        apiService = BinanceApiService()

        // 4. Public market data WebSocket
        wsManager = BinanceWebSocketManager(
            onTick = { symbol, price, change24h ->
                val data = coinDataMap.getOrPut(symbol) { CoinData(symbol) }
                data.price = price
                data.change24h = change24h
                recomputePortfolio()
            },
            onKline1h = { symbol, change1h ->
                coinDataMap.getOrPut(symbol) { CoinData(symbol) }.change1h = change1h
            },
            onAlarm = { symbol, changePct, elapsedMinutes, price ->
                triggerAlarm(symbol, changePct, elapsedMinutes, price)
            },
            onDisconnect = {
                scope.launch { checkTunnelHealth() }
            }
        )
        wsManager.connect(symbols)

        // 5. Seed balance map from REST (one-time), then kept live via user stream
        seedBalances()

        // 6. Authenticated user data stream — balance updates arrive via outboundAccountPosition
        userStream = UserDataStreamManager(apiService.apiKey, BuildConfig.BINANCE_SECRET_KEY)
        userStream.onBalanceUpdate = { asset, free, _ ->
            runOnUiThread {
                balanceMap[asset] = free
                recomputePortfolio()
            }
        }
        userStream.connect()

        isReady = true
        startPolling()
    }

    /** Polls until the tunnel comes up (in case user forgets to connect WireGuard first). */
    private suspend fun waitForTunnel() {
        while (true) {
            delay(5000)
            if (WireGuardManager.isConnected(retries = 1)) {
                startupSequence()
                return
            }
        }
    }

    private suspend fun checkTunnelHealth() {
        val ok = WireGuardManager.isConnected(retries = 2)
        if (ok) refreshPublicIp() else setVpnLabel("DISCONNECTED", Color.parseColor("#FF1744"))
    }

    // ── UI helpers ─────────────────────────────────────────────────────────

    private fun bindViews() {
        viewPager = findViewById(R.id.viewPager)
        tvPortfolio = findViewById(R.id.tvPortfolio)
        tvPortfolio1h = findViewById(R.id.tvPortfolio1h)
        tvPortfolio1m = findViewById(R.id.tvPortfolio1m)
        tvClock = findViewById(R.id.tvClock)
        tvPageIndicator = findViewById(R.id.tvPageIndicator)
        tvSettingsBtn = findViewById(R.id.tvSettingsBtn)
        tvPublicIp = findViewById(R.id.tvPublicIp)
    }

    private fun setupViewPager() {
        viewPager.adapter = CoinPagerAdapter(this, symbols)
        tvPageIndicator.text = "1/${symbols.size}"
        viewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                tvPageIndicator.text = "${position + 1}/${symbols.size}"
            }
        })
    }

    private fun setVpnLabel(@Suppress("UNUSED_PARAMETER") status: String, color: Int) {
        tvPublicIp.text = "Not Connected"
        tvPublicIp.setTextColor(Color.parseColor("#FF1744"))
    }

    private fun loadSettings() {
        val prefs = getSharedPreferences("binance_prefs", MODE_PRIVATE)
        val raw = prefs.getString("symbols", "BTCUSDT,ETHUSDT,BNBUSDT") ?: "BTCUSDT,ETHUSDT,BNBUSDT"
        symbols.clear()
        symbols.addAll(raw.split(",").map { it.trim() }.filter { it.isNotBlank() })
    }

    private fun refreshPublicIp() {
        scope.launch {
            val raw = WireGuardManager.getPublicIp()
            val ip = raw.lines().firstOrNull { it.matches(Regex("""\d+\.\d+\.\d+\.\d+""")) }
                ?: raw.trim().take(20)
            val isVpnIp = ip.startsWith("203.18.") || ip.startsWith("10.0.")
            tvPublicIp.text = "Connected to $ip"
            tvPublicIp.setTextColor(
                if (isVpnIp) Color.parseColor("#00E676") else Color.parseColor("#FF1744")
            )
        }
    }

    // ── Portfolio history ──────────────────────────────────────────────────

    private fun loadPortfolioHistory() {
        val raw = getSharedPreferences("binance_prefs", MODE_PRIVATE)
            .getString(PREF_PORTFOLIO_HISTORY, "") ?: ""
        portfolioHistory.clear()
        if (raw.isNotBlank()) {
            raw.split("|").forEach { entry ->
                val parts = entry.split(":")
                if (parts.size == 2) runCatching {
                    portfolioHistory.addLast(Pair(parts[0].toLong(), parts[1].toDouble()))
                }
            }
        }
    }

    private fun savePortfolioHistory() {
        val serialized = portfolioHistory.joinToString("|") { "${it.first}:${it.second}" }
        getSharedPreferences("binance_prefs", MODE_PRIVATE).edit()
            .putString(PREF_PORTFOLIO_HISTORY, serialized)
            .apply()
    }

    private fun recordPortfolioSnapshot(value: Double) {
        val now = System.currentTimeMillis()
        portfolioHistory.addLast(Pair(now, value))
        val cutoff = now - 31L * 24 * 60 * 60 * 1000
        while (portfolioHistory.isNotEmpty() && portfolioHistory.first().first < cutoff) {
            portfolioHistory.removeFirst()
        }
        savePortfolioHistory()
    }

    private fun portfolioChangePct(windowMs: Long): Double? {
        val now = System.currentTimeMillis()
        val old = portfolioHistory.firstOrNull { it.first >= now - windowMs } ?: return null
        val current = portfolioHistory.lastOrNull() ?: return null
        if (old.second <= 0) return null
        return (current.second - old.second) / old.second * 100.0
    }

    private fun updatePortfolioDisplay(value: Double) {
        tvPortfolio.text = "PORTFOLIO  ${"$%,.2f".format(value)} USDT"

        val c1h = portfolioChangePct(60 * 60 * 1000L)
        tvPortfolio1h.text = if (c1h != null) "1H: ${fmtPct(c1h)}" else "1H: --"
        tvPortfolio1h.setTextColor(colorFor(c1h))

        val c30d = portfolioChangePct(30L * 24 * 60 * 60 * 1000)
        tvPortfolio1m.text = if (c30d != null) "30D: ${fmtPct(c30d)}" else "30D: --"
        tvPortfolio1m.setTextColor(colorFor(c30d))
    }

    private fun colorFor(pct: Double?) = when {
        pct == null -> Color.WHITE
        pct >= 0 -> Color.parseColor("#00E676")
        else -> Color.parseColor("#FF1744")
    }

    private fun fmtPct(pct: Double) = "${if (pct >= 0) "+" else ""}${"%.2f".format(pct)}%"

    /** One-time REST fetch to seed balanceMap before user stream is ready. */
    private suspend fun seedBalances() {
        apiService.getBalances().forEach { (asset, amount) -> balanceMap[asset] = amount }
    }

    /** Recomputes total portfolio value using live balances × live prices (all from WSS). */
    private fun recomputePortfolio() {
        if (balanceMap.isEmpty()) return
        var total = balanceMap["USDT"] ?: 0.0
        for ((asset, amount) in balanceMap) {
            if (asset == "USDT" || amount <= 0) continue
            val price = coinDataMap["${asset}USDT"]?.price
                ?: coinDataMap["${asset}BTC"]?.price?.let { it * (coinDataMap["BTCUSDT"]?.price ?: 0.0) }
                ?: continue
            total += amount * price
        }
        if (total > 0) {
            recordPortfolioSnapshot(total)
            updatePortfolioDisplay(total)
        }
    }

    // ── Polling loops ──────────────────────────────────────────────────────

    private fun startPolling() {
        // Tunnel health + public IP — every 90s (cannot replace with WSS)
        scope.launch {
            while (isActive) {
                delay(90_000)
                checkTunnelHealth()
                if (WireGuardManager.isConnected(retries = 1)) refreshPublicIp()
            }
        }
    }

    // ── Alarm ──────────────────────────────────────────────────────────────

    private fun triggerAlarm(symbol: String, changePct: Double, elapsedMinutes: Long, price: Double) {
        try {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            val ringtone = RingtoneManager.getRingtone(applicationContext, uri)
            ringtone?.play()
            handler.postDelayed({ ringtone?.stop() }, 5000)
        } catch (_: Exception) {}

        val flashColor = if (changePct >= 0) Color.parseColor("#00E676") else Color.parseColor("#FF1744")
        val root = findViewById<View>(R.id.mainRoot)
        ObjectAnimator.ofArgb(root, "backgroundColor", Color.BLACK, flashColor, Color.BLACK).apply {
            duration = 600; repeatCount = 3; start()
        }

        val prefs = getSharedPreferences("binance_prefs", MODE_PRIVATE)
        val token = prefs.getString("telegram_token", "") ?: ""
        val chatId = prefs.getString("telegram_chat_id", "") ?: ""
        if (token.isNotBlank() && chatId.isNotBlank()) {
            scope.launch {
                val sign = if (changePct >= 0) "+" else ""
                val elapsed = if (elapsedMinutes < 1) "<1" else "$elapsedMinutes"
                apiService.sendTelegramAlert(
                    token, chatId,
                    "🚨 [$symbol] ${sign}${"%.2f".format(changePct)}% in ${elapsed}min! Now: ${"$%.4f".format(price)}"
                )
            }
        }
    }

    // ── Public accessors for fragments ─────────────────────────────────────

    fun getCoinData(symbol: String): CoinData = coinDataMap.getOrPut(symbol) { CoinData(symbol) }

    fun getBalance(asset: String): Double = balanceMap[asset] ?: 0.0

    fun adjustBalance(asset: String, delta: Double) {
        balanceMap[asset] = ((balanceMap[asset] ?: 0.0) + delta).coerceAtLeast(0.0)
        recomputePortfolio()
    }

    fun getPortfolioValue(): Double {
        if (balanceMap.isEmpty()) return 0.0
        var total = balanceMap["USDT"] ?: 0.0
        for ((asset, amount) in balanceMap) {
            if (asset == "USDT" || amount <= 0) continue
            val price = coinDataMap["${asset}USDT"]?.price
                ?: coinDataMap["${asset}BTC"]?.price?.let { it * (coinDataMap["BTCUSDT"]?.price ?: 0.0) }
                ?: continue
            total += amount * price
        }
        return total
    }

    // ── Lifecycle ──────────────────────────────────────────────────────────

    override fun onResume() {
        super.onResume()
        loadSettings()
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacks(clockTick)
        if (::wsManager.isInitialized) wsManager.disconnect()
        if (::userStream.isInitialized) userStream.disconnect()
        scope.cancel()
    }
}
