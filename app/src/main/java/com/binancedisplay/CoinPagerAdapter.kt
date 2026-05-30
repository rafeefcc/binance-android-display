package com.binancedisplay

import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.viewpager2.adapter.FragmentStateAdapter

class CoinPagerAdapter(
    activity: FragmentActivity,
    val symbols: List<String>
) : FragmentStateAdapter(activity) {
    override fun getItemCount() = symbols.size
    override fun createFragment(position: Int): Fragment = CoinFragment.newInstance(symbols[position])
}
