package com.example.chat.ui.role.tab

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import coil.load
import com.example.chat.R
import com.example.chat.databinding.FragmentMeBinding
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.ui.aiitinerary.AIDailyItineraryActivity
import com.example.chat.ui.calendar.CalendarActivity
import com.example.chat.ui.itinerary.ItineraryActivity
import com.example.chat.ui.settings.SettingsActivity
import com.example.chat.ui.task.TaskRuleListActivity
import com.example.chat.ui.user.UserProfileActivity
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MeFragment : Fragment() {

    @Inject
    lateinit var preferencesStorage: PreferencesStorage

    private var _binding: FragmentMeBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentMeBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setupContent()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    fun refresh() {
        setupContent()
    }

    private fun setupContent() {
        // 加载用户头像
        val userAvatarPath = preferencesStorage.userAvatarPath
        if (!userAvatarPath.isNullOrEmpty()) {
            binding.imageUserAvatar.load(java.io.File(userAvatarPath)) {
                crossfade(true)
                placeholder(R.drawable.icon)
                error(R.drawable.icon)
            }
        }

        // 加载用户昵称
        binding.textUserName.text = preferencesStorage.userNickname ?: "用户"

        // 用户信息区域点击
        binding.userInfoContainer.setOnClickListener {
            startActivity(Intent(requireContext(), UserProfileActivity::class.java))
        }

        // 日历
        binding.menuCalendar.setOnClickListener {
            startActivity(Intent(requireContext(), CalendarActivity::class.java))
        }

        // 定时任务
        binding.menuTimer.setOnClickListener {
            startActivity(Intent(requireContext(), TaskRuleListActivity::class.java))
        }

        // 行程管理
        binding.menuItinerary.setOnClickListener {
            startActivity(Intent(requireContext(), ItineraryActivity::class.java))
        }

        // AI今日行程
        binding.menuAIDailyItinerary.setOnClickListener {
            startActivity(Intent(requireContext(), AIDailyItineraryActivity::class.java))
        }

        // 设置
        binding.menuSettings.setOnClickListener {
            startActivity(Intent(requireContext(), SettingsActivity::class.java))
        }
    }

    companion object {
        fun newInstance() = MeFragment()
    }
}
