package com.example.chat.ui.wakeword

import android.app.Dialog
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.CompoundButton
import android.widget.RadioButton
import android.widget.SeekBar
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
import com.example.chat.databinding.ItemWakeWordDialogBinding
import com.example.chat.infra.service.VoiceAssistantService
import com.example.chat.infra.storage.SecureStorage
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityWakeWordManageBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupToolbar()
        loadData()
        setupListeners()
    }

    private fun setupToolbar() {
        binding.toolbar.setNavigationOnClickListener {
            finish()
        }
    }

    private fun loadData() {
        lifecycleScope.launch {
            // 加载角色列表
            roles = roleManager.listRoles()

            // 加载唤醒词配置
            wakeWordConfigs.clear()
            wakeWordConfigs.addAll(secureStorage.getWakeWordConfigs())

            updateRecyclerView()
        }
    }

    private fun setupListeners() {
        binding.fabAdd.setOnClickListener {
            showAddDialog()
        }
    }

    private fun updateRecyclerView() {
        binding.recyclerView.apply {
            layoutManager = LinearLayoutManager(this@WakeWordManageActivity)
            adapter = WakeWordAdapter()
        }
    }

    /**
     * 显示添加唤醒词弹窗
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

        // 如果是编辑模式，填充现有数据
        if (editConfig != null) {
            dialogBinding.editKeyword.setText(editConfig.keyword)
            val roleIndex = roles.indexOfFirst { it.id == editConfig.roleId }
            if (roleIndex >= 0) {
                dialogBinding.spinnerRole.setSelection(roleIndex)
            }
            dialogBinding.seekBarSensitivity.progress = (editConfig.sensitivity * 100).toInt()

            when (editConfig.voiceId) {
                SecureStorage.VOICE_VV -> dialogBinding.radioVoiceVv.isChecked = true
                SecureStorage.VOICE_XIAOHE -> dialogBinding.radioVoiceXiaohe.isChecked = true
                SecureStorage.VOICE_YUNZHOU -> dialogBinding.radioVoiceYunzhou.isChecked = true
                SecureStorage.VOICE_XIAOTIAN -> dialogBinding.radioVoiceXiaotian.isChecked = true
                else -> dialogBinding.radioVoiceDefault.isChecked = true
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

            val sensitivity = dialogBinding.seekBarSensitivity.progress / 100f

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

            saveConfig(config, editConfig != null)
            dialog.dismiss()
        }

        dialogBinding.btnCancel.setOnClickListener {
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
        updateRecyclerView()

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
        updateRecyclerView()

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

    /**
     * 唤醒词列表适配器
     */
    inner class WakeWordAdapter : androidx.recyclerview.widget.RecyclerView.Adapter<WakeWordViewHolder>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): WakeWordViewHolder {
            val binding = ItemWakeWordDialogBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
            return WakeWordViewHolder(binding)
        }

        override fun onBindViewHolder(holder: WakeWordViewHolder, position: Int) {
            holder.bind(wakeWordConfigs[position])
        }

        override fun getItemCount(): Int = wakeWordConfigs.size
    }

    inner class WakeWordViewHolder(
        private val binding: ItemWakeWordDialogBinding
    ) : androidx.recyclerview.widget.RecyclerView.ViewHolder(binding.root) {

        fun bind(config: WakeWordConfig) {
            binding.textKeyword.text = config.keyword
            binding.textRoleName.text = config.roleName
            binding.switchEnabled.isChecked = config.enabled

            // 显示音色
            if (config.voiceId != null) {
                val voiceName = when (config.voiceId) {
                    SecureStorage.VOICE_VV -> "VV (活泼女声)"
                    SecureStorage.VOICE_XIAOHE -> "小荷 (甜美女声)"
                    SecureStorage.VOICE_YUNZHOU -> "云舟 (沉稳男声)"
                    SecureStorage.VOICE_XIAOTIAN -> "小天 (磁性男声)"
                    else -> null
                }
                if (voiceName != null) {
                    binding.textVoiceName.text = voiceName
                    binding.textVoiceName.visibility = View.VISIBLE
                } else {
                    binding.textVoiceName.visibility = View.GONE
                }
            } else {
                binding.textVoiceName.visibility = View.GONE
            }

            // 开关监听
            binding.switchEnabled.setOnCheckedChangeListener { _: CompoundButton, isChecked: Boolean ->
                toggleEnabled(config, isChecked)
            }

            // 编辑按钮
            binding.btnEdit.setOnClickListener {
                showAddDialog(config)
            }

            // 删除按钮
            binding.btnDelete.setOnClickListener {
                deleteConfig(config)
            }
        }
    }
}