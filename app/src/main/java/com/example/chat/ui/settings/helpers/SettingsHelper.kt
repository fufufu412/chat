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
        updateSshDisplay()
        updateSshKeyDisplay()
        // 文件读取 / Observation 截断 / askUser 超时配置已迁移到 Agent 行为 section
        loadMemoryApiUrlSettings()
        loadArkApiKeySettings()
        loadUserAvatar()
    }

    /**
     * 显示模型参数配置弹窗（精简：只剩温度，其他 maxTokens/stream 已下线）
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
            val btnClose = view.findViewById<android.widget.ImageView>(R.id.btnClose)
            val btnCancel = view.findViewById<android.widget.TextView>(R.id.btnCancel)
            val btnSave = view.findViewById<android.widget.TextView>(R.id.btnSave)

            val currentTemp = preferencesStorage.temperature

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

            btnClose.setOnClickListener { dismiss() }
            btnCancel.setOnClickListener { dismiss() }

            btnSave.setOnClickListener {
                preferencesStorage.temperature = (tempState.intValue / 100.0f * 2.0f).coerceIn(0.0f, 2.0f)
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
        binding.textParamsSummary.text = "温度 ${String.format("%.1f", temp)}"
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

    // ─────── SSH 后端 ───────

    /** 旧方案遗留的明文密钥文件路径（仅用于数据迁移） */
    private val legacySshKeyFile: File get() = File(activity.filesDir, ".ssh/id_ed25519")

    private fun updateSshDisplay() {
        val enabled = preferencesStorage.termuxSshEnabled
        binding.textTermuxSsh.text = if (enabled) "启用" else "关闭"
    }

    fun showSshToggleDialog() {
        com.example.chat.ui.components.ModernDialogHelper.showToggleDialog(
            context = activity,
            title = "SSH 后端(多脚本并发)",
            currentEnabled = preferencesStorage.termuxSshEnabled,
        ) { checked ->
            preferencesStorage.termuxSshEnabled = checked
            updateSshDisplay()
            showToast(if (checked) "SSH 已启用" else "SSH 已关闭")
        }
    }

    private fun updateSshKeyDisplay() {
        // 数据迁移：如果旧明文文件存在但加密存储为空，自动迁移并删除明文文件
        migrateLegacySshKeyIfNeeded()
        val hasKey = secureStorage.getSshPrivateKey() != null
        binding.textTermuxSshKey.text = if (hasKey) "已配置" else "未配置"
    }

    /**
     * 一次性迁移：旧方案（明文 filesDir/.ssh/id_ed25519）→ 新方案（EncryptedSharedPreferences）。
     * 迁移后删除明文文件，后续不再触发。
     */
    private fun migrateLegacySshKeyIfNeeded() {
        if (!legacySshKeyFile.exists()) return
        if (secureStorage.getSshPrivateKey() != null) {
            // 加密存储已有数据，只删除旧文件
            legacySshKeyFile.delete()
            return
        }
        try {
            val content = legacySshKeyFile.readText()
            if (content.isNotBlank()) {
                secureStorage.storeSshPrivateKey(content)
                legacySshKeyFile.delete()
                android.util.Log.i("SettingsHelper", "SSH 密钥已从明文文件迁移到加密存储")
            }
        } catch (e: Exception) {
            android.util.Log.w("SettingsHelper", "SSH 密钥迁移失败: ${e.message}")
        }
    }

    fun showSshKeyDialog() {
        // 迁移旧数据
        migrateLegacySshKeyIfNeeded()

        val hasExistingKey = secureStorage.getSshPrivateKey() != null

        val dialog = com.google.android.material.bottomsheet.BottomSheetDialog(
            activity, R.style.ThemeOverlay_Chat_BottomSheet
        )
        val view = activity.layoutInflater.inflate(R.layout.dialog_modern_ssh_key, null)
        dialog.setContentView(view)

        // 标题
        view.findViewById<android.widget.TextView>(R.id.textTitle).text = "导入 SSH 密钥"

        // 提示信息
        val textHint = view.findViewById<android.widget.TextView>(R.id.textHint)
        if (hasExistingKey) {
            val key = secureStorage.getSshPrivateKey()!!
            val keyType = when {
                key.contains("OPENSSH PRIVATE KEY") && key.contains("ed25519") -> "ed25519"
                key.contains("OPENSSH PRIVATE KEY") && key.contains("rsa") -> "rsa"
                key.contains("BEGIN RSA PRIVATE KEY") -> "rsa (PEM)"
                key.contains("OPENSSH PRIVATE KEY") -> "openssh"
                else -> "unknown"
            }
            textHint.text = "已配置密钥类型: $keyType (${key.length}B)\n如需更换，粘贴新密钥后点保存"
        } else {
            textHint.text = "Termux 端执行 cat ~/.ssh/id_ed25519 然后复制输出，粘贴到下方"
        }
        textHint.visibility = android.view.View.VISIBLE

        // 输入框
        val editInput = view.findViewById<com.google.android.material.textfield.TextInputEditText>(R.id.editInput)
        editInput.hint = if (hasExistingKey) "粘贴新密钥将覆盖现有配置…" else "粘贴 SSH 私钥内容…"

        // 删除按钮（仅已配置时显示）
        val btnDelete = view.findViewById<android.widget.TextView>(R.id.btnDelete)
        if (hasExistingKey) {
            btnDelete.visibility = android.view.View.VISIBLE
            btnDelete.setOnClickListener {
                secureStorage.removeSshPrivateKey()
                updateSshKeyDisplay()
                showToast("密钥已删除")
                dialog.dismiss()
            }
        }

        // 关闭 / 取消
        view.findViewById<android.widget.ImageView>(R.id.btnClose).setOnClickListener { dialog.dismiss() }
        view.findViewById<android.widget.TextView>(R.id.btnCancel).setOnClickListener { dialog.dismiss() }

        // 保存
        view.findViewById<android.widget.TextView>(R.id.btnSave).setOnClickListener {
            try {
                val raw = editInput.text.toString()
                if (raw.isBlank()) {
                    showToast("未输入内容，密钥未更改")
                    dialog.dismiss()
                    return@setOnClickListener
                }
                // 规范化:去掉行尾空白,\r\n→\n,去掉首尾空行,确保末尾换行
                val content = raw
                    .replace("\r\n", "\n")
                    .replace("\r", "\n")
                    .lineSequence()
                    .joinToString("\n") { it.trimEnd() }
                    .trimEnd()
                    .plus("\n")
                if (content.isBlank() || !content.contains("OPENSSH PRIVATE KEY")) {
                    showToast("密钥格式不正确(需为 ed25519 OPENSSH 私钥)")
                    return@setOnClickListener
                }
                secureStorage.storeSshPrivateKey(content)
                updateSshKeyDisplay()
                showToast("密钥已加密保存 (${content.length}B)")
                dialog.dismiss()
            } catch (e: Exception) {
                showToast("保存失败:${e.message}")
            }
        }

        dialog.behavior.apply {
            isFitToContents = true
            skipCollapsed = false
            isHideable = true
            state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        }
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN)
        dialog.show()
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