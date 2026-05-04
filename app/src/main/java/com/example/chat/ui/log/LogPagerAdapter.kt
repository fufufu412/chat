package com.example.chat.ui.log

import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.viewpager2.adapter.FragmentStateAdapter

/**
 * ViewPager adapter for message log tabs.
 * Must be public class (not inner class) for FragmentStateAdapter to work properly.
 */
class LogPagerAdapter(activity: AppCompatActivity) : FragmentStateAdapter(activity) {
    override fun getItemCount(): Int = 3

    override fun createFragment(position: Int): Fragment {
        return when (position) {
            0 -> LogContentFragment.newInstance(LogContentFragment.TYPE_REQUEST)
            1 -> LogContentFragment.newInstance(LogContentFragment.TYPE_RESPONSE)
            2 -> ToolCallsFragment()
            else -> throw IllegalArgumentException("Invalid position")
        }
    }
}
