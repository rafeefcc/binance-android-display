package com.binancedisplay.models

data class CoinData(
    val symbol: String,
    var price: Double = 0.0,
    var change24h: Double = 0.0,
    var change1h: Double = 0.0
)
