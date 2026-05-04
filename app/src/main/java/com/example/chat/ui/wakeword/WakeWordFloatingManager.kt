package com.example.chat.ui.wakeword

import android.app.Dialog
import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.widget.RadioButton
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.R
import com.example.chat.core.role.BotRole
import com.example.chat.core.role.RoleManager
import com.example.chat.core.wakeword.WakeWordConfig
import com.example.chat.infra.service.VoiceAssistantService
import com.example.chat.infra.storage.SecureStorage
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 悬浮窗风格的唤醒词管理器
 * 使用 Dialog 方式实现，与设置页面风格一致
 */
@Singleton
class WakeWordFloatingManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val secureStorage: SecureStorage,
    private val roleManager: RoleManager
) {
    private var manageDialog: Dialog? = null
    private var configDialog: Dialog? = null

    private var wakeWordConfigs = mutableListOf<WakeWordConfig>()
    private var roles = listOf<BotRole>()

    private val lifecycleOwner
        get() = ProcessLifecycleOwner.get()

    /**
     * 显示唤醒词管理弹窗
     */
    fun show() {
        if (manageDialog?.isShowing == true) return

        // 创建带主题的 Context
        val themedContext = ContextThemeWrapper(context, R.style.Theme_Chat)

        manageDialog = Dialog(context, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            val view = LayoutInflater.from(themedContext).inflate(R.layout.dialog_wake_word_manage, null)
            setContentView(view)

            window?.setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            window?.setGravity(android.view.Gravity.BOTTOM)
            window?.setWindowAnimations(R.style.DialogSlideAnimation)

            // 关闭按钮
            view.findViewById<ImageView>(R.id.btnClose).setOnClickListener {
                dismiss()
            }

            // 添加按钮
            view.findViewById<TextView>(R.id.btnAdd).setOnClickListener {
                showConfigDialog()
            }

            // 加载数据
            loadData(view)

            setCanceledOnTouchOutside(true)
            show()
        }
    }

    /**
     * 隐藏弹窗
     */
    fun hide() {
        manageDialog?.dismiss()
        manageDialog = null
        configDialog?.dismiss()
        configDialog = null
    }

    private fun loadData(view: View) {
        lifecycleOwner.lifecycleScope.launch {
            // 加载角色列表
            roles = roleManager.listRoles()

            // 加载唤醒词配置
            wakeWordConfigs.clear()
            wakeWordConfigs.addAll(secureStorage.getWakeWordConfigs())

            updateRecyclerView(view)
            updateEmptyState(view)
        }
    }

    private fun updateRecyclerView(view: View) {
        val recyclerView = view.findViewById<RecyclerView>(R.id.recyclerView)
        recyclerView?.apply {
            layoutManager = LinearLayoutManager(context)
            adapter = WakeWordAdapter()
        }
    }

    private fun updateEmptyState(view: View) {
        val emptyState = view.findViewById<View>(R.id.emptyState)
        emptyState?.visibility = if (wakeWordConfigs.isEmpty()) View.VISIBLE else View.GONE
    }

    /**
     * 显示配置对话框
     */
    private fun showConfigDialog(editConfig: WakeWordConfig? = null) {
        configDialog?.dismiss()

        // 创建带主题的 Context
        val themedContext = ContextThemeWrapper(context, R.style.Theme_Chat)

        configDialog = Dialog(context, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            val view = LayoutInflater.from(themedContext).inflate(R.layout.dialog_wake_word_config_new, null)
            setContentView(view)

            window?.setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            window?.setGravity(android.view.Gravity.BOTTOM)
            window?.setWindowAnimations(R.style.DialogSlideAnimation)

            // 设置标题
            view.findViewById<TextView>(R.id.textTitle).text =
                if (editConfig != null) "编辑唤醒词" else "添加唤醒词"

            // 关闭按钮
            view.findViewById<ImageView>(R.id.btnClose).setOnClickListener {
                dismiss()
            }

            // 设置角色列表
            val roleNames = roles.map { it.name }
            val adapter = ArrayAdapter(context, R.layout.spinner_item, roleNames)
            view.findViewById<Spinner>(R.id.spinnerRole).adapter = adapter

            // 如果是编辑模式，填充现有数据
            if (editConfig != null) {
                view.findViewById<TextView>(R.id.editKeyword).text = editConfig.keyword
                val roleIndex = roles.indexOfFirst { it.id == editConfig.roleId }
                if (roleIndex >= 0) {
                    view.findViewById<Spinner>(R.id.spinnerRole).setSelection(roleIndex)
                }
                view.findViewById<SeekBar>(R.id.seekBarSensitivity).progress =
                    (editConfig.sensitivity * 100).toInt()

                when (editConfig.voiceId) {
                    SecureStorage.VOICE_VV -> view.findViewById<RadioButton>(R.id.radioVoiceVv).isChecked = true
                    SecureStorage.VOICE_XIAOHE -> view.findViewById<RadioButton>(R.id.radioVoiceXiaohe).isChecked = true
                    SecureStorage.VOICE_YUNZHOU -> view.findViewById<RadioButton>(R.id.radioVoiceYunzhou).isChecked = true
                    SecureStorage.VOICE_XIAOTIAN -> view.findViewById<RadioButton>(R.id.radioVoiceXiaotian).isChecked = true
                    else -> view.findViewById<RadioButton>(R.id.radioVoiceDefault).isChecked = true
                }
            }

            // 灵敏度显示
            view.findViewById<SeekBar>(R.id.seekBarSensitivity).setOnSeekBarChangeListener(
                object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                        view.findViewById<TextView>(R.id.textSensitivity).text = "$progress%"
                    }
                    override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                    override fun onStopTrackingTouch(seekBar: SeekBar?) {}
                }
            )

            // 取消按钮
            view.findViewById<TextView>(R.id.btnCancel).setOnClickListener {
                dismiss()
            }

            // 保存按钮
            view.findViewById<TextView>(R.id.btnSave).setOnClickListener {
                saveConfig(editConfig, view)
                dismiss()
            }

            setCanceledOnTouchOutside(true)
            show()
        }
    }

    private fun saveConfig(editConfig: WakeWordConfig?, view: View) {
        val keyword = view.findViewById<TextView>(R.id.editKeyword).text?.toString()?.trim()
        if (keyword.isNullOrEmpty()) {
            return
        }

        val selectedRoleIndex = view.findViewById<Spinner>(R.id.spinnerRole).selectedItemPosition
        val selectedRole = roles.getOrNull(selectedRoleIndex) ?: return

        val voiceId = when (view.findViewById<RadioButton>(R.id.radioVoiceVv).isChecked) {
            true -> SecureStorage.VOICE_VV
            else -> when (view.findViewById<RadioButton>(R.id.radioVoiceXiaohe).isChecked) {
                true -> SecureStorage.VOICE_XIAOHE
                else -> when (view.findViewById<RadioButton>(R.id.radioVoiceYunzhou).isChecked) {
                    true -> SecureStorage.VOICE_YUNZHOU
                    else -> when (view.findViewById<RadioButton>(R.id.radioVoiceXiaotian).isChecked) {
                        true -> SecureStorage.VOICE_XIAOTIAN
                        else -> null
                    }
                }
            }
        }

        val sensitivity = view.findViewById<SeekBar>(R.id.seekBarSensitivity).progress / 100f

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

        // 刷新列表
        manageDialog?.findViewById<RecyclerView>(R.id.recyclerView)?.adapter?.notifyDataSetChanged()
        manageDialog?.window?.decorView?.findViewById<View>(R.id.emptyState)?.let {
            it.visibility = if (wakeWordConfigs.isEmpty()) View.VISIBLE else View.GONE
        }

        // 如果有启用的配置，自动启动语音助手服务
        val hasEnabled = wakeWordConfigs.any { it.enabled }
        if (hasEnabled) {
            startVoiceAssistantService()
        }
    }

    private fun deleteConfig(config: WakeWordConfig) {
        wakeWordConfigs.remove(config)
        secureStorage.storeWakeWordConfigs(wakeWordConfigs)

        // 刷新列表
        manageDialog?.findViewById<RecyclerView>(R.id.recyclerView)?.adapter?.notifyDataSetChanged()
        manageDialog?.window?.decorView?.findViewById<View>(R.id.emptyState)?.let {
            it.visibility = if (wakeWordConfigs.isEmpty()) View.VISIBLE else View.GONE
        }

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

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): WakeWordViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_wake_word_dialog, parent, false)
            return WakeWordViewHolder(view)
        }

        override fun onBindViewHolder(holder: WakeWordViewHolder, position: Int) {
            holder.bind(wakeWordConfigs[position])
        }

        override fun getItemCount(): Int = wakeWordConfigs.size
    }

    inner class WakeWordViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {

        fun bind(config: WakeWordConfig) {
            itemView.findViewById<TextView>(R.id.textKeyword).text = config.keyword
            itemView.findViewById<TextView>(R.id.textRoleName).text = config.roleName
            itemView.findViewById<Switch>(R.id.switchEnabled).isChecked = config.enabled

            // 显示音色
            val textVoiceName = itemView.findViewById<TextView>(R.id.textVoiceName)
            if (config.voiceId != null) {
                val voiceName = when (config.voiceId) {
                    SecureStorage.VOICE_VV -> "VV"
                    SecureStorage.VOICE_XIAOHE -> "小荷"
                    SecureStorage.VOICE_YUNZHOU -> "云舟"
                    SecureStorage.VOICE_XIAOTIAN -> "小天"
                    else -> null
                }
                if (voiceName != null) {
                    textVoiceName.text = voiceName
                    textVoiceName.visibility = View.VISIBLE
                } else {
                    textVoiceName.visibility = View.GONE
                }
            } else {
                textVoiceName.visibility = View.GONE
            }

            // 开关监听
            itemView.findViewById<Switch>(R.id.switchEnabled).setOnCheckedChangeListener { _, isChecked ->
                toggleEnabled(config, isChecked)
            }

            // 编辑按钮
            itemView.findViewById<TextView>(R.id.btnEdit).setOnClickListener {
                showConfigDialog(config)
            }

            // 删除按钮
            itemView.findViewById<TextView>(R.id.btnDelete).setOnClickListener {
                deleteConfig(config)
            }
        }
    }
}
