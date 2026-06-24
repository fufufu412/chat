package com.example.chat.core.agent.config

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Agent 行为配置加载器（只读）。
 *
 * 来源：assets/config/agent_config.json。
 * 启动时一次性同步加载到内存，运行期不可变（避免引入状态不一致）。
 *
 * 加载失败时使用 [Defaults] 兜底，保证 Agent 永远能跑起来。
 *
 * 用途：
 * - 取代散落在 [com.example.chat.core.agent.tool.ToolExecutor] /
 *   [com.example.chat.core.agent.skill.SkillInjector] /
 *   [com.example.chat.core.agent.tool.ToolReflector] /
 *   [com.example.chat.core.agent.model.config.TerminationPolicy] 等
 *   文件里的硬编码数值。
 * - 用户偏好（温度、模型选择、API Key 等）不在本加载器范围，
 *   仍走 SettingsActivity / PreferencesStorage。
 */
@Singleton
class AgentConfigLoader @Inject constructor(
    @ApplicationContext private val appContext: Context
) {
    companion object {
        private const val TAG = "AgentConfigLoader"
        private const val CONFIG_PATH = "config/agent_config.json"
        private val gson = Gson()
    }

    private val snapshot: Snapshot by lazy { load() }

    val react: ReactConfig get() = snapshot.react
    val tool: ToolConfig get() = snapshot.tool
    val reflector: ReflectorConfig get() = snapshot.reflector
    val contextBudget: ContextBudgetConfig get() = snapshot.contextBudget

    private fun load(): Snapshot {
        return try {
            val text = appContext.assets.open(CONFIG_PATH).bufferedReader(Charsets.UTF_8).use { it.readText() }
            gson.fromJson(text, Snapshot::class.java)?.also {
                Log.i(TAG, "loaded $CONFIG_PATH: react.maxSteps=${it.react.maxSteps}, tool.defaultTimeoutMs=${it.tool.defaultTimeoutMs}")
            } ?: Defaults.snapshot
        } catch (e: Exception) {
            Log.w(TAG, "failed to load $CONFIG_PATH, falling back to defaults: ${e.message}")
            Defaults.snapshot
        }
    }

    // ─── DTO ───

    data class Snapshot(
        val react: ReactConfig = Defaults.react,
        val tool: ToolConfig = Defaults.tool,
        val reflector: ReflectorConfig = Defaults.reflector,
        val contextBudget: ContextBudgetConfig = Defaults.contextBudget
    )

    data class ReactConfig(
        val maxSteps: Int = 25,
        val minSteps: Int = 2,
        val stalledStepLimit: Int = 2,
        val finishConfidenceThreshold: Float = 0.92f
    )

    data class ToolConfig(
        val defaultTimeoutMs: Long = 60_000L,
        val longTimeoutMs: Long = 120_000L,
        val deviceActionDelayMs: Long = 200L
    )

    data class ReflectorConfig(
        val maxTracePerKey: Int = 8,
        val maxSkillBodyChars: Int = 4000
    )

    data class ContextBudgetConfig(
        /** 上下文压缩的 token 预算（与 ContextWindowGuard 对齐） */
        val contextTokenBudget: Int = 3000,
        /** 单轮工具 observation 长度上限（chars），按工具类型分档 */
        val observation: ObservationConfig = ObservationConfig()
    )

    data class ObservationConfig(
        val defaultMaxChars: Int = 6000,
        val heavyMaxChars: Int = 2000,
        val headRatio: Double = 0.66
    )

    /**
     * 默认值兜底（与 assets/config/agent_config.json 同步）。
     * 修改默认值时**两边都要改**。
     */
    private object Defaults {
        val react = ReactConfig()
        val tool = ToolConfig()
        val reflector = ReflectorConfig()
        val contextBudget = ContextBudgetConfig()
        val snapshot = Snapshot(react, tool, reflector, contextBudget)
    }
}
