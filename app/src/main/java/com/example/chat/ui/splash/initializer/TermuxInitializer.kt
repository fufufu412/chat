package com.example.chat.ui.splash.initializer

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.chat.infra.cli.termux.SshdManager
import com.example.chat.infra.cli.termux.TermuxConstants
import com.example.chat.infra.cli.termux.TermuxExecutor
import com.example.chat.infra.storage.PreferencesStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Termux 启动期预热器。
 *
 * 解决两个问题：
 * 1. 冷启动时 Termux 进程未就绪 → 用户首次执行命令会被 60s 死等吞掉。
 * 2. 用户首次打开本应用时若 Termux 从未启动过，需要自动拉一次 Termux UI，
 *    让用户完成首次 bootstrap 后回到本应用（[SplashActivity.onResume] 会重探测）。
 *
 * 拉 UI 走降级路径：仅在 [TermuxExecutor.ensureReady] 探测失败时触发，
 * 不会每次冷启动都抢用户焦点。拉起后用 SharedPreferences 写一个标志位，
 * SplashActivity 在 onResume 中看到这个标志会重探测一次，成功就清掉。
 *
 * 注意：拉 Termux UI 需要 Activity Context（不能从 applicationContext），
 * 所以 [initialize] 接收 Activity 参数；SplashActivity 传 this。
 */
@Singleton
class TermuxInitializer @Inject constructor(
    private val sshdManager: SshdManager,
    private val preferencesStorage: PreferencesStorage,
) {

    companion object {
        private const val TAG = "TermuxInitializer"
        private const val PREFS_NAME = "chatapp_init"
        private const val KEY_PENDING_TERMUX_WARMUP = "pending_termux_warmup"

        /** Termux 公开的 MainActivity。字符串方式启动避免硬依赖（ProGuard 友好 + 未装时优雅失败） */
        private const val TERMUX_PKG = "com.termux"
        private const val TERMUX_MAIN_ACTIVITY = "com.termux.app.TermuxActivity"
    }

    /**
     * 预热 Termux。
     *
     * @param activity 用于在需要降级时拉 Termux UI。传 null 时只发 RunCommandService，
     *                 不拉 UI（适用于非前台场景如热启动 / 调度任务）。
     * @return true 表示探测成功（READY），false 表示未就绪。
     */
    suspend fun initialize(activity: Activity?): Boolean = withContext(Dispatchers.IO) {
        val appContext = (activity?.applicationContext ?: return@withContext false)
            .applicationContext

        if (!TermuxExecutor.isTermuxInstalled(appContext)) {
            // 未安装：TermuxTool 内部会返回带安装步骤的明确错误，这里不强行拉 UI。
            Log.d(TAG, "Termux 未安装，跳过预热")
            return@withContext false
        }

        val state = TermuxExecutor.ensureReady(appContext)
        if (state == TermuxExecutor.ReadyState.READY) {
            Log.d(TAG, "Termux 已就绪，跳过预热")
            clearPendingWarmupFlag(appContext)
            // 最佳努力:确保 sshd 在跑。失败仅 log,不阻断 — Termux 进程就绪才是硬指标。
            // 用户即使没装 openssh / 没生成 hostkey,这里也只会 warn 一下,
            // 后续 SSH 连接失败会由 SshTermuxBackend 再兜底一次。
            runCatching { sshdManager.ensureSshdRunning(appContext) }
                .onFailure { Log.w(TAG, "sshd 自启异常(忽略): ${it.message}") }
            return@withContext true
        }

        // COLD：进程未就绪。降级策略——
        //   有 Activity 引用：拉 Termux UI 一次并等待 bootstrap，然后启动 sshd
        //   无 Activity 引用：只后台发 RunCommandService（不抢焦点；下次命令触发时再由 TermuxTool 兜底）
        // 当前 AppInitializer 唯一调用点始终传非空，但保留 null 分支以支持未来从非 Activity 入口接入。
        @Suppress("KotlinConstantConditions")
        if (activity != null) {
            if (!preferencesStorage.termuxAutoRecoveryEnabled) {
                Log.d(TAG, "Termux 自动恢复开关已关闭，跳过拉 UI")
                return@withContext false
            }
            Log.w(TAG, "Termux 未就绪，降级拉 Termux UI 并等待 bootstrap")
            setPendingWarmupFlag(appContext)
            launchTermuxUi(activity)
            val recovered = waitForTermuxReady(appContext)
            if (recovered) {
                Log.i(TAG, "Termux 已从 UI 启动并就绪")
                clearPendingWarmupFlag(appContext)
                runCatching { sshdManager.ensureSshdRunning(appContext) }
                    .onFailure { Log.w(TAG, "sshd 自启异常(忽略): ${it.message}") }
                return@withContext true
            } else {
                Log.w(TAG, "等待 Termux bootstrap 超时，保持 pending 标志等待用户切回")
            }
        } else {
            Log.w(TAG, "Termux 未就绪但无 Activity 引用，跳过拉 UI，依赖 TermuxTool 兜底错误")
        }
        false
    }

    /**
     * SplashActivity.onResume 调用：如果用户刚才是从 Termux 切回，
     * 重探测一次，成功就清掉标志并启动 sshd，让首条命令可直接执行。
     */
    suspend fun resumeIfPending(context: Context): Boolean = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        if (!hasPendingWarmupFlag(appContext)) return@withContext false
        if (!TermuxExecutor.isTermuxInstalled(appContext)) {
            clearPendingWarmupFlag(appContext)
            return@withContext false
        }
        // 强制重探测：先 reset 状态再 ensureReady（reset 会同时清 SharedPreferences 持久化）
        TermuxExecutor.resetReadyState(appContext)
        val ready = TermuxExecutor.ensureReady(appContext) == TermuxExecutor.ReadyState.READY
        if (ready) {
            Log.i(TAG, "用户从 Termux 切回，Termux 已就绪")
            clearPendingWarmupFlag(appContext)
            runCatching { sshdManager.ensureSshdRunning(appContext) }
                .onFailure { Log.w(TAG, "resumeIfPending 中 sshd 自启异常(忽略): ${it.message}") }
        } else {
            Log.d(TAG, "用户从 Termux 切回但 Termux 仍未就绪，保持 pending 标志")
        }
        ready
    }

    // ========== Termux UI 拉起 / 等待 ==========

    private fun launchTermuxUi(activity: Activity) {
        try {
            val intent = Intent().apply {
                setClassName(TERMUX_PKG, TERMUX_MAIN_ACTIVITY)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
            }
            // startActivity 与窗口相关，必须在主线程调用
            activity.runOnUiThread { activity.startActivity(intent) }
        } catch (e: Exception) {
            // Termux 未装或 MainActivity 路径变更——吃下异常，不让冷启动崩
            Log.w(TAG, "拉 Termux UI 失败（忽略）: ${e.message}")
        }
    }

    /**
     * 拉起 Termux UI 后，轮询等待 bootstrap 完成。
     *
     * @return true 表示在 RECOVERY_MAX_WAIT_MS 内探测到 READY
     */
    private suspend fun waitForTermuxReady(appContext: Context): Boolean {
        val maxWait = TermuxConstants.RECOVERY_MAX_WAIT_MS
        val interval = TermuxConstants.RECOVERY_POLL_INTERVAL_MS
        val attempts = maxWait / interval
        repeat(attempts.toInt()) {
            delay(interval)
            // 每次轮询都 reset，避免 stale READY/COLD 干扰
            TermuxExecutor.resetReadyState(appContext)
            if (TermuxExecutor.ensureReady(appContext) == TermuxExecutor.ReadyState.READY) {
                return true
            }
        }
        return false
    }

    // ========== 持久化标志 ==========

    private fun setPendingWarmupFlag(context: Context) {
        try {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_PENDING_TERMUX_WARMUP, true)
                .apply()
        } catch (e: Exception) {
            Log.w(TAG, "写 pending 标志失败: ${e.message}")
        }
    }

    private fun clearPendingWarmupFlag(context: Context) {
        try {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_PENDING_TERMUX_WARMUP)
                .apply()
        } catch (e: Exception) {
            Log.w(TAG, "清 pending 标志失败: ${e.message}")
        }
    }

    private fun hasPendingWarmupFlag(context: Context): Boolean = try {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_PENDING_TERMUX_WARMUP, false)
    } catch (e: Exception) {
        false
    }
}
