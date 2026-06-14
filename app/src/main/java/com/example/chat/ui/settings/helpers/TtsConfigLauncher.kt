package com.example.chat.ui.settings.helpers

import android.app.Activity
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import com.example.chat.ui.components.ModernDialogHelper
import com.example.chat.ui.common.UiNotifier

/**
 * 豆包 TTS 配置弹窗的独立启动器。
 *
 * 与 [VoiceConfigHelper] 解耦：原 helper 强依赖 `ActivitySettingsBinding`，
 * 本 launcher 只依赖 [Activity] + 存储 + 保存回调，可被任意 Activity / Fragment 调用。
 *
 * 典型场景：业务错误（"TTS 未配置"）点击"去设置"按钮时直接弹出，无需跳转
 * SettingsActivity。
 */
object TtsConfigLauncher {

    fun show(
        activity: Activity,
        secureStorage: SecureStorage,
        preferencesStorage: PreferencesStorage,
        onSaved: (() -> Unit)? = null
    ) {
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
                UiNotifier.success(activity.findViewById(android.R.id.content), "豆包语音合成配置已保存")
                onSaved?.invoke()
            } else {
                UiNotifier.warning(activity.findViewById(android.R.id.content), "请填写完整信息")
            }
        }
    }
}
