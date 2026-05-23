package com.example.chat.ui.settings.helpers

import android.content.Intent
import android.os.Build
import androidx.appcompat.app.AppCompatActivity
import com.example.chat.R
import com.example.chat.databinding.ActivitySettingsBinding
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import com.example.chat.ui.components.ModernDialogHelper
import com.example.chat.ui.wakeword.WakeWordFloatingManager
import androidx.core.net.toUri

/**
 * 语音配置管理 Helper
 * 负责管理所有语音相关配置
 */
class VoiceConfigHelper(
    private val activity: AppCompatActivity,
    private val preferencesStorage: PreferencesStorage,
    private val secureStorage: SecureStorage,
    private val wakeWordFloatingManager: WakeWordFloatingManager,
    private val binding: ActivitySettingsBinding
) {
    /**
     * 加载所有语音配置设置
     */
    fun loadSettings() {
        loadDoubaoSettings()
        loadWakeWordSettings()
        loadRealtimeVoiceSettings()
    }

    /**
     * 显示豆包语音识别配置弹窗
     */
    fun showDoubaoConfigDialog() {
        val currentConfig = secureStorage.getDoubaoConfig()

        ModernDialogHelper.showDualInputDialog(
            context = activity,
            title = "豆包语音识别配置",
            hint1 = "APP ID",
            hint2 = "Token",
            value1 = currentConfig?.appId ?: "",
            value2 = currentConfig?.token ?: "",
            showHint = true,
            hintText = "请在火山引擎控制台获取凭证：\nhttps://console.volcengine.com/"
        ) { appId, token ->
            if (appId.isNotBlank() && token.isNotBlank()) {
                secureStorage.storeDoubaoConfig(appId, token)
                binding.textDoubaoStatus.text = "已配置"
                binding.textDoubaoStatus.setTextColor(activity.getColor(R.color.accent))
                showToast("豆包语音配置已保存")
            } else {
                showToast("请填写完整信息")
            }
        }
    }

    /**
     * 显示 TTS 音色配置弹窗
     */
    fun showDoubaoTTSConfigDialog() {
        val currentConfig = secureStorage.getDoubaoTTSConfig()
        val voices = arrayOf(
            // 多情感版本（推荐）- 支持完整情感表达
            SecureStorage.TTS_VOICE_GAOLENGYUJIE_EMO to "高冷御姐（多情感）",
            SecureStorage.TTS_VOICE_ROUMEINVYOU_EMO to "柔美女友（多情感）",
            SecureStorage.TTS_VOICE_LINJIANNVHAI to "邻家女孩（通用场景）",
            SecureStorage.TTS_VOICE_GAOLENGYUJIE to "高冷御姐（Moon版）",
            SecureStorage.TTS_VOICE_MEILINYYOU to "魅力女友（Moon版）"
        )

        ModernDialogHelper.showTtsConfigDialog(
            context = activity,
            appId = currentConfig?.appId ?: "",
            token = currentConfig?.token ?: "",
            selectedVoice = currentConfig?.voice ?: SecureStorage.TTS_VOICE_GAOLENGYUJIE_EMO,
            voices = voices
        ) { appId, token, voice ->
            if (appId.isNotBlank() && token.isNotBlank()) {
                secureStorage.storeDoubaoTTSConfig(appId, token, voice)
                preferencesStorage.ttsVoiceName = voice
                val voiceDisplayName = voices.find { it.first == voice }?.second ?: "高冷御姐（多情感）"
                binding.textCurrentTTSVoice.text = voiceDisplayName
                showToast("豆包语音合成配置已保存")
            } else {
                showToast("请填写完整信息")
            }
        }
    }

    /**
     * 显示实时语音配置弹窗
     */
    fun showRealtimeVoiceConfigDialog() {
        val currentConfig = secureStorage.getRealtimeVoiceConfig()

        ModernDialogHelper.showDualInputDialog(
            context = activity,
            title = "实时语音大模型配置",
            hint1 = "App ID",
            hint2 = "Token",
            value1 = currentConfig?.appId ?: "",
            value2 = currentConfig?.token ?: "",
            showHint = true,
            hintText = "配置豆包实时语音大模型，用于悬浮窗语音对话。"
        ) { appId, token ->
            if (appId.isNotBlank() && token.isNotBlank()) {
                secureStorage.storeRealtimeVoiceConfig(appId, token)
                binding.textRealtimeVoiceStatus.text = "已配置"
                binding.textRealtimeVoiceStatus.setTextColor(activity.getColor(R.color.accent))
                showToast("实时语音配置已保存")
            } else {
                showToast("请输入完整的配置信息")
            }
        }
    }

    /**
     * 处理唤醒词开关变化
     */
    fun onWakeWordToggleChanged(isChecked: Boolean) {
        secureStorage.wakeWordEnabled = isChecked
        updateWakeWordStatus(isChecked)

        if (isChecked) {
            // Check overlay permission
            if (!android.provider.Settings.canDrawOverlays(activity)) {
                showToast("请授予悬浮窗权限")
                val intent = Intent(
                    android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    "package:${activity.packageName}".toUri()
                )
                activity.startActivity(intent)
            } else {
                // Start voice assistant service
                com.example.chat.infra.service.voice.VoiceAssistantService.start(activity)
            }
        } else {
            com.example.chat.infra.service.voice.VoiceAssistantService.stop(activity)
        }
    }

    /**
     * 显示唤醒词管理悬浮窗
     */
    fun showWakeWordFloatingManager() {
        wakeWordFloatingManager.show(activity)
    }

    // ==================== 私有方法 ====================

    private fun loadDoubaoSettings() {
        val config = secureStorage.getDoubaoConfig()
        if (config != null) {
            binding.textDoubaoStatus.text = "已配置"
            binding.textDoubaoStatus.setTextColor(activity.getColor(R.color.accent))
        } else {
            binding.textDoubaoStatus.text = "未配置"
            binding.textDoubaoStatus.setTextColor(activity.getColor(R.color.text_secondary))
        }

        // Load TTS voice display name
        val ttsConfig = secureStorage.getDoubaoTTSConfig()
        if (ttsConfig != null) {
            binding.textCurrentTTSVoice.text = when (ttsConfig.voice) {
                // 多情感版本
                SecureStorage.TTS_VOICE_GAOLENGYUJIE_EMO -> "高冷御姐（多情感）"
                SecureStorage.TTS_VOICE_ROUMEINVYOU_EMO -> "柔美女友（多情感）"
                // Moon版本
                SecureStorage.TTS_VOICE_LINJIANNVHAI -> "邻家女孩（通用场景）"
                SecureStorage.TTS_VOICE_GAOLENGYUJIE -> "高冷御姐（Moon版）"
                SecureStorage.TTS_VOICE_MEILINYYOU -> "魅力女友（Moon版）"
                else -> "高冷御姐（多情感）"
            }
        } else {
            binding.textCurrentTTSVoice.text = "高冷御姐（多情感）（默认）"
        }
    }

    private fun loadWakeWordSettings() {
        val enabled = secureStorage.wakeWordEnabled
        updateWakeWordStatus(enabled)

        // Check if wake words are configured
        val configs = secureStorage.getWakeWordConfigs()
        if (configs.isEmpty()) {
            binding.textWakeWordStatus.text = "未配置唤醒词"
        }
    }

    private fun updateWakeWordStatus(enabled: Boolean) {
        binding.textWakeWordStatus.text = if (enabled) "已开启" else "已关闭"
        binding.textWakeWordStatus.setTextColor(
            if (enabled) activity.getColor(R.color.accent) else activity.getColor(R.color.text_secondary)
        )
    }

    private fun loadRealtimeVoiceSettings() {
        val config = secureStorage.getRealtimeVoiceConfig()
        if (config != null) {
            binding.textRealtimeVoiceStatus.text = "已配置"
            binding.textRealtimeVoiceStatus.setTextColor(activity.getColor(R.color.accent))
        } else {
            binding.textRealtimeVoiceStatus.text = "未配置"
            binding.textRealtimeVoiceStatus.setTextColor(activity.getColor(R.color.text_secondary))
        }
    }

    private fun showToast(message: String) {
        android.widget.Toast.makeText(activity, message, android.widget.Toast.LENGTH_SHORT).show()
    }
}
