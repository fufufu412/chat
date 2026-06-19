package com.example.chat.ui.settings.helpers

import android.net.Uri
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDialog
import coil.load
import coil.transform.CircleCropTransformation
import com.example.chat.R
import com.example.chat.databinding.ActivitySettingsBinding
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import com.example.chat.ui.components.LabeledPercentageSlider
import com.example.chat.ui.components.ModernDialogHelper
import com.example.chat.ui.common.ToastTop
import com.example.chat.ui.role.config.theme.MorandiColors
import com.example.chat.ui.role.config.theme.PersonalityTheme
import java.io.File
import java.io.FileOutputStream

/**
 * 其他设置项管理 Helper
 * 负责管理模型参数、Agent配置、API Key、用户头像等设置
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
        updateAgentConfigDisplay()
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

        val dialog = AppCompatDialog(activity, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            val view = activity.layoutInflater.inflate(R.layout.dialog_model_params, null)
            setContentView(view)

            window?.setLayout(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            )
            window?.setGravity(android.view.Gravity.BOTTOM)
            window?.setWindowAnimations(R.style.DialogSlideAnimation)

            // 初始化控件
            val composeTemperature = view.findViewById<androidx.compose.ui.platform.ComposeView>(R.id.temperatureSliderCompose)
            val textTempValue = view.findViewById<android.widget.TextView>(R.id.textTemperatureValue)
            val textOrchMaxTokensValue = view.findViewById<android.widget.TextView>(R.id.textOrchestratorMaxTokensValue)
            val editOrchMaxTokens = view.findViewById<android.widget.EditText>(R.id.editOrchestratorMaxTokens)
            val chipGroupOrchMaxTokens = view.findViewById<com.google.android.material.chip.ChipGroup>(R.id.chipGroupOrchestratorMaxTokens)
            val orchTokenBadge = view.findViewById<android.widget.FrameLayout>(R.id.orchTokenBadge)
            val textSubMaxTokensValue = view.findViewById<android.widget.TextView>(R.id.textSubAgentMaxTokensValue)
            val editSubMaxTokens = view.findViewById<android.widget.EditText>(R.id.editSubAgentMaxTokens)
            val chipGroupSubMaxTokens = view.findViewById<com.google.android.material.chip.ChipGroup>(R.id.chipGroupSubAgentMaxTokens)
            val subTokenBadge = view.findViewById<android.widget.FrameLayout>(R.id.subTokenBadge)
            val switchStream = view.findViewById<com.google.android.material.switchmaterial.SwitchMaterial>(R.id.switchStream)
            val btnClose = view.findViewById<android.widget.ImageView>(R.id.btnClose)
            val btnCancel = view.findViewById<android.widget.TextView>(R.id.btnCancel)
            val btnSave = view.findViewById<android.widget.TextView>(R.id.btnSave)

            // 编排器 Token 预设值映射（Chip 显示 2k/4k/8k/16k，实际值为 2000/4000/8000/16000）
            val orchTokenPresets = listOf(2000, 4000, 8000, 16000)
            val orchChipIds = listOf(
                R.id.chipOrchToken2000, R.id.chipOrchToken4000,
                R.id.chipOrchToken8000, R.id.chipOrchToken16000
            )

            // 子 Agent Token 预设值映射（Chip 显示 2k/5k/8k/10k/16k）
            val subTokenPresets = listOf(2000, 5000, 8000, 10000, 16000)
            val subChipIds = listOf(
                R.id.chipSubToken2000, R.id.chipSubToken5000, R.id.chipSubToken8000,
                R.id.chipSubToken10000, R.id.chipSubToken16000
            )

            // 加载当前值
            val currentTemp = preferencesStorage.temperature
            val currentOrchMaxTokens = preferencesStorage.orchestratorMaxTokens
            val currentSubMaxTokens = preferencesStorage.subAgentMaxTokens

            // 温度 0.0-2.0 → 百分比 0-100
            val initialTemperaturePercent = (currentTemp / 2.0f * 100f).toInt().coerceIn(0, 100)
            val temperatureState = androidx.compose.runtime.mutableIntStateOf(initialTemperaturePercent)
            textTempValue.text = String.format("%.1f", currentTemp)
            composeTemperature.apply {
                setViewCompositionStrategy(
                    androidx.compose.ui.platform.ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed
                )
                setContent {
                    PersonalityTheme {
                        LabeledPercentageSlider(
                            label = "",
                            description = "",
                            value = temperatureState.intValue,
                            lowLabel = "精确",
                            highLabel = "创意",
                            tint = MorandiColors.Accent,
                            valueRange = 0..100,
                            step = 5,
                            onValueChange = {
                                temperatureState.intValue = it
                                val temp = (it / 100.0f * 2.0f).coerceIn(0.0f, 2.0f)
                                textTempValue.text = String.format("%.1f", temp)
                            }
                        )
                    }
                }
            }

            // 初始化编排器 Token
            editOrchMaxTokens.setText(currentOrchMaxTokens.toString())
            textOrchMaxTokensValue.text = currentOrchMaxTokens.toString()
            val orchPresetIndex = orchTokenPresets.indexOf(currentOrchMaxTokens)
            if (orchPresetIndex >= 0) {
                chipGroupOrchMaxTokens.check(orchChipIds[orchPresetIndex])
            }

            // 编排器 Badge 点击进入编辑模式
            textOrchMaxTokensValue.setOnClickListener {
                textOrchMaxTokensValue.visibility = android.view.View.GONE
                editOrchMaxTokens.visibility = android.view.View.VISIBLE
                editOrchMaxTokens.setText(textOrchMaxTokensValue.text)
                editOrchMaxTokens.requestFocus()
                // 光标移到末尾，避免全选产生紫色高亮
                editOrchMaxTokens.setSelection(editOrchMaxTokens.text.length)
                // 弹出软键盘
                val imm = activity.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
                imm?.showSoftInput(editOrchMaxTokens, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
            }

            // 编排器编辑态退出：失焦或回车 → 回到显示态
            val exitOrchEditMode = {
                val value = editOrchMaxTokens.text.toString().toIntOrNull()
                if (value != null && value in 1000..32000) {
                    textOrchMaxTokensValue.text = value.toString()
                    // 同步 Chip 选中状态
                    val index = orchTokenPresets.indexOf(value)
                    if (index >= 0) {
                        chipGroupOrchMaxTokens.check(orchChipIds[index])
                    } else {
                        chipGroupOrchMaxTokens.clearCheck()
                    }
                } else {
                    // 无效值恢复原值
                    textOrchMaxTokensValue.text = currentOrchMaxTokens.toString()
                    editOrchMaxTokens.setText(currentOrchMaxTokens.toString())
                }
                editOrchMaxTokens.visibility = android.view.View.GONE
                textOrchMaxTokensValue.visibility = android.view.View.VISIBLE
                // 收起软键盘
                val imm = activity.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
                imm?.hideSoftInputFromWindow(editOrchMaxTokens.windowToken, 0)
            }
            editOrchMaxTokens.setOnFocusChangeListener { _, hasFocus ->
                if (!hasFocus) exitOrchEditMode()
            }
            editOrchMaxTokens.setOnEditorActionListener { _, actionId, _ ->
                if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) {
                    editOrchMaxTokens.clearFocus()
                    true
                } else false
            }

            // 编排器 Chip 选择监听
            chipGroupOrchMaxTokens.setOnCheckedStateChangeListener { _, checkedIds ->
                if (checkedIds.isNotEmpty()) {
                    val chipId = checkedIds[0]
                    val index = orchChipIds.indexOf(chipId)
                    if (index >= 0) {
                        val tokens = orchTokenPresets[index]
                        textOrchMaxTokensValue.text = tokens.toString()
                        editOrchMaxTokens.setText(tokens.toString())
                    }
                }
            }

            // 初始化子 Agent Token
            editSubMaxTokens.setText(currentSubMaxTokens.toString())
            textSubMaxTokensValue.text = currentSubMaxTokens.toString()
            val subPresetIndex = subTokenPresets.indexOf(currentSubMaxTokens)
            if (subPresetIndex >= 0) {
                chipGroupSubMaxTokens.check(subChipIds[subPresetIndex])
            }

            // 子 Agent Badge 点击进入编辑模式
            textSubMaxTokensValue.setOnClickListener {
                textSubMaxTokensValue.visibility = android.view.View.GONE
                editSubMaxTokens.visibility = android.view.View.VISIBLE
                editSubMaxTokens.setText(textSubMaxTokensValue.text)
                editSubMaxTokens.requestFocus()
                // 光标移到末尾，避免全选产生紫色高亮
                editSubMaxTokens.setSelection(editSubMaxTokens.text.length)
                val imm = activity.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
                imm?.showSoftInput(editSubMaxTokens, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
            }

            // 子 Agent 编辑态退出：失焦或回车 → 回到显示态
            val exitSubEditMode = {
                val value = editSubMaxTokens.text.toString().toIntOrNull()
                if (value != null && value in 1000..32000) {
                    textSubMaxTokensValue.text = value.toString()
                    val index = subTokenPresets.indexOf(value)
                    if (index >= 0) {
                        chipGroupSubMaxTokens.check(subChipIds[index])
                    } else {
                        chipGroupSubMaxTokens.clearCheck()
                    }
                } else {
                    textSubMaxTokensValue.text = currentSubMaxTokens.toString()
                    editSubMaxTokens.setText(currentSubMaxTokens.toString())
                }
                editSubMaxTokens.visibility = android.view.View.GONE
                textSubMaxTokensValue.visibility = android.view.View.VISIBLE
                val imm = activity.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
                imm?.hideSoftInputFromWindow(editSubMaxTokens.windowToken, 0)
            }
            editSubMaxTokens.setOnFocusChangeListener { _, hasFocus ->
                if (!hasFocus) exitSubEditMode()
            }
            editSubMaxTokens.setOnEditorActionListener { _, actionId, _ ->
                if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) {
                    editSubMaxTokens.clearFocus()
                    true
                } else false
            }

            // 子 Agent Chip 选择监听
            chipGroupSubMaxTokens.setOnCheckedStateChangeListener { _, checkedIds ->
                if (checkedIds.isNotEmpty()) {
                    val chipId = checkedIds[0]
                    val index = subChipIds.indexOf(chipId)
                    if (index >= 0) {
                        val tokens = subTokenPresets[index]
                        textSubMaxTokensValue.text = tokens.toString()
                        editSubMaxTokens.setText(tokens.toString())
                    }
                }
            }

            switchStream.isChecked = preferencesStorage.streamEnabled

            // 关闭 / 取消按钮
            btnClose.setOnClickListener { dismiss() }
            btnCancel.setOnClickListener { dismiss() }

            // 保存按钮
            btnSave.setOnClickListener {
                // 保存温度：百分比 0-100 转回 0.0-2.0
                preferencesStorage.temperature = (temperatureState.intValue / 100.0f * 2.0f).coerceIn(0.0f, 2.0f)

                // 保存编排器最大Token（从显示态 TextView 读取）
                val orchMaxTokens = textOrchMaxTokensValue.text.toString().toIntOrNull() ?: 8000
                preferencesStorage.orchestratorMaxTokens = orchMaxTokens.coerceIn(1000, 32000)

                // 保存子Agent最大Token（从显示态 TextView 读取）
                val subMaxTokens = textSubMaxTokensValue.text.toString().toIntOrNull() ?: 10000
                preferencesStorage.subAgentMaxTokens = subMaxTokens.coerceIn(1000, 32000)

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
     * 显示 Agent 配置弹窗（编排器步数 + 子Agent迭代 + 子Agent超时），保存前校验合法性
     */
    fun showAgentConfigDialog() {
        if (activity.isFinishing || activity.isDestroyed) return

        val currentGlobalSteps = preferencesStorage.getMaxRecursions()
        val currentSubSteps = preferencesStorage.subAgentMaxSteps
        val currentSubTimeoutSec = (preferencesStorage.subAgentTimeoutMs / 1000).toInt()

        ModernDialogHelper.showTripleInputDialog(
            context = activity,
            title = "Agent 配置",
            label1 = "编排器最大步数",
            label2 = "子Agent迭代次数",
            label3 = "子Agent超时时间",
            hint1 = "范围 3~50",
            hint2 = "范围 5~50",
            hint3 = "秒，范围 30~600",
            value1 = currentGlobalSteps.toString(),
            value2 = currentSubSteps.toString(),
            value3 = currentSubTimeoutSec.toString(),
            showHint = true,
            hintText = "编排器步数控制整体规划轮次，子Agent迭代控制单个任务执行轮次。值越大能力越强，但消耗更多Token。"
        ) { globalStr, subStepsStr, subTimeoutStr ->
            // 解析
            val globalSteps = globalStr.toIntOrNull()
            val subSteps = subStepsStr.toIntOrNull()
            val subTimeoutSec = subTimeoutStr.toIntOrNull()

            // 校验：编排器步数
            if (globalSteps == null) {
                showToast("编排器步数必须是数字")
                return@showTripleInputDialog
            }
            if (globalSteps !in 3..50) {
                showToast("编排器步数需在 3~50 范围内")
                return@showTripleInputDialog
            }

            // 校验：子Agent迭代次数
            if (subSteps == null) {
                showToast("迭代次数必须是数字")
                return@showTripleInputDialog
            }
            if (subSteps !in 5..50) {
                showToast("迭代次数需在 5~50 范围内")
                return@showTripleInputDialog
            }

            // 校验：子Agent超时
            if (subTimeoutSec == null) {
                showToast("超时时间必须是数字")
                return@showTripleInputDialog
            }
            if (subTimeoutSec !in 30..600) {
                showToast("超时时间需在 30~600秒 范围内")
                return@showTripleInputDialog
            }

            // 保存：将编排器步数映射到 maxRecursionsLevel（取最近档位），或直接存值
            // 由于 maxRecursionsLevel 是 0/1/2 的档位制，改为直接存储数值
            preferencesStorage.globalMaxSteps = globalSteps
            preferencesStorage.subAgentMaxSteps = subSteps
            preferencesStorage.subAgentTimeoutMs = subTimeoutSec * 1000L
            updateAgentConfigDisplay()
            showToast("Agent 配置已保存")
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
        val orchMaxTokens = preferencesStorage.orchestratorMaxTokens
        val subMaxTokens = preferencesStorage.subAgentMaxTokens
        val stream = if (preferencesStorage.streamEnabled) "开" else "关"
        binding.textParamsSummary.text = "温度 ${String.format("%.1f", temp)} / 编排$orchMaxTokens / 子Agent$subMaxTokens / 流式$stream"
    }

    private fun updateAgentConfigDisplay() {
        val globalSteps = preferencesStorage.globalMaxSteps
        val subSteps = preferencesStorage.subAgentMaxSteps
        val subTimeoutSec = preferencesStorage.subAgentTimeoutMs / 1000
        binding.textAgentAdvancedConfig.text = "编排$globalSteps / 迭代$subSteps / 超时${subTimeoutSec}秒"
    }

    /**
     * 显示 Termux 脚本超时时间配置弹窗（自定义输入）
     */
    fun showTermuxTimeoutDialog() {
        val currentTimeoutSec = preferencesStorage.termuxMaxTimeoutMs / 1000

        ModernDialogHelper.showSingleInputDialog(
            context = activity,
            title = "脚本最大超时时间",
            hint = "超时时间（秒）",
            value = currentTimeoutSec.toString(),
            showHint = true,
            hintText = "范围 30~600秒。脚本执行超过此时间将强制终止。",
            isPassword = false
        ) { valueStr ->
            val timeoutSec = valueStr.toIntOrNull()
            if (timeoutSec == null) {
                showToast("请输入数字")
                return@showSingleInputDialog
            }
            if (timeoutSec !in 30..600) {
                showToast("超时时间需在 30~600秒 范围内")
                return@showSingleInputDialog
            }
            preferencesStorage.termuxMaxTimeoutMs = timeoutSec * 1000
            updateTermuxTimeoutDisplay()
            showToast("超时时间已保存：${timeoutSec}秒")
        }
    }

    private fun updateTermuxTimeoutDisplay() {
        val timeoutMs = preferencesStorage.termuxMaxTimeoutMs
        binding.textTermuxTimeout.text = "${timeoutMs / 1000}秒"
    }

    /**
     * 显示 AskUser 弹窗超时配置（自定义输入）
     */
    fun showAskUserTimeoutDialog() {
        val currentTimeout = preferencesStorage.askUserTimeoutSeconds

        ModernDialogHelper.showSingleInputDialog(
            context = activity,
            title = "用户回复超时时间",
            hint = "超时时间（秒）",
            value = currentTimeout.toString(),
            showHint = true,
            hintText = "范围 10~600秒。等待用户回复超过此时间将自动跳过。",
            isPassword = false
        ) { valueStr ->
            val timeoutSec = valueStr.toIntOrNull()
            if (timeoutSec == null) {
                showToast("请输入数字")
                return@showSingleInputDialog
            }
            if (timeoutSec !in 10..600) {
                showToast("超时时间需在 10~600秒 范围内")
                return@showSingleInputDialog
            }
            preferencesStorage.askUserTimeoutSeconds = timeoutSec
            updateAskUserTimeoutDisplay()
            showToast("超时时间已保存：${timeoutSec}秒")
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
