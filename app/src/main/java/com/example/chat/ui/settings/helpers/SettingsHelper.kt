package com.example.chat.ui.settings.helpers

import android.annotation.SuppressLint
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
import com.example.chat.ui.common.ToastTop
import com.example.chat.ui.role.config.theme.MorandiColors
import com.example.chat.ui.role.config.theme.PersonalityTheme
import java.io.File
import java.io.FileOutputStream

/**
 * Settings 页辅助类（Planner-First 精简版）。
 *
 */
class SettingsHelper(
    private val activity: AppCompatActivity,
    private val preferencesStorage: PreferencesStorage,
    private val secureStorage: SecureStorage,
    private val binding: ActivitySettingsBinding
) {
    fun loadSettings() {
        updateParamsSummary()
        updateTermuxTimeoutDisplay()
        updateAskUserTimeoutDisplay()
        updateFileReadContentMaxDisplay()
        updateFileReadChunkLinesDisplay()
        updateFileReadChunkCharsDisplay()
        updateObservationDefaultMaxDisplay()
        updateObservationHeavyMaxDisplay()
        loadMemoryApiUrlSettings()
        loadArkApiKeySettings()
        loadUserAvatar()
    }

    /**
     * 显示模型参数配置弹窗（精简：只剩温度 + 最大输出 token + 流式）
     */
    @SuppressLint("DefaultLocale")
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

            val composeTemperature = view.findViewById<androidx.compose.ui.platform.ComposeView>(R.id.temperatureSliderCompose)
            val textTempValue = view.findViewById<android.widget.TextView>(R.id.textTemperatureValue)
            val editMaxTokens = view.findViewById<android.widget.EditText>(R.id.editOrchestratorMaxTokens)
            val chipGroupMaxTokens = view.findViewById<com.google.android.material.chip.ChipGroup>(R.id.chipGroupOrchestratorMaxTokens)
            val switchStream = view.findViewById<com.google.android.material.switchmaterial.SwitchMaterial>(R.id.switchStream)
            val btnClose = view.findViewById<android.widget.ImageView>(R.id.btnClose)
            val btnCancel = view.findViewById<android.widget.TextView>(R.id.btnCancel)
            val btnSave = view.findViewById<android.widget.TextView>(R.id.btnSave)

            val presets = listOf(2000, 4000, 8000, 16000)
            val chipIds = listOf(R.id.chipOrchToken2000, R.id.chipOrchToken4000, R.id.chipOrchToken8000, R.id.chipOrchToken16000)

            val currentTemp = preferencesStorage.temperature
            val currentMax = preferencesStorage.plannerMaxOutputTokens

            val initialPercent = (currentTemp / 2.0f * 100f).toInt().coerceIn(0, 100)
            val tempState = androidx.compose.runtime.mutableIntStateOf(initialPercent)
            textTempValue.text = String.format("%.1f", currentTemp)
            composeTemperature.apply {
                setViewCompositionStrategy(
                    androidx.compose.ui.platform.ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed
                )
                setContent {
                    PersonalityTheme {
                        LabeledPercentageSlider(
                            label = "", description = "", value = tempState.intValue,
                            lowLabel = "精确", highLabel = "创意",
                            tint = MorandiColors.Accent, valueRange = 0..100, step = 5,
                            onValueChange = {
                                tempState.intValue = it
                                val temp = (it / 100.0f * 2.0f).coerceIn(0.0f, 2.0f)
                                textTempValue.text = String.format("%.1f", temp)
                            }
                        )
                    }
                }
            }

            editMaxTokens.setText(currentMax.toString())
            presets.indexOf(currentMax).takeIf { it >= 0 }?.let { chipGroupMaxTokens.check(chipIds[it]) }

            chipGroupMaxTokens.setOnCheckedStateChangeListener { _, checkedIds ->
                if (checkedIds.isNotEmpty()) {
                    val i = chipIds.indexOf(checkedIds[0])
                    if (i >= 0) editMaxTokens.setText(presets[i].toString())
                }
            }
            editMaxTokens.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) {
                    val v = s?.toString()?.toIntOrNull()
                    val i = presets.indexOf(v)
                    if (i >= 0) chipGroupMaxTokens.check(chipIds[i]) else chipGroupMaxTokens.clearCheck()
                }
            })

            switchStream.isChecked = preferencesStorage.streamEnabled

            btnClose.setOnClickListener { dismiss() }
            btnCancel.setOnClickListener { dismiss() }

            btnSave.setOnClickListener {
                preferencesStorage.temperature = (tempState.intValue / 100.0f * 2.0f).coerceIn(0.0f, 2.0f)
                val max = editMaxTokens.text.toString().toIntOrNull() ?: 8000
                preferencesStorage.plannerMaxOutputTokens = max.coerceIn(1000, 32000)
                preferencesStorage.streamEnabled = switchStream.isChecked
                updateParamsSummary()
                ToastTop.show(activity.findViewById(android.R.id.content), "参数配置已保存")
                dismiss()
            }
            setCanceledOnTouchOutside(true)
        }
        dialog.show()
    }

    /**
     * 显示 Memory API URL 配置弹窗
     */
    fun showMemoryApiUrlDialog() {
        val currentUrl = preferencesStorage.memoryApiBaseUrl ?: ""

        com.example.chat.ui.components.ModernDialogHelper.showSingleInputDialog(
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
        com.example.chat.ui.components.ModernDialogHelper.showSingleInputDialog(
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

    fun handleAvatarSelected(uri: Uri) {
        try {
            val inputStream = activity.contentResolver.openInputStream(uri)
            val avatarFile = File(activity.filesDir, "user_avatar.jpg")
            FileOutputStream(avatarFile).use { outputStream ->
                inputStream?.copyTo(outputStream)
            }
            inputStream?.close()
            preferencesStorage.userAvatarPath = avatarFile.absolutePath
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
        val max = preferencesStorage.plannerMaxOutputTokens
        val stream = if (preferencesStorage.streamEnabled) "开" else "关"
        binding.textParamsSummary.text = "温度 ${String.format("%.1f", temp)} / 输出$max / 流式$stream"
    }

    /**
     * 显示 Termux 脚本超时时间配置弹窗
     */
    fun showTermuxTimeoutDialog() {
        val currentTimeoutSec = preferencesStorage.termuxMaxTimeoutMs / 1000
        com.example.chat.ui.components.ModernDialogHelper.showSingleInputDialog(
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
     * 显示 AskUser 弹窗超时配置
     */
    fun showAskUserTimeoutDialog() {
        val currentTimeout = preferencesStorage.askUserTimeoutSeconds
        com.example.chat.ui.components.ModernDialogHelper.showSingleInputDialog(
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

    // ────────────────────── 读取文件工具截断配置 ──────────────────────

    /** readFile 全文解析字符上限（默认 500_000） */
    fun showFileReadContentMaxDialog() {
        val current = preferencesStorage.fileReadContentMaxChars
        com.example.chat.ui.components.ModernDialogHelper.showSingleInputDialog(
            context = activity,
            title = "readFile 全文截断",
            hint = "字符数",
            value = current.toString(),
            showHint = true,
            hintText = "范围 50_000~5_000_000。超过此字符数的文件内容会被硬截断（防止一次吃光上下文）。",
            isPassword = false
        ) { valueStr ->
            val v = valueStr.toIntOrNull()
            if (v == null) { showToast("请输入数字"); return@showSingleInputDialog }
            if (v !in 50_000..5_000_000) { showToast("需在 50_000~5_000_000 范围"); return@showSingleInputDialog }
            preferencesStorage.fileReadContentMaxChars = v
            updateFileReadContentMaxDisplay()
            showToast("已保存：${v} 字符")
        }
    }

    fun updateFileReadContentMaxDisplay() {
        binding.textFileReadContentMax.text = "${preferencesStorage.fileReadContentMaxChars} 字符"
    }

    /** readFile 分块读取每块最大行数（默认 500） */
    fun showFileReadChunkLinesDialog() {
        val current = preferencesStorage.fileReadChunkMaxLines
        com.example.chat.ui.components.ModernDialogHelper.showSingleInputDialog(
            context = activity,
            title = "readFile 分块行数",
            hint = "每块行数",
            value = current.toString(),
            showHint = true,
            hintText = "范围 50~5000。LLM 误传巨大 startLine/endLine 时，单块最多返回这么多行。",
            isPassword = false
        ) { valueStr ->
            val v = valueStr.toIntOrNull()
            if (v == null) { showToast("请输入数字"); return@showSingleInputDialog }
            if (v !in 50..5_000) { showToast("需在 50~5000 范围"); return@showSingleInputDialog }
            preferencesStorage.fileReadChunkMaxLines = v
            updateFileReadChunkLinesDisplay()
            showToast("已保存：每块最多 ${v} 行")
        }
    }

    fun updateFileReadChunkLinesDisplay() {
        binding.textFileReadChunkLines.text = "${preferencesStorage.fileReadChunkMaxLines} 行/块"
    }

    /** readFile 分块读取单块字符上限（默认 200_000） */
    fun showFileReadChunkCharsDialog() {
        val current = preferencesStorage.fileReadChunkMaxChars
        com.example.chat.ui.components.ModernDialogHelper.showSingleInputDialog(
            context = activity,
            title = "readFile 分块字符上限",
            hint = "字符数",
            value = current.toString(),
            showHint = true,
            hintText = "范围 10_000~1_000_000。分块结果的字符硬上限。",
            isPassword = false
        ) { valueStr ->
            val v = valueStr.toIntOrNull()
            if (v == null) { showToast("请输入数字"); return@showSingleInputDialog }
            if (v !in 10_000..1_000_000) { showToast("需在 10_000~1_000_000 范围"); return@showSingleInputDialog }
            preferencesStorage.fileReadChunkMaxChars = v
            updateFileReadChunkCharsDisplay()
            showToast("已保存：${v} 字符/块")
        }
    }

    fun updateFileReadChunkCharsDisplay() {
        binding.textFileReadChunkChars.text = "${preferencesStorage.fileReadChunkMaxChars} 字符/块"
    }

    /** 工具 observation 默认字符上限（默认 6000） */
    fun showObservationDefaultMaxDialog() {
        val current = preferencesStorage.observationDefaultMaxChars
        com.example.chat.ui.components.ModernDialogHelper.showSingleInputDialog(
            context = activity,
            title = "Observation 默认截断",
            hint = "字符数",
            value = current.toString(),
            showHint = true,
            hintText = "范围 1_000~50_000。普通工具 observation 字符硬上限。",
            isPassword = false
        ) { valueStr ->
            val v = valueStr.toIntOrNull()
            if (v == null) { showToast("请输入数字"); return@showSingleInputDialog }
            if (v !in 1_000..50_000) { showToast("需在 1_000~50_000 范围"); return@showSingleInputDialog }
            preferencesStorage.observationDefaultMaxChars = v
            updateObservationDefaultMaxDisplay()
            showToast("已保存：${v} 字符")
        }
    }

    fun updateObservationDefaultMaxDisplay() {
        binding.textObservationDefaultMax.text = "${preferencesStorage.observationDefaultMaxChars} 字符"
    }

    /** 重工具 observation 字符上限（默认 2000） */
    fun showObservationHeavyMaxDialog() {
        val current = preferencesStorage.observationHeavyMaxChars
        com.example.chat.ui.components.ModernDialogHelper.showSingleInputDialog(
            context = activity,
            title = "Observation 重工具截断",
            hint = "字符数",
            value = current.toString(),
            showHint = true,
            hintText = "范围 1_000~50_000。getUITree / readFile / 截图分析 等重工具的字符上限。",
            isPassword = false
        ) { valueStr ->
            val v = valueStr.toIntOrNull()
            if (v == null) { showToast("请输入数字"); return@showSingleInputDialog }
            if (v !in 1_000..50_000) { showToast("需在 1_000~50_000 范围"); return@showSingleInputDialog }
            preferencesStorage.observationHeavyMaxChars = v
            updateObservationHeavyMaxDisplay()
            showToast("已保存：${v} 字符")
        }
    }

    fun updateObservationHeavyMaxDisplay() {
        binding.textObservationHeavyMax.text = "${preferencesStorage.observationHeavyMaxChars} 字符"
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