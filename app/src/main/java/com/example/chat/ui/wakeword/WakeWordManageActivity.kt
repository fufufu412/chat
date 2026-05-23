package com.example.chat.ui.wakeword

import android.app.Dialog
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.CompoundButton
import android.widget.TextView
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.chat.R
import com.example.chat.core.role.BotRole
import com.example.chat.core.role.RoleManager
import com.example.chat.core.wakeword.WakeWordConfig
import com.example.chat.databinding.ActivityWakeWordManageBinding
import com.example.chat.databinding.DialogWakeWordConfigBinding
import com.example.chat.infra.service.voice.VoiceAssistantService
import com.example.chat.infra.storage.SecureStorage
import com.example.chat.ui.components.ModernDialogHelper
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject
import com.example.chat.ui.wakeword.adapter.WakeWordListAdapter

/**
 * 唤醒词管理界面
 */
@AndroidEntryPoint
class WakeWordManageActivity : AppCompatActivity() {

    private lateinit var binding: ActivityWakeWordManageBinding

    @Inject
    lateinit var secureStorage: SecureStorage

    @Inject
    lateinit var roleManager: RoleManager

    private var wakeWordConfigs = mutableListOf<WakeWordConfig>()
    private var roles = listOf<BotRole>()
    private lateinit var adapter: WakeWordListAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityWakeWordManageBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupToolbar()
        setupRecyclerView()
        loadData()
        setupListeners()
    }

    private fun setupToolbar() {
        binding.toolbar.setNavigationOnClickListener {
            finish()
        }
    }

    private fun setupRecyclerView() {
        adapter = WakeWordListAdapter(
            roles = roles,
            onEditClick = { config -> showAddDialog(config) },
            onDeleteClick = { config -> showDeleteConfirmDialog(config) },
            onToggleEnabled = { config, enabled -> toggleEnabled(config, enabled) }
        )
        binding.recyclerView.apply {
            layoutManager = LinearLayoutManager(this@WakeWordManageActivity)
            this.adapter = this@WakeWordManageActivity.adapter
        }

        // 点击空白处关闭滑动展开的项
        binding.recyclerView.addOnItemTouchListener(object : androidx.recyclerview.widget.RecyclerView.OnItemTouchListener {
            override fun onInterceptTouchEvent(rv: androidx.recyclerview.widget.RecyclerView, e: android.view.MotionEvent): Boolean {
                if (e.action == android.view.MotionEvent.ACTION_DOWN) {
                    this@WakeWordManageActivity.adapter.closeCurrentSwiped()
                }
                return false
            }

            override fun onTouchEvent(rv: androidx.recyclerview.widget.RecyclerView, e: android.view.MotionEvent) {}
            override fun onRequestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {}
        })
    }

    private fun loadData() {
        lifecycleScope.launch {
            // 加载角色列表
            roles = roleManager.listRoles()

            // 更新适配器的角色列表
            adapter = WakeWordListAdapter(
                roles = roles,
                onEditClick = { config -> showAddDialog(config) },
                onDeleteClick = { config -> showDeleteConfirmDialog(config) },
                onToggleEnabled = { config, enabled -> toggleEnabled(config, enabled) }
            )
            binding.recyclerView.adapter = adapter

            // 加载唤醒词配置
            wakeWordConfigs.clear()
            wakeWordConfigs.addAll(secureStorage.getWakeWordConfigs())

            adapter.submitList(wakeWordConfigs.toList())
        }
    }

    private fun setupListeners() {
        binding.fabAdd.setOnClickListener {
            showAddDialog()
        }
    }

    /**
     * 显示删除确认弹窗
     */
    private fun showDeleteConfirmDialog(config: WakeWordConfig) {
        ModernDialogHelper.showConfirmDialog(
            context = this,
            title = "删除唤醒词",
            message = "确定要删除「${config.keyword}」吗？",
            confirmText = "删除",
            cancelText = "取消"
        ) {
            deleteConfig(config)
        }
    }

    /**
     * 显示添加/编辑唤醒词弹窗
     */
    private fun showAddDialog(editConfig: WakeWordConfig? = null) {
        val dialog = Dialog(this, R.style.ThemeOverlay_Chat_BottomSheet)
        val dialogBinding = DialogWakeWordConfigBinding.inflate(layoutInflater)
        dialog.setContentView(dialogBinding.root)

        dialog.window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        dialog.window?.setGravity(android.view.Gravity.BOTTOM)

        // 设置标题
        dialogBinding.textTitle.text = if (editConfig != null) "编辑唤醒词" else "添加唤醒词"

        // 设置角色列表
        val roleNames = roles.map { it.name }
        val adapter = ArrayAdapter(this, R.layout.spinner_item, roleNames)
        dialogBinding.spinnerRole.adapter = adapter

        // 灵敏度选择相关
        val sensitivityTextIds = listOf(
            dialogBinding.textSensitivity25,
            dialogBinding.textSensitivity50,
            dialogBinding.textSensitivity75,
            dialogBinding.textSensitivity100
        )
        var selectedSensitivityIndex = 1  // 默认50%

        // 更新灵敏度选中状态显示
        fun updateSensitivityDisplay() {
            sensitivityTextIds.forEachIndexed { index, textView ->
                textView.setTextColor(
                    if (index == selectedSensitivityIndex)
                        getColor(R.color.text_primary)  // 选中：黑色
                    else
                        getColor(R.color.text_hint)     // 未选中：灰色
                )
            }
        }

        // 如果是编辑模式，填充现有数据
        if (editConfig != null) {
            dialogBinding.editKeyword.setText(editConfig.keyword)
            val roleIndex = roles.indexOfFirst { it.id == editConfig.roleId }
            if (roleIndex >= 0) {
                dialogBinding.spinnerRole.setSelection(roleIndex)
            }

            // 设置灵敏度选中状态
            selectedSensitivityIndex = when {
                editConfig.sensitivity <= 0.25f -> 0
                editConfig.sensitivity <= 0.50f -> 1
                editConfig.sensitivity <= 0.75f -> 2
                else -> 3
            }

            when (editConfig.voiceId) {
                SecureStorage.VOICE_VV -> dialogBinding.radioVoiceVv.isChecked = true
                SecureStorage.VOICE_XIAOHE -> dialogBinding.radioVoiceXiaohe.isChecked = true
                SecureStorage.VOICE_YUNZHOU -> dialogBinding.radioVoiceYunzhou.isChecked = true
                SecureStorage.VOICE_XIAOTIAN -> dialogBinding.radioVoiceXiaotian.isChecked = true
                else -> dialogBinding.radioVoiceDefault.isChecked = true
            }
        }

        // 设置灵敏度初始选中状态
        updateSensitivityDisplay()

        // 设置灵敏度点击监听
        sensitivityTextIds.forEachIndexed { index, textView ->
            textView.setOnClickListener {
                selectedSensitivityIndex = index
                updateSensitivityDisplay()
            }
        }

        // 保存按钮
        dialogBinding.btnSave.setOnClickListener {
            val keyword = dialogBinding.editKeyword.text.toString().trim()
            if (keyword.isEmpty()) {
                dialogBinding.editKeyword.error = "请输入唤醒词"
                return@setOnClickListener
            }

            val selectedRoleIndex = dialogBinding.spinnerRole.selectedItemPosition
            val selectedRole = roles[selectedRoleIndex]

            val voiceId = when (dialogBinding.radioGroupVoice.checkedRadioButtonId) {
                R.id.radioVoiceVv -> SecureStorage.VOICE_VV
                R.id.radioVoiceXiaohe -> SecureStorage.VOICE_XIAOHE
                R.id.radioVoiceYunzhou -> SecureStorage.VOICE_YUNZHOU
                R.id.radioVoiceXiaotian -> SecureStorage.VOICE_XIAOTIAN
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

            saveConfig(config, editConfig != null)
            dialog.dismiss()
        }

        dialogBinding.btnCancel.setOnClickListener {
            dialog.dismiss()
        }

        // 关闭按钮
        dialogBinding.btnClose.setOnClickListener {
            dialog.dismiss()
        }

        dialog.show()
    }

    /**
     * 保存配置
     */
    private fun saveConfig(config: WakeWordConfig, isEdit: Boolean) {
        if (isEdit) {
            val index = wakeWordConfigs.indexOfFirst { it.id == config.id }
            if (index >= 0) {
                wakeWordConfigs[index] = config
            }
        } else {
            wakeWordConfigs.add(config)
        }

        secureStorage.storeWakeWordConfigs(wakeWordConfigs)
        adapter.submitList(wakeWordConfigs.toList())

        // 如果有启用的配置，自动启动语音助手服务
        val hasEnabled = wakeWordConfigs.any { it.enabled }
        if (hasEnabled) {
            startVoiceAssistantService()
        }
    }

    /**
     * 删除配置
     */
    private fun deleteConfig(config: WakeWordConfig) {
        wakeWordConfigs.remove(config)
        secureStorage.storeWakeWordConfigs(wakeWordConfigs)
        adapter.submitList(wakeWordConfigs.toList())

        // 如果没有启用的配置，停止服务
        val hasEnabled = wakeWordConfigs.any { it.enabled }
        if (!hasEnabled) {
            stopVoiceAssistantService()
        }
    }

    /**
     * 切换启用状态
     */
    private fun toggleEnabled(config: WakeWordConfig, enabled: Boolean) {
        val index = wakeWordConfigs.indexOfFirst { it.id == config.id }
        if (index >= 0) {
            wakeWordConfigs[index] = config.copy(enabled = enabled)
            secureStorage.storeWakeWordConfigs(wakeWordConfigs)
            adapter.submitList(wakeWordConfigs.toList())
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
        val intent = Intent(this, VoiceAssistantService::class.java).apply {
            action = VoiceAssistantService.ACTION_START
        }
        startForegroundService(intent)
    }

    private fun stopVoiceAssistantService() {
        val intent = Intent(this, VoiceAssistantService::class.java).apply {
            action = VoiceAssistantService.ACTION_STOP
        }
        startService(intent)
    }
}
