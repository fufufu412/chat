package com.example.chat.ui.role

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.example.chat.R
import com.example.chat.core.role.RoleManager
import com.example.chat.databinding.ActivityRoleConfigBinding
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import com.example.chat.ui.moments.PublishMomentsActivity
import com.example.chat.ui.role.tab.MessageFragment
import com.example.chat.ui.role.tab.ContactsFragment
import com.example.chat.ui.role.tab.MomentsFragment
import com.example.chat.ui.role.tab.MeFragment
import com.example.chat.ui.role.config.RolePersonalityConfigActivity
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import javax.inject.Inject

@AndroidEntryPoint
class RoleConfigActivity : AppCompatActivity() {

    private lateinit var binding: ActivityRoleConfigBinding

    @Inject
    lateinit var roleManager: RoleManager

    @Inject
    lateinit var preferencesStorage: PreferencesStorage

    @Inject
    lateinit var secureStorage: SecureStorage

    // 标记是否正在刷新，避免重复触发
    private var isRefreshing = false

    // 当前选中的 Tab
    private var currentTab: Tab = Tab.MESSAGE

    // Fragment 实例
    private var messageFragment: MessageFragment? = null
    private var contactsFragment: ContactsFragment? = null
    private var momentsFragment: MomentsFragment? = null
    private var meFragment: MeFragment? = null

    // 标记是否在 Tab.MESSAGE 的 launcher 页面
    private var isOnLauncherPage = false

    @RequiresApi(Build.VERSION_CODES.R)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityRoleConfigBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupUI()
        // 默认选中信息 Tab
        switchTab(Tab.MESSAGE)
    }

    private fun setupUI() {
        binding.btnAdd.setOnClickListener {
            if (currentTab == Tab.MESSAGE && isOnLauncherPage) {
                messageFragment?.handleAddClick()
            } else {
                createNewRole()
            }
        }

        // 相机按钮 - 发布朋友圈
        binding.iconCamera.setOnClickListener {
            val intent = Intent(this, PublishMomentsActivity::class.java)
            startActivity(intent)
        }

        // 底部导航栏点击事件
        setupBottomNavigation()
    }

    private fun setupBottomNavigation() {
        val bottomNav = binding.bottomNav

        // 信息 Tab
        bottomNav.tabMessage.setOnClickListener {
            switchTab(Tab.MESSAGE)
        }

        // 通讯录 Tab
        bottomNav.tabContacts.setOnClickListener {
            switchTab(Tab.CONTACTS)
        }

        // 朋友圈 Tab
        bottomNav.tabMoments.setOnClickListener {
            switchTab(Tab.MOMENTS)
        }

        // 我 Tab
        bottomNav.tabMe.setOnClickListener {
            switchTab(Tab.ME)
        }
    }

    private enum class Tab {
        MESSAGE, CONTACTS, MOMENTS, ME
    }

    private fun switchTab(tab: Tab) {
        currentTab = tab
        val bottomNav = binding.bottomNav
        val mikuPrimary = getColor(R.color.miku_primary)
        val mikuTextSecondary = getColor(R.color.miku_text_secondary)

        // 重置所有 Tab 状态
        bottomNav.iconMessage.setColorFilter(if (tab == Tab.MESSAGE) mikuPrimary else mikuTextSecondary)
        bottomNav.textMessage.setTextColor(if (tab == Tab.MESSAGE) mikuPrimary else mikuTextSecondary)
        bottomNav.iconContacts.setColorFilter(if (tab == Tab.CONTACTS) mikuPrimary else mikuTextSecondary)
        bottomNav.textContacts.setTextColor(if (tab == Tab.CONTACTS) mikuPrimary else mikuTextSecondary)
        bottomNav.iconMoments.setColorFilter(if (tab == Tab.MOMENTS) mikuPrimary else mikuTextSecondary)
        bottomNav.textMoments.setTextColor(if (tab == Tab.MOMENTS) mikuPrimary else mikuTextSecondary)
        bottomNav.iconMe.setColorFilter(if (tab == Tab.ME) mikuPrimary else mikuTextSecondary)
        bottomNav.textMe.setTextColor(if (tab == Tab.ME) mikuPrimary else mikuTextSecondary)

        when (tab) {
            Tab.MESSAGE -> {
                binding.btnAdd.visibility = View.VISIBLE
                binding.iconCamera.visibility = View.GONE

                val fragment = getOrCreateMessageFragment()
                // 设置页面切换监听，更新标题和按钮行为
                fragment.setOnPageChangeListener { position ->
                    updateMessagePageState(position)
                }
                showFragment(fragment)
                // 根据当前 ViewPager 页面同步标题，避免覆盖小程序页面的标题
                // 注意：fragment.view 可能还未初始化（commitAllowingStateLoss 异步），需要判空
                if (fragment.view != null) {
                    updateMessagePageState(fragment.getCurrentPage())
                }
            }
            Tab.CONTACTS -> {
                binding.textTitle.text = "通讯录"
                binding.btnAdd.visibility = View.GONE
                binding.iconCamera.visibility = View.GONE
                showFragment(getOrCreateContactsFragment())
            }
            Tab.MOMENTS -> {
                binding.textTitle.text = "朋友圈"
                binding.btnAdd.visibility = View.GONE
                binding.iconCamera.visibility = View.VISIBLE
                showFragment(getOrCreateMomentsFragment())
            }
            Tab.ME -> {
                binding.textTitle.text = "我"
                binding.btnAdd.visibility = View.GONE
                binding.iconCamera.visibility = View.GONE
                showFragment(getOrCreateMeFragment())
            }
        }
    }

    /**
     * 更新信息页的标题和按钮状态（根据 ViewPager2 页面位置）
     * Page 0: 小程序桌面, Page 1: 消息列表
     */
    private fun updateMessagePageState(page: Int) {
        when (page) {
            0 -> {
                binding.textTitle.text = "小程序"
                binding.btnAdd.visibility = View.VISIBLE
                binding.iconCamera.visibility = View.GONE
                isOnLauncherPage = true
            }
            1 -> {
                binding.textTitle.text = "信息"
                binding.btnAdd.visibility = View.VISIBLE
                binding.iconCamera.visibility = View.GONE
                isOnLauncherPage = false
            }
        }
    }

    private fun getOrCreateMessageFragment(): MessageFragment {
        return messageFragment ?: MessageFragment.newInstance().also {
            messageFragment = it
        }
    }

    private fun getOrCreateContactsFragment(): ContactsFragment {
        return contactsFragment ?: ContactsFragment.newInstance().also {
            contactsFragment = it
        }
    }

    private fun getOrCreateMomentsFragment(): MomentsFragment {
        return momentsFragment ?: MomentsFragment.newInstance().also {
            momentsFragment = it
        }
    }

    private fun getOrCreateMeFragment(): MeFragment {
        return meFragment ?: MeFragment.newInstance().also {
            meFragment = it
        }
    }

    private fun showFragment(fragment: Fragment) {
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragmentContainer, fragment)
            .commitAllowingStateLoss()
    }

    private fun createNewRole() {
        val intent = Intent(this, RolePersonalityConfigActivity::class.java)
        startActivity(intent)
    }

    override fun onResume() {
        super.onResume()
        if (isRefreshing) return
        isRefreshing = true

        // 刷新当前 Fragment
        when (currentTab) {
            Tab.CONTACTS -> contactsFragment?.refresh()
            Tab.MOMENTS -> momentsFragment?.refresh()
            Tab.ME -> meFragment?.refresh()
            // Tab.MESSAGE 由 MessageFragment 内部自动刷新
            else -> {}
        }

        // 重置标志
        binding.root.postDelayed({ isRefreshing = false }, 500)
    }
}
