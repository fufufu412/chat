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

        /** P1 协议化重构：合法的工具输出模式白名单 */
        private val VALID_TOOL_OUTPUT_MODES = setOf("AUTO", "RAW", "STRUCTURED")
        private val gson = Gson()
    }

    private val snapshot: Snapshot by lazy { load() }

    val react: ReactConfig get() = snapshot.react
    val tool: ToolConfig get() = snapshot.tool
    val reflector: ReflectorConfig get() = snapshot.reflector
    val contextBudget: ContextBudgetConfig get() = snapshot.contextBudget
    val fileRead: FileReadConfigDto get() = snapshot.fileRead
    val parallel: ParallelConfig get() = snapshot.parallel
    val delegation: DelegationConfig get() = snapshot.delegation
    val tools: ToolsConfig get() = snapshot.tools
    val termuxSsh: TermuxSshConfig get() = snapshot.termuxSsh
    val humanAssist: HumanAssistConfig get() = snapshot.humanAssist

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

    // ─────── 用户偏好覆盖（user-level > config-level） ───────
    // 这些方法每次调用实时读 SecureStorage，让设置页改动立即生效
    // 而不需要重新打包 agent_config.json

    fun effectiveObservationDefaultMaxChars(preferencesStorage: com.example.chat.infra.storage.PreferencesStorage): Int =
        preferencesStorage.observationDefaultMaxChars.takeIf { it > 0 } ?: snapshot.contextBudget.observation.defaultMaxChars

    fun effectiveObservationHeavyMaxChars(preferencesStorage: com.example.chat.infra.storage.PreferencesStorage): Int =
        preferencesStorage.observationHeavyMaxChars.takeIf { it > 0 } ?: snapshot.contextBudget.observation.heavyMaxChars

    fun effectiveFileReadContentMaxChars(preferencesStorage: com.example.chat.infra.storage.PreferencesStorage): Int =
        preferencesStorage.fileReadContentMaxChars.takeIf { it > 0 } ?: snapshot.fileRead.contentTruncateChars

    fun effectiveFileReadChunkMaxLines(preferencesStorage: com.example.chat.infra.storage.PreferencesStorage): Int =
        preferencesStorage.fileReadChunkMaxLines.takeIf { it > 0 } ?: snapshot.fileRead.maxLinesPerChunk

    fun effectiveFileReadChunkMaxChars(preferencesStorage: com.example.chat.infra.storage.PreferencesStorage): Int =
        preferencesStorage.fileReadChunkMaxChars.takeIf { it > 0 } ?: snapshot.fileRead.maxChunkChars

    // ─── P1 协议化重构：工具产物配置 effective 方法 ───

    /**
     * 工具输出模式,合法值:"AUTO" | "RAW" | "STRUCTURED"
     * 非法值兜底 "AUTO"。
     */
    fun effectiveToolOutputMode(preferencesStorage: com.example.chat.infra.storage.PreferencesStorage): String =
        preferencesStorage.toolOutputMode.takeIf { it in VALID_TOOL_OUTPUT_MODES } ?: "AUTO"

    /** 产物保留天数(夹紧到 0..90;0 = 永久保留) */
    fun effectiveArtifactRetentionDays(preferencesStorage: com.example.chat.infra.storage.PreferencesStorage): Int =
        preferencesStorage.artifactRetentionDays.coerceIn(0, 90)

    /**
     * 单产物字节上限(夹紧到 1KB..100MB)。
     *
     * @deprecated 该字段历史上只在清理阶段按 size 删除超大产物,跟"是否落盘"无关,
     * 且会破坏"大文件落盘 → LLM 按需 readFile"链路。ArtifactJanitor 已不再读取此值。
     * SharedPreferences 字段保留,本函数保留返回兼容值。
     */
    @Deprecated("不再影响任何运行时行为,仅保留兼容")
    fun effectiveArtifactMaxBytes(preferencesStorage: com.example.chat.infra.storage.PreferencesStorage): Long =
        preferencesStorage.artifactMaxBytes.coerceIn(1024L, 100L * 1024L * 1024L)

    // ─── 压缩配置 effective 方法（user-level > config-level） ───

    fun effectiveCompressionEnabled(preferencesStorage: com.example.chat.infra.storage.PreferencesStorage): Boolean =
        preferencesStorage.contextCompressionEnabled

    fun effectiveCompressionThresholdRatio(preferencesStorage: com.example.chat.infra.storage.PreferencesStorage): Double {
        val userValue = preferencesStorage.contextCompressionThresholdRatio.toDouble()
        return if (userValue in 0.05..0.95) userValue else snapshot.contextBudget.compressionThresholdRatio
    }

    fun effectiveCompressionTargetRatio(preferencesStorage: com.example.chat.infra.storage.PreferencesStorage): Double {
        val userValue = preferencesStorage.contextCompressionTargetRatio.toDouble()
        return if (userValue in 0.10..0.80) userValue else snapshot.contextBudget.compressionTargetRatio
    }

    fun effectiveProtectLastN(preferencesStorage: com.example.chat.infra.storage.PreferencesStorage): Int {
        val userValue = preferencesStorage.contextCompressionProtectLastN
        return if (userValue in 1..100) userValue else snapshot.contextBudget.protectLastN
    }

    // ─────────────────────────────────────────────────────────────
    // 聚合 effective 方法：每次调用实时从 prefs 读取，
    // user-level 缺省（=0/0L/0f）时回退到 snapshot（=JSON 兜底）。
    //
    // 设计：避免在 AgentConfigLoader 内部缓存"effective snapshot"，
    // 每次读取都重新构造新 DTO，让上层无须关心缓存失效。
    // ─────────────────────────────────────────────────────────────

    /**
     * 聚合 effective ReAct 配置：完成置信度 / stalled / minSteps 三项。
     * user-level 字段未设置时回退 snapshot（JSON 兜底）。
     */
    fun effectiveReactConfig(prefs: com.example.chat.infra.storage.PreferencesStorage): ReactConfig {
        val snap = snapshot.react
        return ReactConfig(
            maxSteps = snap.maxSteps,
            minSteps = if (prefs.reactMinSteps > 0) prefs.reactMinSteps else snap.minSteps,
            stalledStepLimit = if (prefs.reactStalledStepLimit > 0) prefs.reactStalledStepLimit else snap.stalledStepLimit,
            finishConfidenceThreshold = if (prefs.reactFinishConfidenceThreshold > 0f) prefs.reactFinishConfidenceThreshold else snap.finishConfidenceThreshold
        )
    }

    /**
     * 聚合 effective 工具配置：默认/长超时 + 设备写操作延迟。
     * user-level 字段未设置（=0L）时回退 snapshot。
     */
    fun effectiveToolConfig(prefs: com.example.chat.infra.storage.PreferencesStorage): ToolConfig {
        val snap = snapshot.tool
        return ToolConfig(
            defaultTimeoutMs = if (prefs.toolDefaultTimeoutMs > 0L) prefs.toolDefaultTimeoutMs else snap.defaultTimeoutMs,
            longTimeoutMs = if (prefs.toolLongTimeoutMs > 0L) prefs.toolLongTimeoutMs else snap.longTimeoutMs,
            deviceActionDelayMs = if (prefs.toolDeviceActionDelayMs > 0L) prefs.toolDeviceActionDelayMs else snap.deviceActionDelayMs
        )
    }

    /**
     * 聚合 effective askUser 超时（毫秒）。
     *
     * 优先级：PreferencesStorage.askUserTimeoutSeconds（用户在设置页面配置）>
     *         HumanAssistConfig.timeoutMs（agent_config.json 兜底）>
     *         硬编码 120_000L
     */
    fun effectiveAskUserTimeoutMs(prefs: com.example.chat.infra.storage.PreferencesStorage): Long {
        val userSeconds = prefs.askUserTimeoutSeconds
        // askUserTimeoutSeconds 默认 0（未设置），用户主动修改后优先使用用户值
        return if (userSeconds > 0) userSeconds * 1000L else snapshot.humanAssist.timeoutMs
    }

    /**
     * 聚合 effective 反思配置：maxTracePerKey / maxSkillBodyChars。
     */
    fun effectiveReflectorConfig(prefs: com.example.chat.infra.storage.PreferencesStorage): ReflectorConfig {
        val snap = snapshot.reflector
        return ReflectorConfig(
            maxTracePerKey = if (prefs.reflectorMaxTracePerKey > 0) prefs.reflectorMaxTracePerKey else snap.maxTracePerKey,
            maxSkillBodyChars = if (prefs.reflectorMaxSkillBodyChars > 0) prefs.reflectorMaxSkillBodyChars else snap.maxSkillBodyChars
        )
    }

    /**
     * 聚合 effective observation 配置：headRatio 由 user-level 控制，
     * defaultMaxChars / heavyMaxChars 走原有的 effective 方法（保留细粒度方法）。
     */
    fun effectiveObservationConfig(prefs: com.example.chat.infra.storage.PreferencesStorage): ObservationConfig {
        val snap = snapshot.contextBudget.observation
        return ObservationConfig(
            defaultMaxChars = effectiveObservationDefaultMaxChars(prefs),
            heavyMaxChars = effectiveObservationHeavyMaxChars(prefs),
            headRatio = if (prefs.observationHeadRatio > 0f) prefs.observationHeadRatio.toDouble() else snap.headRatio
        )
    }

    /**
     * 聚合 effective contextBudget 配置：除 observation 外，其余字段无 user-level 入口，
     * 仍走 snapshot。observation 走 [effectiveObservationConfig]。
     */
    fun effectiveContextBudgetConfig(prefs: com.example.chat.infra.storage.PreferencesStorage): ContextBudgetConfig {
        val snap = snapshot.contextBudget
        return ContextBudgetConfig(
            contextTokenBudget = snap.contextTokenBudget,
            compressionEnabled = effectiveCompressionEnabled(prefs),
            compressionThresholdRatio = effectiveCompressionThresholdRatio(prefs),
            compressionTargetRatio = effectiveCompressionTargetRatio(prefs),
            protectLastN = effectiveProtectLastN(prefs),
            protectFirstN = snap.protectFirstN,
            outputReserveTokens = snap.outputReserveTokens,
            systemPromptReserveTokens = snap.systemPromptReserveTokens,
            observation = effectiveObservationConfig(prefs)
        )
    }

    /**
     * 聚合 effective 并行工具执行配置。
     * user-level 未设置时回退 snapshot（JSON 兜底）。
     */
    fun effectiveParallelConfig(prefs: com.example.chat.infra.storage.PreferencesStorage): ParallelConfig {
        val snap = snapshot.parallel
        return ParallelConfig(
            enabled = prefs.parallelEnabled,
            maxConcurrency = if (prefs.parallelMaxConcurrency > 0) prefs.parallelMaxConcurrency else snap.maxConcurrency,
            writeConflictDetection = snap.writeConflictDetection
        )
    }

    /**
     * 聚合 effective 子代理委派配置。
     * user-level 未设置时回退 snapshot（JSON 兜底）。
     */
    fun effectiveDelegationConfig(prefs: com.example.chat.infra.storage.PreferencesStorage): DelegationConfig {
        val snap = snapshot.delegation
        return DelegationConfig(
            maxDepth = if (prefs.delegateMaxDepth >= 0) prefs.delegateMaxDepth else snap.maxDepth,
            defaultTimeoutMs = if (prefs.delegateTimeoutMs > 0L) prefs.delegateTimeoutMs else snap.defaultTimeoutMs,
            maxChildren = snap.maxChildren,
            blockedTools = snap.blockedTools,
            defaultMaxRetries = snap.defaultMaxRetries,
            defaultFailureStrategy = snap.defaultFailureStrategy
        )
    }

    // ─── DTO ───

    data class Snapshot(
        val react: ReactConfig = Defaults.react,
        val tool: ToolConfig = Defaults.tool,
        val reflector: ReflectorConfig = Defaults.reflector,
        val contextBudget: ContextBudgetConfig = Defaults.contextBudget,
        val fileRead: FileReadConfigDto = Defaults.fileRead,
        val parallel: ParallelConfig = Defaults.parallel,
        val delegation: DelegationConfig = Defaults.delegation,
        val tools: ToolsConfig = Defaults.tools,
        val termuxSsh: TermuxSshConfig = Defaults.termuxSsh,
        val humanAssist: HumanAssistConfig = Defaults.humanAssist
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
        /**
         * 旧版硬编码 token 预算（与 ContextWindowGuard 对齐）。
         * 仅作为未升级到比例阈值前的兜底。新版逻辑见 [compressionThresholdRatio]。
         */
        val contextTokenBudget: Int = 3000,
        /** 是否启用上下文压缩 */
        val compressionEnabled: Boolean = true,
        /**
         * 压缩阈值：占模型可用上下文窗口（窗口 - 输出预留 - 系统预留）的比例。
         * 例如 0.5 表示 prompt token 达到可用窗口的 50% 时触发压缩。
         */
        val compressionThresholdRatio: Double = 0.50,
        /**
         * 压缩目标：占阈值的比例。
         * 例如 0.2 表示压缩后 prompt 降到阈值的 20% 以内。
         */
        val compressionTargetRatio: Double = 0.20,
        /** 最小保留最近消息条数（保护尾部完整性） */
        val protectLastN: Int = 20,
        /** 始终保留前 N 条（system + 首次交互） */
        val protectFirstN: Int = 3,
        /** 输出 token 预留（防止压完后无法输出） */
        val outputReserveTokens: Int = 8_000,
        /** 系统提示 token 预留 */
        val systemPromptReserveTokens: Int = 2_000,
        /** 单轮工具 observation 长度上限（chars），按工具类型分档 */
        val observation: ObservationConfig = ObservationConfig()
    )

    data class SummaryModelConfig(
        val provider: String,
        val modelId: String,
        val apiKey: String? = null,
        val baseUrl: String? = null
    )

    data class ObservationConfig(
        val defaultMaxChars: Int = 6000,
        val heavyMaxChars: Int = 2000,
        val headRatio: Double = 0.66
    )

    /**
     * readFile 工具配置。
     *
     * - [contentTruncateChars]：全文解析后硬截断阈值（防止超大文件一次吃光上下文）
     * - [maxLinesPerChunk]：分块读取时单块行数上限
     * - [maxChunkChars]：分块读取时单块字符上限
     */
    data class FileReadConfigDto(
        val contentTruncateChars: Int = 500_000,
        val maxLinesPerChunk: Int = 500,
        val maxChunkChars: Int = 200_000
    )

    /**
     * 单轮 tool_call 并行执行配置。
     *
     * - [enabled]：是否启用并行执行（默认 false，降低行为变更风险）
     * - [maxConcurrency]：同轮最大并发数（默认 4）
     * - [writeConflictDetection]：是否检测写工具资源冲突（默认 true）
     */
    data class ParallelConfig(
        val enabled: Boolean = false,
        val maxConcurrency: Int = 4,
        val writeConflictDetection: Boolean = true
    )

    /**
     * 子代理（delegate_tasks）委派配置。
     *
     * - [maxDepth]：最大委派深度（默认 1，与 hermes-agent 对齐）
     * - [defaultTimeoutMs]：单个子代理整体超时（默认 600 秒）
     * - [maxChildren]：同层最大并发子代理数（默认 4，DelegateTasksScheduler 中 Semaphore 限流生效）
     * - [blockedTools]：子代理中禁止使用的工具名集合（默认包含 delegate_tasks）
     * - [defaultMaxRetries]：单任务默认最大重试次数（0 = 不重试）
     * - [defaultFailureStrategy]：默认失败策略（PROPAGATE=上游失败→下游跳过 / ISOLATE=上游失败不影响下游）
     */
    data class DelegationConfig(
        val maxDepth: Int = 1,
        val defaultTimeoutMs: Long = 600_000L,
        val maxChildren: Int = 4,
        val blockedTools: List<String> = listOf("delegate_tasks"),
        val defaultMaxRetries: Int = 0,
        val defaultFailureStrategy: String = "PROPAGATE"
    )

    /**
     * 工具输出处理配置。
     *
     * - [turnBudgetRatio]：单轮所有 tool message 字符预算占 contextWindow 字符数的比例（默认 0.20，
     *   与 ContextCompressor 的 compressionTargetRatio 对齐）
     * - [readFilePinMaxChars]：readFile 工具的防环 pin（永不二次富化/截断）。默认 Int.MAX_VALUE
     * - [outputLimits]：per-tool 字符上限覆盖 map（key = toolName, value = 字符上限）
     *   优先级：outputLimits[toolName] > contextBudget.observation.heavyMaxChars
     *           > contextBudget.observation.defaultMaxChars
     */
    data class ToolsConfig(
        val turnBudgetRatio: Double = 0.20,
        val readFilePinMaxChars: Int = Int.MAX_VALUE,
        val outputLimits: Map<String, Int> = emptyMap()
    )

    /**
     * 工具输出字符上限解析（per-tool）。
     *
     * 解析顺序：
     *  1. toolName == "readFile" → [ToolsConfig.readFilePinMaxChars]（防 read→persist→read 死循环）
     *  2. toolName in [outputLimits] → 对应值
     *  3. toolName 是 heavy 工具白名单 → heavyMaxChars
     *  4. 其余 → defaultMaxChars
     *
     * 重型工具白名单与 [com.example.chat.core.agent.react.ObservationSanitizer] 同步。
     */
    fun effectiveToolOutputLimit(toolName: String): Int {
        val toolsCfg = snapshot.tools
        if (toolName == "readFile") return toolsCfg.readFilePinMaxChars
        toolsCfg.outputLimits[toolName]?.let { return it }
        val obsCfg = snapshot.contextBudget.observation
        val heavy = setOf("getUITree", "getScreenContent", "adb_shell", "screenshot_analyze")
        return if (toolName in heavy) obsCfg.heavyMaxChars else obsCfg.defaultMaxChars
    }

    /**
     * 单轮 tool message 字符预算（按当前模型 contextWindow 动态计算）。
     *
     * 参考 Hermes enforce_turn_budget（DEFAULT_TURN_BUDGET_CHARS = 200_000），
     * 改为按 contextWindow * turnBudgetRatio 计算，随窗口自适应。
     *
     * @param contextWindow 当前模型的最大上下文窗口（tokens）
     * @return 单轮 tool message 字符预算
     */
    fun effectiveTurnBudgetChars(contextWindow: Int): Int {
        val ratio = snapshot.tools.turnBudgetRatio.coerceIn(0.01, 1.0)
        // 粗略按 1 token = 4 chars 估算；本值只作兜底，不必精确
        return ((contextWindow * 4) * ratio).toInt()
    }

    /** SSH 后端是否启用(user-level 偏好覆盖 config 默认) */
    fun effectiveTermuxSshEnabled(prefs: com.example.chat.infra.storage.PreferencesStorage): Boolean =
        prefs.termuxSshEnabled

    // ─── DTO ───

    data class TermuxSshConfig(
        val enabled: Boolean = false,
        val host: String = "127.0.0.1",
        val port: Int = 8022,
        val user: String = "root",
        val keyFile: String = ".ssh/id_ed25519",
        val password: String = "",
    )

    /**
     * 人工协助（ask_user）配置。
     *
     * - [timeoutMs]：等待用户回复的超时时间（毫秒），与 tool.longTimeoutMs 解耦。
     *   超时后 ask_user 返回 null，Agent 收到"等待用户回复超时"。
     */
    data class HumanAssistConfig(
        val timeoutMs: Long = 120_000L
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
        val fileRead = FileReadConfigDto()
        val parallel = ParallelConfig()
        val delegation = DelegationConfig()
        val tools = ToolsConfig()
        val termuxSsh = TermuxSshConfig()
        val humanAssist = HumanAssistConfig()
        val snapshot = Snapshot(react, tool, reflector, contextBudget, fileRead, parallel, delegation, tools, termuxSsh, humanAssist)
    }
}
