package com.binancedisplay

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import kotlinx.coroutines.*

class CoinFragment : Fragment() {

    companion object {
        fun newInstance(symbol: String) = CoinFragment().apply {
            arguments = Bundle().apply { putString("symbol", symbol) }
        }
    }

    private val symbol get() = arguments?.getString("symbol") ?: ""

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var fragmentRoot: View
    private lateinit var tvSymbol: TextView
    private lateinit var tvPrice: TextView
    private lateinit var tvChange1h: TextView
    private lateinit var tvChange24h: TextView
    private lateinit var etTpPrice: EditText
    private lateinit var etSlPrice: EditText
    private lateinit var etQuantity: EditText
    private lateinit var btnBuyTp: Button
    private lateinit var btnSellSl: Button

    private var lastPrice = -1.0

    private val refreshLoop = object : Runnable {
        override fun run() {
            updateDisplay()
            handler.postDelayed(this, 400)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        val view = inflater.inflate(R.layout.fragment_coin, container, false)

        fragmentRoot = view.findViewById(R.id.fragmentRoot)
        tvSymbol = view.findViewById(R.id.tvSymbol)
        tvPrice = view.findViewById(R.id.tvPrice)
        tvChange1h = view.findViewById(R.id.tvChange1h)
        tvChange24h = view.findViewById(R.id.tvChange24h)
        etTpPrice = view.findViewById(R.id.etTpPrice)
        etSlPrice = view.findViewById(R.id.etSlPrice)
        etQuantity = view.findViewById(R.id.etQuantity)
        btnBuyTp = view.findViewById(R.id.btnBuyTp)
        btnSellSl = view.findViewById(R.id.btnSellSl)

        tvSymbol.text = symbol.replace("USDT", "/USDT")

        btnBuyTp.setOnClickListener { placeOrder(isTp = true) }
        btnSellSl.setOnClickListener { placeOrder(isTp = false) }

        return view
    }

    override fun onResume() {
        super.onResume()
        handler.post(refreshLoop)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(refreshLoop)
    }

    private fun updateDisplay() {
        val activity = activity as? MainActivity ?: return
        val data = activity.getCoinData(symbol)

        if (data.price > 0 && data.price != lastPrice) {
            lastPrice = data.price
            tvPrice.text = formatPrice(data.price)
        }

        val c1h = data.change1h
        tvChange1h.text = "1H ${formatChange(c1h)}"
        tvChange1h.setTextColor(if (c1h >= 0) Color.parseColor("#00E676") else Color.parseColor("#FF1744"))

        val c24h = data.change24h
        tvChange24h.text = "24H ${formatChange(c24h)}"
        tvChange24h.setTextColor(if (c24h >= 0) Color.parseColor("#00E676") else Color.parseColor("#FF1744"))
    }

    private fun formatPrice(price: Double): String = when {
        price >= 1000 -> "$%,.2f".format(price)
        price >= 1 -> "$%.4f".format(price)
        else -> "$%.8f".format(price)
    }

    private fun formatChange(pct: Double): String {
        val sign = if (pct >= 0) "+" else ""
        return "$sign${"%.2f".format(pct)}%"
    }

    private fun placeOrder(isTp: Boolean) {
        val activity = activity as? MainActivity ?: return
        if (!activity.isReady) {
            Toast.makeText(context, "VPN connecting — please wait", Toast.LENGTH_SHORT).show()
            return
        }

        val targetPrice = if (isTp) {
            etTpPrice.text.toString().toDoubleOrNull()
        } else {
            etSlPrice.text.toString().toDoubleOrNull()
        }
        if (targetPrice == null || targetPrice <= 0) {
            Toast.makeText(context, "Enter valid ${if (isTp) "TP" else "SL"} price", Toast.LENGTH_SHORT).show()
            return
        }

        val qty = etQuantity.text.toString().toDoubleOrNull()
        if (qty == null || qty <= 0) {
            Toast.makeText(context, "Enter valid quantity", Toast.LENGTH_SHORT).show()
            return
        }

        btnBuyTp.isEnabled = false
        btnSellSl.isEnabled = false

        scope.launch {
            val result = if (isTp) {
                activity.apiService.placeOrder(
                    symbol = symbol,
                    side = "BUY",
                    type = "LIMIT",
                    price = targetPrice,
                    stopPrice = null,
                    quantity = qty
                )
            } else {
                activity.apiService.placeOrder(
                    symbol = symbol,
                    side = "SELL",
                    type = "STOP_LOSS_LIMIT",
                    price = targetPrice * 0.999,
                    stopPrice = targetPrice,
                    quantity = qty
                )
            }

            btnBuyTp.isEnabled = true
            btnSellSl.isEnabled = true

            if (result.first) {
                flashFragment(success = true)
                Toast.makeText(context, result.second, Toast.LENGTH_SHORT).show()
            } else {
                flashFragment(success = false)
                Toast.makeText(context, "Error: ${result.second}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun flashFragment(success: Boolean) {
        val color = if (success) Color.parseColor("#00E676") else Color.parseColor("#FF1744")
        val a1 = ObjectAnimator.ofArgb(fragmentRoot, "backgroundColor", Color.BLACK, color, Color.BLACK).apply { duration = 400 }
        val a2 = ObjectAnimator.ofArgb(fragmentRoot, "backgroundColor", Color.BLACK, color, Color.BLACK).apply { duration = 400 }
        AnimatorSet().apply {
            playSequentially(a1, a2)
            start()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        scope.cancel()
    }
}
