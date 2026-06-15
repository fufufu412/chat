package com.example.chat.ui.settings.helpers

import android.net.Uri
import androidx.appcompat.app.AppCompatActivity
import coil.load
import coil.transform.CircleCropTransformation
import com.example.chat.R
import com.example.chat.databinding.ActivitySettingsBinding
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import com.example.chat.ui.components.ModernDialogHelper
import com.example.chat.ui.common.ToastTop
import java.io.File
import java.io.FileOutputStream

/**
 * 其他设置项管理 Helper
 * 负责管理模型参数、递归级别、API Key、用户头像等设置
 */
class SettingsHelper(
    private val activity: AppCompatActivity,
    private val preferencesStorage: PreferencesStorage,
    private val secureStorage: SecureStorage,
    private val binding: ActivitySettingsBinding
) {
    /**
     * 加载所有其他设置
     */
    fun loadSettings() {
        updateParamsSummary()
        updateMaxRecursionsDisplay()
        updateAgentAdvancedConfigDisplay()
        updateTermuxTimeoutDisplay()
        updateAskUserTimeoutDisplay()
        loadMemoryApiUrlSettings()
        loadArkApiKeySettings()
        loadUserAvatar()
    }

    /**
     * 显示模型参数配置弹窗
     */
    fun showModelParamsDialog() {
        if (activity.isFinishing || activity.isDestroyed) return

        val dialog = android.app.Dialog(activity, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            val view = activity.layoutInflater.inflate(R.layout.dialog_model_params, null)
            setContentView(view)

            window?.setLayout(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            )
            window?.setGravity(android.view.Gravity.BOTTOM)
            window?.setWindowAnimations(R.style.DialogSlideAnimation)

            // 初始化控件
            val textTemperatureValue = view.findViewById<android.widget.TextView>(R.id.textTemperatureValue)
            val sliderTemperature = view.findViewById<com.google.android.material.slider.Slider>(R.id.sliderTemperature)
            val textMaxTokensValue = view.findViewById<android.widget.TextView>(R.id.textMaxTokensValue)
            val chipGroupMaxTokens = view.findViewById<com.google.android.material.chip.ChipGroup>(R.id.chipGroupMaxTokens)
            val editMaxTokens = view.findViewById<com.google.android.material.textfield.TextInputEditText>(R.id.editMaxTokens)
            val switchStream = view.findViewById<com.google.android.material.switchmaterial.SwitchMaterial>(R.id.switchStream)
            val btnClose = view.findViewById<android.widget.ImageView>(R.id.btnClose)
            val btnSave = view.findViewById<android.widget.TextView>(R.id.btnSave)

            // Token 预设值映射
            val tokenPresets = listOf(500, 1000, 2000, 4000, 8000)
            val chipIds = listOf(
                R.id.chipToken500, R.id.chipToken1000, R.id.chipToken2000,
                R.id.chipToken4000, R.id.chipToken8000
            )

            // 加载当前值
            val currentTemp = preferencesStorage.temperature
            val currentMaxTokens = preferencesStorage.maxTokens
            sliderTemperature.value = currentTemp
            textTemperatureValue.text = String.format("%.1f", currentTemp)
            editMaxTokens.setText(currentMaxTokens.toString())
            textMaxTokensValue.text = currentMaxTokens.toString()
            switchStream.isChecked = preferencesStorage.streamEnabled

            // 设置 Chip 选择状态
            val presetIndex = tokenPresets.indexOf(currentMaxTokens)
            if (presetIndex >= 0) {
                chipGroupMaxTokens.check(chipIds[presetIndex])
            }

            // 温度滑块监听
            sliderTemperature.addOnChangeListener { _, value, _ ->
                textTemperatureValue.text = String.format("%.1f", value)
            }

            // Chip 选择监听
            chipGroupMaxTokens.setOnCheckedStateChangeListener { _, checkedIds ->
                if (checkedIds.isNotEmpty()) {
                    val chipId = checkedIds[0]
                    val index = chipIds.indexOf(chipId)
                    if (index >= 0) {
                        val tokens = tokenPresets[index]
                        editMaxTokens.setText(tokens.toString())
                        textMaxTokensValue.text = tokens.toString()
                    }
                }
            }

            // 自定义输入监听
            editMaxTokens.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) {
                    val value = s?.toString()?.toIntOrNull()
                    if (value != null) {
                        textMaxTokensValue.text = value.toString()
                        // 如果是预设值，选中对应 Chip
                        val index = tokenPresets.indexOf(value)
                        if (index >= 0) {
                            chipGroupMaxTokens.check(chipIds[index])
                        } else {
                            chipGroupMaxTokens.clearCheck()
                        }
                    }
                }
            })

            // 关闭按钮
            btnClose.setOnClickListener { dismiss() }

            // 保存按钮
            btnSave.setOnClickListener {
                // 保存温度
                preferencesStorage.temperature = sliderTemperature.value

                // 保存最大Token
                val maxTokens = editMaxTokens.text.toString().toIntOrNull() ?: 1000
                preferencesStorage.maxTokens = maxTokens.coerceIn(100, 8000)

                // 保存流式输出
                preferencesStorage.streamEnabled = switchStream.isChecked

                // 更新摘要显示
                updateParamsSummary()

                ToastTop.show(activity.findViewById(android.R.id.content), "参数配置已保存")
                dismiss()
            }

            setCanceledOnTouchOutside(true)
        }
        dialog.show()
    }

    /**
     * 显示工具递归级别选择弹窗
     */
    fun showMaxRecursionsDialog() {
        val options = arrayOf("干简单活（5次）", "有点难的东东（15次）", "世纪难题（25次）")

        ModernDialogHelper.showListDialog(
            context = activity,
            title = "选择工具递归级别",
            items = options
        ) { which ->
            preferencesStorage.maxRecursionsLevel = which
            updateMaxRecursionsDisplay()
            showToast("工具递归级别已保存")
        }
    }

    /**
     * 显示子Agent配置弹窗（迭代次数 + 超时时间），保存前校验合法性
     */
    fun showAgentAdvancedConfigDialog() {
        if (activity.isFinishing || activity.isDestroyed) return

        val currentMaxSteps = preferencesStorage.subAgentMaxSteps
        val currentTimeoutSec = (preferencesStorage.subAgentTimeoutMs / 1000).toInt()

        ModernDialogHelper.showDualInputDialog(
            context = activity,
            title = "子Agent配置",
            hint1 = "最大迭代次数",
            hint2 = "超时时间（秒）",
            value1 = currentMaxSteps.toString(),
            value2 = currentTimeoutSec.toString(),
            showHint = true,
            hintText = "迭代次数范围 5~50，超时范围 30~600秒。值越大Agent执行越久，但也消耗更多Token。"
        ) { stepsStr, timeoutStr ->
            // 解析输入
            val steps = stepsStr.toIntOrNull()
            val timeoutSec = timeoutStr.toIntOrNull()

            // 校验：迭代次数
            if (steps == null) {
                showToast("迭代次数必须是数字")
                return@showDualInputDialog
            }
            if (steps !in 5..50) {
                showToast("迭代次数需在 5~50 范围内")
                return@showDualInputDialog
            }

            // 校验：超时时间
            if (timeoutSec == null) {
                showToast("超时时间必须是数字")
                return@showDualInputDialog
            }
            if (timeoutSec !in 30..600) {
                showToast("超时时间需在 30~600秒 范围内")
                return@showDualInputDialog
            }

            // 保存
            preferencesStorage.subAgentMaxSteps = steps
            preferencesStorage.subAgentTimeoutMs = timeoutSec * 1000L
            updateAgentAdvancedConfigDisplay()
            showToast("子Agent配置已保存")
        }
    }

    /**
     * 显示 Memory API URL 配置弹窗
     */
    fun showMemoryApiUrlDialog() {
        val currentUrl = preferencesStorage.memoryApiBaseUrl ?: ""

        ModernDialogHelper.showSingleInputDialog(
            context = activity,
            title = "Memory API URL 配置",
            hint = "API URL",
            value = currentUrl,
            showHint = true,
            hintText = "输入记忆服务的 API 地址。留空则使用默认地址。"
        ) { url ->
            if (url.isNotBlank()) {
                val normalizedUrl = if (url.endsWith("/")) url else "$url/"
                preferencesStorage.memoryApiBaseUrl = normalizedUrl
                binding.textMemoryApiUrlStatus.text = normalizedUrl
                binding.textMemoryApiUrlStatus.setTextColor(activity.getColor(R.color.accent))
                showToast("Memory API URL 已保存")
            } else {
                preferencesStorage.memoryApiBaseUrl = null
                binding.textMemoryApiUrlStatus.text = "未配置"
                binding.textMemoryApiUrlStatus.setTextColor(activity.getColor(R.color.text_secondary))
                showToast("Memory API URL 已清除")
            }
        }
    }

    /**
     * 显示 ARK API Key 配置弹窗
     */
    fun showArkApiKeyConfigDialog() {
        val currentKey = secureStorage.arkApiKey

        ModernDialogHelper.showSingleInputDialog(
            context = activity,
            title = "ARK API Key 配置",
            hint = "ARK API Key",
            value = currentKey ?: "",
            showHint = true,
            hintText = "用于知识图谱向量语义检索。请输入火山引擎 ARK API Key。"
        ) { apiKey ->
            if (apiKey.isNotBlank()) {
                secureStorage.arkApiKey = apiKey
                binding.textArkApiKeyStatus.text = "已配置"
                binding.textArkApiKeyStatus.setTextColor(activity.getColor(R.color.accent))
                showToast("ARK API Key 已保存")
            } else {
                showToast("请输入 API Key")
            }
        }
    }

    /**
     * 处理用户头像选择
     */
    fun handleAvatarSelected(uri: Uri) {
        try {
            // Copy the image to app's internal storage
            val inputStream = activity.contentResolver.openInputStream(uri)
            val avatarFile = File(activity.filesDir, "user_avatar.jpg")
            FileOutputStream(avatarFile).use { outputStream ->
                inputStream?.copyTo(outputStream)
            }
            inputStream?.close()

            // Save the path to preferences
            preferencesStorage.userAvatarPath = avatarFile.absolutePath

            // Update the ImageView
            binding.imageUserAvatar.load(avatarFile) {
                crossfade(true)
                transformations(CircleCropTransformation())
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    // ==================== 私有方法 ====================

    private fun updateParamsSummary() {
        val temp = preferencesStorage.temperature
        val maxTokens = preferencesStorage.maxTokens
        val stream = if (preferencesStorage.streamEnabled) "开" else "关"
        binding.textParamsSummary.text = "温度 ${String.format("%.1f", temp)} / Token $maxTokens / 流式$stream"
    }

    private fun updateMaxRecursionsDisplay() {
        val level = preferencesStorage.maxRecursionsLevel
        val displayText = when (level) {
            0 -> "干简单活（5次）"
            1 -> "有点难的东东（15次）"
            2 -> "世纪难题（25次）"
            else -> "有点难的东东（15次）"
        }
        binding.textCurrentMaxRecursions.text = displayText
    }

    private fun updateAgentAdvancedConfigDisplay() {
        val steps = preferencesStorage.subAgentMaxSteps
        val timeoutSec = preferencesStorage.subAgentTimeoutMs / 1000
        binding.textAgentAdvancedConfig.text = "迭代$steps / 超时${timeoutSec}秒"
    }

    /**
     * 显示 Termux 脚本超时时间配置弹窗
     */
    fun showTermuxTimeoutDialog() {
        val options = arrayOf("60秒", "90秒", "120秒", "180秒", "300秒")
        val values = intArrayOf(60_000, 90_000, 120_000, 180_000, 300_000)
        val currentTimeout = preferencesStorage.termuxMaxTimeoutMs
        val currentIndex = values.indexOfFirst { it >= currentTimeout }.coerceAtLeast(0)

        ModernDialogHelper.showListDialog(
            context = activity,
            title = "脚本最大超时时间",
            items = options,
            selectedIndex = currentIndex
        ) { which ->
            preferencesStorage.termuxMaxTimeoutMs = values[which]
            updateTermuxTimeoutDisplay()
            showToast("超时时间已保存：${options[which]}")
        }
    }

    private fun updateTermuxTimeoutDisplay() {
        val timeoutMs = preferencesStorage.termuxMaxTimeoutMs
        binding.textTermuxTimeout.text = "${timeoutMs / 1000}秒"
    }

    /**
     * 显示 AskUser 弹窗超时配置
     */
    fun showAskUserTimeoutDialog() {
        val options = arrayOf("15秒", "30秒", "60秒", "120秒", "300秒")
        val values = intArrayOf(15, 30, 60, 120, 300)
        val currentTimeout = preferencesStorage.askUserTimeoutSeconds
        val currentIndex = values.indexOfFirst { it >= currentTimeout }.coerceAtLeast(0)

        ModernDialogHelper.showListDialog(
            context = activity,
            title = "用户回复超时时间",
            items = options,
            selectedIndex = currentIndex
        ) { which ->
            preferencesStorage.askUserTimeoutSeconds = values[which]
            updateAskUserTimeoutDisplay()
            showToast("超时时间已保存：${options[which]}")
        }
    }

    fun updateAskUserTimeoutDisplay() {
        val timeoutSeconds = preferencesStorage.askUserTimeoutSeconds
        binding.textAskUserTimeout.text = "${timeoutSeconds}秒"
    }

    private fun loadMemoryApiUrlSettings() {
        val memoryApiUrl = preferencesStorage.memoryApiBaseUrl
        if (!memoryApiUrl.isNullOrBlank()) {
            binding.textMemoryApiUrlStatus.text = memoryApiUrl
            binding.textMemoryApiUrlStatus.setTextColor(activity.getColor(R.color.accent))
        } else {
            binding.textMemoryApiUrlStatus.text = "未配置"
            binding.textMemoryApiUrlStatus.setTextColor(activity.getColor(R.color.text_secondary))
        }
    }

    private fun loadArkApiKeySettings() {
        val arkApiKey = secureStorage.arkApiKey
        if (!arkApiKey.isNullOrBlank()) {
            binding.textArkApiKeyStatus.text = "已配置"
            binding.textArkApiKeyStatus.setTextColor(activity.getColor(R.color.accent))
        } else {
            binding.textArkApiKeyStatus.text = "未配置"
            binding.textArkApiKeyStatus.setTextColor(activity.getColor(R.color.text_secondary))
        }
    }

    private fun loadUserAvatar() {
        val avatarPath = preferencesStorage.userAvatarPath
        if (avatarPath != null) {
            val avatarFile = File(avatarPath)
            if (avatarFile.exists()) {
                binding.imageUserAvatar.load(avatarFile) {
                    crossfade(true)
                    transformations(CircleCropTransformation())
                }
            }
        }
    }

    private fun showToast(message: String) {
        ToastTop.show(activity.findViewById(android.R.id.content), message)
    }
}
