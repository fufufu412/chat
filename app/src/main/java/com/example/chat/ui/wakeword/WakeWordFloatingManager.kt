package com.example.chat.ui.wakeword

import android.app.Dialog
import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.RadioButton
import android.widget.SeekBar
import android.widget.TextView
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import coil.transform.CircleCropTransformation
import com.example.chat.R
import com.example.chat.core.role.BotRole
import com.example.chat.core.role.RoleManager
import com.example.chat.core.wakeword.WakeWordConfig
import com.example.chat.infra.service.VoiceAssistantService
import com.example.chat.infra.storage.SecureStorage
import com.example.chat.ui.components.RoleSelectorDialog
import com.google.android.material.switchmaterial.SwitchMaterial
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import com.example.chat.ui.wakeword.adapter.WakeWordListAdapter

/**
 * 悬浮窗风格的唤醒词管理器
 * 使用 Dialog 方式实现，与设置页面风格一致
 */
@Singleton
class WakeWordFloatingManager @Inject constructor(
    @ApplicationContext private val appContext: Context,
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
     * @param context 必须是 Activity Context，用于正确应用主题
     */
    fun show(context: Context) {
        if (manageDialog?.isShowing == true) return

        manageDialog = Dialog(context, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            val view = LayoutInflater.from(context).inflate(R.layout.dialog_wake_word_manage, null)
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
                showConfigDialog(context)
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
            layoutManager = LinearLayoutManager(appContext)
            adapter = WakeWordAdapter()
        }
    }

    private fun updateEmptyState(view: View) {
        val emptyState = view.findViewById<View>(R.id.emptyState)
        emptyState?.visibility = if (wakeWordConfigs.isEmpty()) View.VISIBLE else View.GONE
    }

    private var selectedRole: BotRole? = null

    /**
     * 显示配置对话框
     */
    private fun showConfigDialog(context: Context, editConfig: WakeWordConfig? = null) {
        configDialog?.dismiss()

        // 初始化选中角色
        if (editConfig != null) {
            selectedRole = roles.find { it.id == editConfig.roleId }
        } else {
            selectedRole = roles.firstOrNull()
        }

        configDialog = Dialog(context, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            val view = LayoutInflater.from(context).inflate(R.layout.dialog_wake_word_config_new, null)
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

            // 更新角色选择显示
            updateSelectedRoleDisplay(view)

            // 角色选择点击
            view.findViewById<View>(R.id.btnSelectRole).setOnClickListener {
                showRoleSelectDialog(context, view)
            }

            // 如果是编辑模式，填充现有数据
            if (editConfig != null) {
                view.findViewById<TextView>(R.id.editKeyword).text = editConfig.keyword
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

    private fun updateSelectedRoleDisplay(view: View) {
        val imageAvatar = view.findViewById<ImageView>(R.id.imageSelectedRoleAvatar)
        val textRoleName = view.findViewById<TextView>(R.id.textSelectedRoleName)

        selectedRole?.let { role ->
            textRoleName.text = role.name
            // 加载头像
            if (!role.avatar.isNullOrBlank()) {
                val avatarFile = File(appContext.filesDir, role.avatar)
                if (avatarFile.exists()) {
                    imageAvatar.load(avatarFile) {
                        transformations(CircleCropTransformation())
                    }
                } else {
                    imageAvatar.load(role.avatar) {
                        transformations(CircleCropTransformation())
                        placeholder(R.drawable.default_avatar)
                        error(R.drawable.default_avatar)
                    }
                }
            } else {
                imageAvatar.setImageResource(R.drawable.default_avatar)
            }
        } ?: run {
            textRoleName.text = "点击选择角色"
            imageAvatar.setImageResource(R.drawable.default_avatar)
        }
    }

    private fun showRoleSelectDialog(context: Context, configView: View) {
        // 过滤掉公众号角色
        val filteredRoles = roles.filter { !it.isOfficialAccount }
        if (filteredRoles.isEmpty()) {
            android.widget.Toast.makeText(context, "没有可用的AI角色", android.widget.Toast.LENGTH_SHORT).show()
            return
        }

        RoleSelectorDialog(
            context = context,
            roles = filteredRoles,
            selectedRoleId = selectedRole?.id
        ) { role ->
            selectedRole = role
            updateSelectedRoleDisplay(configView)
        }.show()
    }

    private fun saveConfig(editConfig: WakeWordConfig?, view: View) {
        val keyword = view.findViewById<TextView>(R.id.editKeyword).text?.toString()?.trim()
        if (keyword.isNullOrEmpty()) {
            return
        }

        val selectedRole = this.selectedRole ?: return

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

        val config = editConfig?.copy(
            keyword = keyword,
            roleId = selectedRole.id,
            roleName = selectedRole.name,
            voiceId = voiceId,
            sensitivity = sensitivity
        )
            ?: WakeWordConfig(
                keyword = keyword,
                roleId = selectedRole.id,
                roleName = selectedRole.name,
                voiceId = voiceId,
                sensitivity = sensitivity
            )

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
        val intent = android.content.Intent(appContext, VoiceAssistantService::class.java).apply {
            action = VoiceAssistantService.ACTION_START
        }
        appContext.startForegroundService(intent)
    }

    private fun stopVoiceAssistantService() {
        val intent = android.content.Intent(appContext, VoiceAssistantService::class.java).apply {
            action = VoiceAssistantService.ACTION_STOP
        }
        appContext.startService(intent)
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
            itemView.findViewById<SwitchMaterial>(R.id.switchEnabled).isChecked = config.enabled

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
            itemView.findViewById<SwitchMaterial>(R.id.switchEnabled).setOnCheckedChangeListener { _, isChecked ->
                toggleEnabled(config, isChecked)
            }

            // 编辑按钮
            itemView.findViewById<TextView>(R.id.btnEdit).setOnClickListener {
                manageDialog?.context?.let { ctx ->
                    showConfigDialog(ctx, config)
                }
            }

            // 删除按钮
            itemView.findViewById<TextView>(R.id.btnDelete).setOnClickListener {
                deleteConfig(config)
            }
        }
    }

    }
