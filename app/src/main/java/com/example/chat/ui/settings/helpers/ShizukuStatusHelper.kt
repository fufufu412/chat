package com.example.chat.ui.settings.helpers

import android.content.pm.PackageManager
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.example.chat.databinding.SectionShizukuStatusBinding
import rikka.shizuku.Shizuku

/**
 * Shizuku 状态 section 助手。
 *
 * 渲染与回写:
 *  - 折叠/展开交互
 *  - Binder 连接状态（Shizuku.getBinder()）
 *  - 权限授权状态（Shizuku.checkSelfPermission()）
 *  - Shizuku 版本号（Shizuku.getVersion()）
 *  - 未连接/未授权时的引导 banner + 授权按钮
 *  - 已授权能力说明
 *  - "刷新" 按钮
 *
 * 复用模式跟 SshStatusHelper 一样（loadSettings + setupToggles + setupListeners）。
 */
class ShizukuStatusHelper(
    private val activity: AppCompatActivity,
    private val binding: SectionShizukuStatusBinding,
    private val showToast: (String) -> Unit = { msg ->
        Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
    },
) {
    private var shizukuStatusExpanded = false

    /** 初始化折叠交互 */
    fun setupToggles() {
        binding.btnShizukuStatusToggle.setOnClickListener { toggleShizukuStatus() }
    }

    /** 写入当前 Shizuku 状态到 UI */
    fun loadSettings() {
        val binderConnected = Shizuku.getBinder() != null
        val permissionGranted = if (binderConnected) {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } else {
            false
        }
        val isReady = binderConnected && permissionGranted

        // 标题区状态摘要
        binding.textShizukuStatusSummary.text = when {
            isReady -> "已就绪"
            binderConnected -> "未授权"
            else -> "未连接"
        }

        // 折叠区内详情
        binding.textShizukuBinderStatus.text = "Binder 连接: ${if (binderConnected) "已连接" else "未连接"}"
        binding.textShizukuPermissionStatus.text = "应用权限: ${if (permissionGranted) "已授权" else "未授权"}"

        // Shizuku 版本
        val version = if (binderConnected) {
            try {
                val v = Shizuku.getVersion()
                if (v >= 0) "v${v / 10000}.${(v % 10000) / 100}.${v % 100}" else v.toString()
            } catch (_: Exception) {
                "-"
            }
        } else "-"
        binding.textShizukuVersion.text = "Shizuku 版本: $version"

        // 引导 banner：未连接或未授权时显示
        if (!isReady) {
            binding.layoutShizukuGuide.visibility = View.VISIBLE
            when {
                !binderConnected -> {
                    binding.textShizukuGuideTitle.text = "⚠️ Shizuku 未连接"
                    binding.textShizukuGuideDetail.text =
                        "设备控制、Shell 命令等 ADB 级功能依赖 Shizuku。请先安装并启动 Shizuku 应用。"
                    binding.btnShizukuRequestPermission.visibility = View.GONE
                }
                !permissionGranted -> {
                    binding.textShizukuGuideTitle.text = "⚠️ Shizuku 未授权"
                    binding.textShizukuGuideDetail.text =
                        "Shizuku 已连接，但本应用尚未获得授权。点击下方按钮授予 ADB 权限。"
                    binding.btnShizukuRequestPermission.visibility = View.VISIBLE
                }
            }
        } else {
            binding.layoutShizukuGuide.visibility = View.GONE
        }

        // 能力说明（已就绪时显示绿色提示）
        if (isReady) {
            binding.textShizukuCapabilities.text = "✅ 以下 ADB 级能力已可用：\n" +
                "· Shell 命令执行（input/am/pm/wm/screencap/settings）\n" +
                "· 设备控制（点击/滑动/按键/输入文字）\n" +
                "· 应用管理（启动/查询应用信息）"
        } else {
            binding.textShizukuCapabilities.text = "· Shell 命令执行（input/am/pm/wm/screencap/settings）\n" +
                "· 设备控制（点击/滑动/按键/输入文字）\n" +
                "· 应用管理（启动/查询应用信息）"
        }
    }

    /** 注册按钮事件 */
    fun setupListeners() {
        binding.btnShizukuRefresh.setOnClickListener {
            loadSettings()
            showToast("已刷新")
        }

        binding.btnShizukuRequestPermission.setOnClickListener {
            if (!Shizuku.isPreV11()
                && Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED
                && !Shizuku.shouldShowRequestPermissionRationale()
            ) {
                Shizuku.requestPermission(SHIZUKU_PERMISSION_REQUEST_CODE)
            }
        }
    }

    // ── 内部 ──

    private fun toggleShizukuStatus() {
        shizukuStatusExpanded = !shizukuStatusExpanded
        binding.layoutShizukuStatus.visibility = if (shizukuStatusExpanded) View.VISIBLE else View.GONE
        binding.textShizukuStatusArrow.text = if (shizukuStatusExpanded) "▼" else "▶"
    }

    companion object {
        private const val SHIZUKU_PERMISSION_REQUEST_CODE = 1002
    }
}
