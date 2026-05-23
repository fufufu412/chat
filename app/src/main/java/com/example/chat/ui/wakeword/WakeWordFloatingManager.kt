package com.example.chat.ui.wakeword

import android.app.Dialog
import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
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
import com.example.chat.core.wakeword.PresetKeyword
import com.example.chat.core.wakeword.WakeWordConfig
import com.example.chat.infra.service.voice.VoiceAssistantService
import com.example.chat.infra.storage.SecureStorage
import com.example.chat.ui.components.RoleSelectorDialog
import com.example.chat.ui.wakeword.adapter.WakeWordListAdapter
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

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
        // 同步加载角色列表（内存操作）
        roles = roleManager.listRoles()

        // 同步加载唤醒词配置
        wakeWordConfigs.clear()
        wakeWordConfigs.addAll(secureStorage.getWakeWordConfigs())

        // 更新 UI
        updateRecyclerView(view)
        updateEmptyState(view)

        // 提交数据到 adapter
        view.findViewById<RecyclerView>(R.id.recyclerView)?.adapter?.let { adapter ->
            if (adapter is WakeWordListAdapter) {
                adapter.submitList(wakeWordConfigs.toList())
            }
        }
    }

    private fun updateRecyclerView(view: View) {
        val recyclerView = view.findViewById<RecyclerView>(R.id.recyclerView)
        recyclerView?.apply {
            layoutManager = LinearLayoutManager(appContext)
            adapter = WakeWordListAdapter(
                roles = roles,
                onEditClick = { config ->
                    manageDialog?.context?.let { ctx ->
                        showConfigDialog(ctx, config)
                    }
                },
                onDeleteClick = { config ->
                    deleteConfig(config)
                },
                onToggleEnabled = { config, enabled ->
                    toggleEnabled(config, enabled)
                }
            )
        }
    }

    private fun updateEmptyState(view: View) {
        val emptyState = view.findViewById<View>(R.id.emptyState)
        emptyState?.visibility = if (wakeWordConfigs.isEmpty()) View.VISIBLE else View.GONE
    }

    private var selectedRole: BotRole? = null
    private var selectedKeywordIndex: Int = 0  // 选中的唤醒词索引
    private var selectedVoiceIndex: Int = 0    // 选中的音色索引 (0=默认, 1=VV, 2=小荷, 3=云舟, 4=小天)
    private var selectedSensitivityIndex: Int = 1  // 选中的灵敏度索引 (0=25%, 1=50%, 2=75%, 3=100%)

    /**
     * 显示配置对话框
     */
    private fun showConfigDialog(context: Context, editConfig: WakeWordConfig? = null) {
        configDialog?.dismiss()

        // 初始化选中角色
        if (editConfig != null) {
            selectedRole = roles.find { it.id == editConfig.roleId }
            // 查找唤醒词索引
            selectedKeywordIndex = PresetKeyword.PRESETS.indexOfFirst { it.keyword == editConfig.keyword }.takeIf { it >= 0 } ?: 0
            // 查找音色索引
            selectedVoiceIndex = when (editConfig.voiceId) {
                SecureStorage.VOICE_VV -> 1
                SecureStorage.VOICE_XIAOHE -> 2
                SecureStorage.VOICE_YUNZHOU -> 3
                SecureStorage.VOICE_XIAOTIAN -> 4
                else -> 0
            }
            // 查找灵敏度索引
            selectedSensitivityIndex = when {
                editConfig.sensitivity <= 0.25f -> 0
                editConfig.sensitivity <= 0.50f -> 1
                editConfig.sensitivity <= 0.75f -> 2
                else -> 3
            }
        } else {
            selectedRole = roles.firstOrNull()
            selectedKeywordIndex = 0
            selectedVoiceIndex = 0
            selectedSensitivityIndex = 1  // 默认50%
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

            // 设置唤醒词选择
            setupKeywordSelection(view)

            // 设置音色选择
            setupVoiceSelection(view)

            // 设置灵敏度选择
            setupSensitivitySelection(view)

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

    /**
     * 设置唤醒词选择
     */
    private fun setupKeywordSelection(view: View) {
        val textIds = listOf(
            R.id.textKeyword1, R.id.textKeyword2, R.id.textKeyword3, R.id.textKeyword4,
            R.id.textKeyword5, R.id.textKeyword6, R.id.textKeyword7, R.id.textKeyword8
        )

        // 更新选中状态显示
        fun updateSelectionDisplay() {
            textIds.forEachIndexed { index, textId ->
                val textView = view.findViewById<TextView>(textId)
                textView?.setTextColor(
                    if (index == selectedKeywordIndex)
                        view.context.getColor(R.color.text_primary)  // 选中：黑色
                    else
                        view.context.getColor(R.color.text_hint)     // 未选中：灰色
                )
            }
        }

        // 设置初始选中状态
        updateSelectionDisplay()

        // 设置点击监听
        textIds.forEachIndexed { index, textId ->
            view.findViewById<TextView>(textId)?.setOnClickListener {
                selectedKeywordIndex = index
                updateSelectionDisplay()
            }
        }
    }

    /**
     * 设置音色选择
     */
    private fun setupVoiceSelection(view: View) {
        val textIds = listOf(
            R.id.textVoiceDefault, R.id.textVoiceVv, R.id.textVoiceXiaohe,
            R.id.textVoiceYunzhou, R.id.textVoiceXiaotian
        )

        // 更新选中状态显示
        fun updateSelectionDisplay() {
            textIds.forEachIndexed { index, textId ->
                val textView = view.findViewById<TextView>(textId)
                textView?.setTextColor(
                    if (index == selectedVoiceIndex)
                        view.context.getColor(R.color.text_primary)  // 选中：黑色
                    else
                        view.context.getColor(R.color.text_hint)     // 未选中：灰色
                )
            }
        }

        // 设置初始选中状态
        updateSelectionDisplay()

        // 设置点击监听
        textIds.forEachIndexed { index, textId ->
            view.findViewById<TextView>(textId)?.setOnClickListener {
                selectedVoiceIndex = index
                updateSelectionDisplay()
            }
        }
    }

    /**
     * 设置灵敏度选择
     */
    private fun setupSensitivitySelection(view: View) {
        val textIds = listOf(
            R.id.textSensitivity25, R.id.textSensitivity50,
            R.id.textSensitivity75, R.id.textSensitivity100
        )

        // 更新选中状态显示
        fun updateSelectionDisplay() {
            textIds.forEachIndexed { index, textId ->
                val textView = view.findViewById<TextView>(textId)
                textView?.setTextColor(
                    if (index == selectedSensitivityIndex)
                        view.context.getColor(R.color.text_primary)  // 选中：黑色
                    else
                        view.context.getColor(R.color.text_hint)     // 未选中：灰色
                )
            }
        }

        // 设置初始选中状态
        updateSelectionDisplay()

        // 设置点击监听
        textIds.forEachIndexed { index, textId ->
            view.findViewById<TextView>(textId)?.setOnClickListener {
                selectedSensitivityIndex = index
                updateSelectionDisplay()
            }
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
        // 从预设列表获取选中的唤醒词
        val keyword = PresetKeyword.PRESETS.getOrNull(selectedKeywordIndex)?.keyword ?: return

        val selectedRole = this.selectedRole ?: return

        // 从索引获取音色
        val voiceId = when (selectedVoiceIndex) {
            1 -> SecureStorage.VOICE_VV
            2 -> SecureStorage.VOICE_XIAOHE
            3 -> SecureStorage.VOICE_YUNZHOU
            4 -> SecureStorage.VOICE_XIAOTIAN
            else -> null
        }

        // 从索引获取灵敏度
        val sensitivity = when (selectedSensitivityIndex) {
            0 -> 0.25f
            1 -> 0.50f
            2 -> 0.75f
            else -> 1.0f
        }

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
        manageDialog?.findViewById<RecyclerView>(R.id.recyclerView)?.adapter?.let { adapter ->
            if (adapter is WakeWordListAdapter) {
                adapter.submitList(wakeWordConfigs.toList())
            }
        }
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
        manageDialog?.findViewById<RecyclerView>(R.id.recyclerView)?.adapter?.let { adapter ->
            if (adapter is WakeWordListAdapter) {
                adapter.submitList(wakeWordConfigs.toList())
            }
        }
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
}
