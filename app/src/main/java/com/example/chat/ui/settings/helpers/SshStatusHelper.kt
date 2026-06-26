package com.example.chat.ui.settings.helpers

import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.example.chat.core.agent.config.AgentConfigLoader
import com.example.chat.databinding.SectionSshStatusBinding
import com.example.chat.infra.cli.termux.SshdManager
import com.example.chat.infra.storage.PreferencesStorage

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
        // 标题区状态摘要
        binding.textSshStatusSummary.text = if (agentConfigLoader.effectiveTermuxSshEnabled(preferencesStorage)) {
            "启用"
        } else {
            "未启用"
        }
        renderStats()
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
     * 渲染失败统计 + 安装引导 banner。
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
    }
}
