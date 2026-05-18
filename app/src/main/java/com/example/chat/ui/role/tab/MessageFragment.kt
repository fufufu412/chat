package com.example.chat.ui.role.tab

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import dagger.hilt.android.AndroidEntryPoint

/**
 * 消息列表 + MCP 小程序桌面 容器
 *
 * Page 0: MCPAppLauncherFragment - 小程序桌面（右滑进入）
 * Page 1: MessageListFragment - 消息列表（默认显示）
 */
@AndroidEntryPoint
class MessageFragment : Fragment() {

    private var onPageChangeListener: ((Int) -> Unit)? = null

    private lateinit var viewPager: ViewPager2

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        viewPager = ViewPager2(requireContext()).apply {
            offscreenPageLimit = 1
            adapter = MessagePagerAdapter(this@MessageFragment)
            // 默认显示消息列表页（Page 1），右滑进入弹窗页（Page 0）
            setCurrentItem(1, false)
            registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) {
                    onPageChangeListener?.invoke(position)
                    // 右滑进入小程序桌面时播放入场动画
                    if (position == 0) {
                        findLauncherFragment()?.animateEntrance()
                    }
                }
            })
        }
        return viewPager
    }

    override fun onResume() {
        super.onResume()
        findMessageListFragment()?.refresh()
    }

    fun setOnPageChangeListener(listener: (Int) -> Unit) {
        onPageChangeListener = listener
    }

    fun getCurrentPage(): Int = viewPager.currentItem

    fun handleAddClick() {
        if (viewPager.currentItem == 0) {
            findLauncherFragment()?.handleNewShortcut()
        }
    }

    private fun findMessageListFragment(): MessageListFragment? {
        return childFragmentManager.fragments.find { it is MessageListFragment } as? MessageListFragment
    }

    private fun findLauncherFragment(): MCPAppLauncherFragment? {
        return childFragmentManager.fragments.find { it is MCPAppLauncherFragment } as? MCPAppLauncherFragment
    }

    companion object {
        fun newInstance() = MessageFragment()
    }
}

/**
 * ViewPager2 适配器
 * Page 0: 小程序桌面, Page 1: 消息列表
 */
class MessagePagerAdapter(fragment: Fragment) : FragmentStateAdapter(
    fragment.childFragmentManager, fragment.lifecycle
) {
    override fun getItemCount(): Int = 2

    override fun createFragment(position: Int): Fragment {
        return when (position) {
            0 -> MCPAppLauncherFragment.newInstance()
            1 -> MessageListFragment.newInstance()
            else -> throw IllegalArgumentException("Invalid position: $position")
        }
    }
}
