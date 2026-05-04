package com.example.chat.ui.log

import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.viewpager2.adapter.FragmentStateAdapter

/**
 * ViewPager2 适配器，用于显示日志的三个标签页
 */
class LogPagerAdapter(fragmentActivity: FragmentActivity) : FragmentStateAdapter(fragmentActivity) {

    override fun getItemCount(): Int = 3

    override fun createFragment(position: Int): Fragment {
        return when (position) {
            0 -> LogRequestFragment()
            1 -> LogResponseFragment()
            2 -> LogToolCallsFragment()
            else -> Fragment()
        }
    }
}