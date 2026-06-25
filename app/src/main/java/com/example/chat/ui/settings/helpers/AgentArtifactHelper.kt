package com.example.chat.ui.settings.helpers

import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.example.chat.core.agent.config.AgentConfigLoader
import com.example.chat.databinding.SectionAgentArtifactBinding
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.ui.settings.dialog.StringChoiceDialog

/**
 * 工具产物设置助手(P1 协议化重构)。
 *
 * 渲染与回写三个 user-level 配置:
 *  - 工具输出模式 (AUTO / RAW / STRUCTURED)
 *  - 产物保留天数 (0..90)
 *  - 单产物大小上限 (1KB..100MB,字节数)
 *
 * 完全照搬 [AgentBehaviorHelper] 的折叠模式(loadSettings + setupToggles + setupListeners)。
 * 挂载到 SettingsActivity 时通过 `<include>` 引用 `section_agent_artifact` 布局。
 */
class AgentArtifactHelper(
    private val activity: AppCompatActivity,
    private val binding: SectionAgentArtifactBinding,
    private val preferencesStorage: PreferencesStorage,
    private val agentConfigLoader: AgentConfigLoader,
    private val showToast: (String) -> Unit = { msg ->
        Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
    },
) {
    private var artifactExpanded = false

    /** 初始化折叠态 + 写入当前值 */
    fun setupToggles() {
        binding.btnAgentArtifactToggle.setOnClickListener { toggleArtifact() }
    }

    /** 写入当前配置到 text */
    fun loadSettings() {
        val mode = agentConfigLoader.effectiveToolOutputMode(preferencesStorage)
        val days = agentConfigLoader.effectiveArtifactRetentionDays(preferencesStorage)
        val maxBytes = agentConfigLoader.effectiveArtifactMaxBytes(preferencesStorage)

        binding.textToolOutputMode.text = mode
        binding.textArtifactRetentionDays.text = formatDays(days)
        binding.textArtifactMaxBytes.text = formatBytes(maxBytes)
    }

    /** 注册三个 row 的点击事件 */
    fun setupListeners() {
        binding.btnToolOutputMode.setOnClickListener { showToolOutputModePicker() }
        binding.btnArtifactRetentionDays.setOnClickListener { showRetentionDaysPicker() }
        binding.btnArtifactMaxBytes.setOnClickListener { showMaxBytesPicker() }
    }

    private fun toggleArtifact() {
        artifactExpanded = !artifactExpanded
        binding.layoutAgentArtifact.visibility = if (artifactExpanded) View.VISIBLE else View.GONE
        binding.textAgentArtifactArrow.text = if (artifactExpanded) "▼" else "▶"
    }

    private fun showToolOutputModePicker() {
        val current = agentConfigLoader.effectiveToolOutputMode(preferencesStorage)
        val options = listOf("AUTO", "RAW", "STRUCTURED")
        val descriptions = listOf(
            "智能(短文本透传,长数据自动落盘+摘要)",
            "原始(脚本 stdout 直接给 LLM,无摘要)",
            "协议化(强制落盘 + <output> 标签)",
        )
        val currentIdx = options.indexOf(current).coerceAtLeast(0)
        StringChoiceDialog.show(
            context = activity,
            title = "工具输出模式",
            options = options,
            descriptions = descriptions,
            currentIndex = currentIdx,
        ) { idx ->
            val picked = options[idx]
            preferencesStorage.toolOutputMode = picked
            loadSettings()
            showToast("已保存:$picked(立即生效)")
        }
    }

    private fun showRetentionDaysPicker() {
        val current = agentConfigLoader.effectiveArtifactRetentionDays(preferencesStorage)
        val options = listOf("0", "1", "3", "7", "14", "30", "90")
        val currentIdx = options.indexOf(current.toString()).coerceAtLeast(0)
        StringChoiceDialog.show(
            context = activity,
            title = "产物保留天数",
            options = options,
            descriptions = options.map { d ->
                if (d == "0") "永久保留(不清理)" else "保留 $d 天后自动清理"
            },
            currentIndex = currentIdx,
        ) { idx ->
            val days = options[idx].toInt()
            preferencesStorage.artifactRetentionDays = days
            loadSettings()
            showToast("已保存:${formatDays(days)}(立即生效)")
        }
    }

    private fun showMaxBytesPicker() {
        val current = agentConfigLoader.effectiveArtifactMaxBytes(preferencesStorage)
        val options = listOf("1MB", "5MB", "10MB", "50MB", "100MB")
        val bytesList = listOf(1L, 5L, 10L, 50L, 100L).map { it * 1024L * 1024L }
        val currentIdx = bytesList.indexOfFirst { it == current }
            .takeIf { it >= 0 } ?: 2 // 默认 10MB
        StringChoiceDialog.show(
            context = activity,
            title = "单产物大小上限",
            options = options,
            descriptions = options.map { "超过此大小不再落盘,直接给 LLM" },
            currentIndex = currentIdx,
        ) { idx ->
            val bytes = bytesList[idx]
            preferencesStorage.artifactMaxBytes = bytes
            loadSettings()
            showToast("已保存:${formatBytes(bytes)}(立即生效)")
        }
    }

    private fun formatDays(days: Int): String =
        if (days == 0) "永久保留" else "$days 天"

    private fun formatBytes(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> "${bytes / (1024L * 1024L)} MB"
        bytes >= 1024L -> "${bytes / 1024L} KB"
        else -> "$bytes B"
    }
}
