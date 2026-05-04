package com.example.chat.ui.wakeword

import android.content.Context
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.R
import com.example.chat.core.role.BotRole
import com.example.chat.core.role.RoleManager
import com.example.chat.core.wakeword.WakeWordConfig
import com.example.chat.infra.service.VoiceAssistantService
import com.example.chat.infra.storage.SecureStorage
import com.google.android.material.switchmaterial.SwitchMaterial
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 悬浮窗风格的唤醒词管理器
 */
@Singleton
class WakeWordFloatingManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val secureStorage: SecureStorage,
    private val roleManager: RoleManager
) {
    private var windowManager: WindowManager? = null
    private var floatingView: View? = null
    private var configView: View? = null
    private var isShowing = false

    private var wakeWordConfigs = mutableListOf<WakeWordConfig>()
    private var roles = listOf<BotRole>()

    private val lifecycleOwner: LifecycleOwner
        get() = context as LifecycleOwner

    fun show() {
        if (isShowing) return

        windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

        // 创建悬浮窗视图
        floatingView = LayoutInflater.from(context).inflate(R.layout.floating_wake_word_manage, null)

        // 设置布局参数 - 底部悬浮
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM
        }

        windowManager?.addView(floatingView, params)
        isShowing = true

        // 设置监听器
        setupListeners()

        // 加载数据
        loadData()
    }

    fun hide() {
        if (!isShowing) return

        floatingView?.let {
            windowManager?.removeViewImmediate(it)
        }
        floatingView = null
        configView?.let {
            windowManager?.removeViewImmediate(it)
        }
        configView = null
        isShowing = false
    }

    private fun setupListeners() {
        floatingView?.findViewById<FrameLayout>(R.id.btnClose)?.setOnClickListener {
            hide()
        }

        floatingView?.findViewById<FrameLayout>(R.id.btnAdd)?.setOnClickListener {
            showConfigDialog()
        }
    }

    private fun loadData() {
        lifecycleOwner.lifecycleScope.launch {
            // 加载角色列表
            roles = roleManager.listRoles()

            // 加载唤醒词配置
            wakeWordConfigs.clear()
            wakeWordConfigs.addAll(secureStorage.getWakeWordConfigs())

            updateRecyclerView()
            updateEmptyState()
        }
    }

    private fun updateRecyclerView() {
        val recyclerView = floatingView?.findViewById<RecyclerView>(R.id.recyclerView)
        recyclerView?.apply {
            layoutManager = LinearLayoutManager(context)
            adapter = WakeWordAdapter()
        }
    }

    private fun updateEmptyState() {
        val emptyState = floatingView?.findViewById<LinearLayout>(R.id.emptyState)
        emptyState?.visibility = if (wakeWordConfigs.isEmpty()) View.VISIBLE else View.GONE
    }

    /**
     * 显示配置对话框
     */
    private fun showConfigDialog(editConfig: WakeWordConfig? = null) {
        configView = LayoutInflater.from(context).inflate(R.layout.floating_wake_word_config, null)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM
        }

        windowManager?.addView(configView, params)

        // 设置标题
        configView?.findViewById<TextView>(R.id.textTitle)?.text =
            if (editConfig != null) "编辑唤醒词" else "添加唤醒词"

        // 设置角色列表
        val roleNames = roles.map { it.name }
        val adapter = ArrayAdapter(context, R.layout.spinner_item, roleNames)
        configView?.findViewById<Spinner>(R.id.spinnerRole)?.adapter = adapter

        // 如果是编辑模式，填充现有数据
        if (editConfig != null) {
            configView?.findViewById<TextView>(R.id.editKeyword)?.text = editConfig.keyword
            val roleIndex = roles.indexOfFirst { it.id == editConfig.roleId }
            if (roleIndex >= 0) {
                configView?.findViewById<Spinner>(R.id.spinnerRole)?.setSelection(roleIndex)
            }
            configView?.findViewById<SeekBar>(R.id.seekBarSensitivity)?.progress =
                (editConfig.sensitivity * 100).toInt()

            when (editConfig.voiceId) {
                SecureStorage.VOICE_VV -> configView?.findViewById<RadioButton>(R.id.radioVoiceVv)?.isChecked = true
                SecureStorage.VOICE_XIAOHE -> configView?.findViewById<RadioButton>(R.id.radioVoiceXiaohe)?.isChecked = true
                SecureStorage.VOICE_YUNZHOU -> configView?.findViewById<RadioButton>(R.id.radioVoiceYunzhou)?.isChecked = true
                SecureStorage.VOICE_XIAOTIAN -> configView?.findViewById<RadioButton>(R.id.radioVoiceXiaotian)?.isChecked = true
                else -> configView?.findViewById<RadioButton>(R.id.radioVoiceDefault)?.isChecked = true
            }
        }

        // 灵敏度显示
        configView?.findViewById<SeekBar>(R.id.seekBarSensitivity)?.setOnSeekBarChangeListener(
            object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    configView?.findViewById<TextView>(R.id.textSensitivity)?.text = "$progress%"
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            }
        )

        // 取消按钮
        configView?.findViewById<FrameLayout>(R.id.btnCancel)?.setOnClickListener {
            hideConfigDialog()
        }

        // 保存按钮
        configView?.findViewById<FrameLayout>(R.id.btnSave)?.setOnClickListener {
            saveConfig(editConfig)
        }
    }

    private fun hideConfigDialog() {
        configView?.let {
            windowManager?.removeViewImmediate(it)
        }
        configView = null
    }

    private fun saveConfig(editConfig: WakeWordConfig?) {
        val keyword = configView?.findViewById<TextView>(R.id.editKeyword)?.text?.toString()?.trim()
        if (keyword.isNullOrEmpty()) {
            return
        }

        val selectedRoleIndex = configView?.findViewById<Spinner>(R.id.spinnerRole)?.selectedItemPosition ?: 0
        val selectedRole = roles.getOrNull(selectedRoleIndex) ?: return

        val voiceId = when (configView?.findViewById<RadioButton>(R.id.radioVoiceVv)?.isChecked == true) {
            true -> SecureStorage.VOICE_VV
            else -> when (configView?.findViewById<RadioButton>(R.id.radioVoiceXiaohe)?.isChecked == true) {
                true -> SecureStorage.VOICE_XIAOHE
                else -> when (configView?.findViewById<RadioButton>(R.id.radioVoiceYunzhou)?.isChecked == true) {
                    true -> SecureStorage.VOICE_YUNZHOU
                    else -> when (configView?.findViewById<RadioButton>(R.id.radioVoiceXiaotian)?.isChecked == true) {
                        true -> SecureStorage.VOICE_XIAOTIAN
                        else -> null
                    }
                }
            }
        }

        val sensitivity = (configView?.findViewById<SeekBar>(R.id.seekBarSensitivity)?.progress ?: 50) / 100f

        val config = if (editConfig != null) {
            editConfig.copy(
                keyword = keyword,
                roleId = selectedRole.id,
                roleName = selectedRole.name,
                voiceId = voiceId,
                sensitivity = sensitivity
            )
        } else {
            WakeWordConfig(
                keyword = keyword,
                roleId = selectedRole.id,
                roleName = selectedRole.name,
                voiceId = voiceId,
                sensitivity = sensitivity
            )
        }

        // 保存配置
        if (editConfig != null) {
            val index = wakeWordConfigs.indexOfFirst { it.id == config.id }
            if (index >= 0) {
                wakeWordConfigs[index] = config
            }
        } else {
            wakeWordConfigs.add(config)
        }

        secureStorage.storeWakeWordConfigs(wakeWordConfigs)
        updateRecyclerView()
        updateEmptyState()

        // 如果有启用的配置，自动启动语音助手服务
        val hasEnabled = wakeWordConfigs.any { it.enabled }
        if (hasEnabled) {
            startVoiceAssistantService()
        }

        hideConfigDialog()
    }

    private fun deleteConfig(config: WakeWordConfig) {
        wakeWordConfigs.remove(config)
        secureStorage.storeWakeWordConfigs(wakeWordConfigs)
        updateRecyclerView()
        updateEmptyState()

        // 如果没有启用的配置，停止服务
        val hasEnabled = wakeWordConfigs.any { it.enabled }
        if (!hasEnabled) {
            stopVoiceAssistantService()
        }
    }

    private fun toggleEnabled(config: WakeWordConfig, enabled: Boolean) {
        val index = wakeWordConfigs.indexOfFirst { it.id == config.id }
        if (index >= 0) {
            wakeWordConfigs[index] = config.copy(enabled = enabled)
            secureStorage.storeWakeWordConfigs(wakeWordConfigs)
        }

        // 根据是否有启用的配置来启动/停止服务
        val hasEnabled = wakeWordConfigs.any { it.enabled }
        if (hasEnabled) {
            startVoiceAssistantService()
        } else {
            stopVoiceAssistantService()
        }
    }

    private fun startVoiceAssistantService() {
        val intent = android.content.Intent(context, VoiceAssistantService::class.java).apply {
            action = VoiceAssistantService.ACTION_START
        }
        context.startForegroundService(intent)
    }

    private fun stopVoiceAssistantService() {
        val intent = android.content.Intent(context, VoiceAssistantService::class.java).apply {
            action = VoiceAssistantService.ACTION_STOP
        }
        context.startService(intent)
    }

    /**
     * 唤醒词列表适配器
     */
    inner class WakeWordAdapter : RecyclerView.Adapter<WakeWordViewHolder>() {

        override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): WakeWordViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_wake_word, parent, false)
            return WakeWordViewHolder(view)
        }

        override fun onBindViewHolder(holder: WakeWordViewHolder, position: Int) {
            holder.bind(wakeWordConfigs[position])
        }

        override fun getItemCount(): Int = wakeWordConfigs.size
    }

    inner class WakeWordViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {

        fun bind(config: WakeWordConfig) {
            itemView.findViewById<TextView>(R.id.textKeyword)?.text = config.keyword
            itemView.findViewById<TextView>(R.id.textRoleName)?.text = config.roleName
            itemView.findViewById<SwitchMaterial>(R.id.switchEnabled)?.isChecked = config.enabled

            // 显示音色
            val textVoiceName = itemView.findViewById<TextView>(R.id.textVoiceName)
            if (config.voiceId != null) {
                val voiceName = when (config.voiceId) {
                    SecureStorage.VOICE_VV -> "VV (活泼女声)"
                    SecureStorage.VOICE_XIAOHE -> "小荷 (甜美女声)"
                    SecureStorage.VOICE_YUNZHOU -> "云舟 (沉稳男声)"
                    SecureStorage.VOICE_XIAOTIAN -> "小天 (磁性男声)"
                    else -> null
                }
                if (voiceName != null) {
                    textVoiceName?.text = voiceName
                    textVoiceName?.visibility = View.VISIBLE
                } else {
                    textVoiceName?.visibility = View.GONE
                }
            } else {
                textVoiceName?.visibility = View.GONE
            }

            // 开关监听
            itemView.findViewById<SwitchMaterial>(R.id.switchEnabled)?.setOnCheckedChangeListener { _, isChecked ->
                toggleEnabled(config, isChecked)
            }

            // 编辑按钮
            itemView.findViewById<TextView>(R.id.btnEdit)?.setOnClickListener {
                showConfigDialog(config)
            }

            // 删除按钮
            itemView.findViewById<TextView>(R.id.btnDelete)?.setOnClickListener {
                deleteConfig(config)
            }
        }
    }
}
