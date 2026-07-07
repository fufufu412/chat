package com.example.chat.ui.settings.helpers

import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.chat.core.agent.config.AgentConfigLoader
import com.example.chat.databinding.SectionSshStatusBinding
import com.example.chat.infra.cli.termux.SshdManager
import com.example.chat.infra.storage.PreferencesStorage
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers

/**
 * SSH 状态 section 助手。
 *
 * 渲染与回写:
 *  - 折叠/展开交互
 *  - 失败统计快照(读 SshdManager.getStats())
 *  - 安装引导 banner(shouldShowInstallGuide() 时显示,内含可点击复制的命令)
 *  - "重置统计" 按钮(用户装好 sshd 后清掉旧数据)
 *  - "刷新" 按钮(立刻重读统计)
 *
 * 复用模式跟 AgentArtifactHelper 一样(loadSettings + setupToggles + setupListeners)。
 */
class SshStatusHelper(
    private val activity: AppCompatActivity,
    private val binding: SectionSshStatusBinding,
    private val preferencesStorage: PreferencesStorage,
    private val agentConfigLoader: AgentConfigLoader,
    private val sshdManager: SshdManager,
    private val showToast: (String) -> Unit = { msg ->
        Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
    },
) {
    private var sshStatusExpanded = false

    /** 初始化折叠交互 */
    fun setupToggles() {
        binding.btnSshStatusToggle.setOnClickListener { toggleSshStatus() }
    }

    /** 写入当前 ssh 配置到 UI */
    fun loadSettings() {
        val sshEnabled = agentConfigLoader.effectiveTermuxSshEnabled(preferencesStorage)
        // 标题区状态摘要：先显示后端是否启用，再通过异步探测刷新运行状态
        binding.textSshStatusSummary.text = if (sshEnabled) "运行中…" else "未启用"
        renderStats()

        if (sshEnabled) {
            activity.lifecycleScope.launch {
                val running = runCatching {
                    withContext(Dispatchers.IO) {
                        sshdManager.isSshdRunning(activity.applicationContext)
                    }
                }.getOrDefault(false)
                binding.textSshStatusSummary.text = if (running) "运行中" else "未运行"
            }
        }
    }

    /** 注册按钮事件 */
    fun setupListeners() {
        binding.btnSshResetStats.setOnClickListener {
            sshdManager.resetStats()
            showToast("统计已重置")
            renderStats()
        }
        binding.btnSshRefresh.setOnClickListener {
            renderStats()
            showToast("已刷新")
        }
    }

    // ── 内部 ──

    private fun toggleSshStatus() {
        sshStatusExpanded = !sshStatusExpanded
        binding.layoutSshStatus.visibility = if (sshStatusExpanded) View.VISIBLE else View.GONE
        binding.textSshStatusArrow.text = if (sshStatusExpanded) "▼" else "▶"
    }

    /**
     * 渲染失败统计 + 安装引导 banner + 最近失败详情。
     * 每次 onResume / 重置 / 刷新按钮都会调一次。
     */
    private fun renderStats() {
        val stats = sshdManager.getStats()
        // 引导 banner:shouldShowInstallGuide() 时显示
        binding.layoutSshInstallGuide.visibility =
            if (stats.shouldShowInstallGuide()) View.VISIBLE else View.GONE
        // 统计数字
        binding.textSshStatNotInstalled.text = "未安装: ${stats.notInstalled}"
        binding.textSshStatStartFail.text = "自启失败: ${stats.startFail}"
        binding.textSshStatAuthFailed.text = "认证失败: ${stats.authFailed}"
        binding.textSshStatOther.text = "其它: ${stats.other}"
        binding.textSshStatNotRunning.text = "未运行: ${stats.notRunning}"
        // 最近一次失败详情
        if (stats.lastFailureReason != null && stats.lastFailureAt > 0L) {
            binding.layoutSshLastFailure.visibility = View.VISIBLE
            binding.textSshLastFailureReason.text = "原因: ${reasonLabel(stats.lastFailureReason)}"
            binding.textSshLastFailureDetail.text = "详情: ${stats.lastFailureDetail ?: "-"}"
            binding.textSshLastFailureAt.text = "时间: ${formatTime(stats.lastFailureAt)}"
        } else {
            binding.layoutSshLastFailure.visibility = View.GONE
        }
    }

    private fun reasonLabel(reason: SshdManager.FailureReason): String = when (reason) {
        SshdManager.FailureReason.NOT_INSTALLED -> "未安装"
        SshdManager.FailureReason.NOT_RUNNING -> "未运行"
        SshdManager.FailureReason.AUTH_FAILED -> "认证失败"
        SshdManager.FailureReason.OTHER -> "其它"
    }

    private fun formatTime(timestampMs: Long): String {
        return try {
            java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault())
                .format(java.util.Date(timestampMs))
        } catch (_: Exception) {
            "-"
        }
    }
}
