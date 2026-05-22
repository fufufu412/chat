# Skill Agent 池化路由系统设计文档

> 日期：2026-05-22
> 状态：待审阅（v2，修正延迟/线程安全/死代码/生命周期问题）

---

## 1. 概述

### 1.1 目标

实现一个任务路由型 Skill Agent 系统：用户发来任务时，系统在**现有意图识别阶段同步完成** skill 选择，加载对应的 skill md 指导内容并注入关联 tool，创建（或复用）一个专用 Agent 来处理任务。

### 1.2 核心特性

- **零额外 LLM 调用**：skill 路由合并进意图识别，不新增 LLM 调用
- **Skill MD 声明关联 tool**：每个 skill md 用 YAML front matter 声明所需的 tool
- **Agent 池化复用**：维护大小为 5 的 Agent 池，signature 为 key，LRU 淘汰，协程安全
- **Behavior Layer**：Skill 不仅注入 prompt，还能控制 Agent 行为参数
- **Soft Ranking**：tool 不做硬过滤，而是分层排序（推荐 + 其他可用）

### 1.3 与现有系统的关系

SkillAgent 是**配置容器**，不继承 `ToolExecutorAgent`，不参与 tool 执行。它影响 ReActAgent 的 system prompt 和 tool 排序，tool 执行仍走现有 `LocalToolAgent` / `McpToolAgent` 链路。

```
SkillRegistry（能力索引层）
    ↓ 提供 skill 摘要 + 反查
SkillAgentResolver（路由决策层，基于 IntentResult 规则匹配）
    ↓ 输出 RouteResult
SkillAgentPool（Agent 池化层，signature 为 key，LRU 淘汰，Mutex 保护）
    ↓ 提供/存储 SkillAgent
SkillAgentCoordinator（编排层，串联流程）
    ↓
SkillAgent 注入 ReActAgent → ReActAgent.run() → 现有执行链路
```

---

## 2. Skill MD 文件格式

### 2.1 格式规范

使用 YAML front matter + Markdown 正文，文件存放在 `assets/skills/` 目录。

```markdown
---
name: weather-assistant
description: 天气查询助手，能够获取用户位置并查询天气信息
tools: getLocation,getWeather,getNetworkInfoSummary
max_steps: 3
output_format: structured
temperature: 0.3
priority: 10
---

## 指导
你是一个天气查询助手。当用户询问天气时，先获取用户位置，再查询天气数据。

### 行为规范
- 优先使用 GPS 定位
- 无法定位时询问用户城市
- 返回结果包含温度、湿度、风力
```

### 2.2 Front Matter 字段

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `name` | String | 是 | 唯一标识，用于路由和 signature |
| `description` | String | 是 | 摘要，供路由匹配使用 |
| `tools` | String (逗号分隔) | 是 | 关联的 tool 方法名列表 |
| `max_steps` | Int | 否 | 覆盖 ReAct 默认最大推理步数 |
| `output_format` | String | 否 | 输出格式：free_text / structured / step_by_step |
| `temperature` | Float | 否 | 覆盖 LLM 温度参数 |
| `priority` | Int | 否 | 合并优先级，数值越大优先级越高，默认 0 |

### 2.3 解析约束

- `---` 开头到下一个 `---` 之间为 YAML front matter
- `---` 之后的全部内容为 guidance prompt
- YAML 解析使用轻量级按行解析（`substringBefore(":")` / `substringAfter(":")`）
- **限制：所有 front matter 值必须是单行**，不支持 YAML 多行语法（`|` 或 `>`）。description 如需详细说明，应在 guidance 正文中展开

---

## 3. 数据模型

### 3.1 SkillDefinition

```kotlin
data class SkillDefinition(
    val name: String,
    val description: String,
    val tools: List<String>,
    val guidance: String,
    val filePath: String,
    val behavior: SkillBehavior
)
```

### 3.2 SkillBehavior

```kotlin
data class SkillBehavior(
    val maxSteps: Int? = null,
    val outputFormat: OutputFormat? = null,
    val temperature: Float? = null,
    val priority: Int = 0  // 合并优先级，数值越大越优先
)

enum class OutputFormat {
    FREE_TEXT,
    STRUCTURED,
    STEP_BY_STEP
}
```

### 3.3 SkillAgent

```kotlin
class SkillAgent(
    val id: String,
    val skills: List<SkillDefinition>,
    val toolNames: Set<String>
) {
    // 能力签名：sorted(skillNames) 拼接
    val signature: String = skills.map { it.name }.sorted().joinToString("+")

    // 合并多个 skill 的 behavior，按 priority 排序后高优先级覆盖低优先级
    fun mergeBehavior(): SkillBehavior {
        val sorted = skills.sortedBy { it.behavior.priority }  // 升序，最后一个优先级最高
        return sorted.fold(SkillBehavior()) { acc, skill ->
            SkillBehavior(
                maxSteps = skill.behavior.maxSteps ?: acc.maxSteps,
                outputFormat = skill.behavior.outputFormat ?: acc.outputFormat,
                temperature = skill.behavior.temperature ?: acc.temperature,
                priority = maxOf(acc.priority, skill.behavior.priority)
            )
        }
    }

    // 合并所有 skill 的 guidance
    fun buildGuidancePrompt(): String {
        return skills
            .sortedByDescending { it.behavior.priority }
            .joinToString("\n\n") { "### ${it.name}\n${it.guidance}" }
    }

    // 生成摘要（给池匹配用）
    fun summary(): AgentSummary {
        return AgentSummary(
            agentId = id,
            signature = signature,
            name = skills.joinToString("+") { it.name },
            description = skills.joinToString("；") { it.description },
            toolNames = toolNames
        )
    }
}

data class AgentSummary(
    val agentId: String,
    val signature: String,
    val name: String,
    val description: String,
    val toolNames: Set<String>
)
```

---

## 4. SkillRegistry（能力索引层）

### 4.1 职责

- 扫描 `assets/skills/` 目录，加载所有 skill md 文件
- 维护 name → SkillDefinition 索引
- 维护 tool → skill 反查索引
- 提供关键词匹配能力，供路由层使用

### 4.2 接口

```kotlin
@Singleton
class SkillRegistry(private val context: Context) {

    // skill 索引
    private val skillMap = mutableMapOf<String, SkillDefinition>()

    // tool → skill 反查
    private val toolToSkills = mutableMapOf<String, MutableSet<String>>()

    // 加载状态
    @Volatile
    private var loaded = false

    // 在 IO 线程加载，启动时调用一次
    suspend fun loadAll() = withContext(Dispatchers.IO) {
        if (loaded) return@withContext
        context.assets.list("skills")
            ?.filter { it.endsWith(".md") }
            ?.forEach { fileName ->
                val content = context.assets.open("skills/$fileName")
                    .bufferedReader().use { it.readText() }
                val skill = SkillParser.parse(content, fileName)
                if (skill != null) register(skill)
            }
        loaded = true
    }

    private fun register(skill: SkillDefinition) {
        skillMap[skill.name] = skill
        skill.tools.forEach { tool ->
            toolToSkills.getOrPut(tool) { mutableSetOf() }.add(skill.name)
        }
    }

    fun get(name: String): SkillDefinition? = skillMap[name]

    // 根据 tool 名反查关联的 skill
    fun findSkillsByTool(toolName: String): Set<String> =
        toolToSkills[toolName] ?: emptySet()

    // 根据 tool 集合找到覆盖度最高的 skill 组合
    fun findBestSkillsByTools(toolNames: Set<String>): List<SkillDefinition> {
        if (toolNames.isEmpty()) return emptyList()
        // 找出所有关联到这些 tool 的 skill
        val candidateNames = toolNames.flatMap { findSkillsByTool(it) }.toSet()
        return candidateNames.mapNotNull { get(it) }
    }

    // 关键词匹配：从 reasoning 文本中匹配 skill
    fun findBestMatchByKeywords(keywords: String): List<SkillDefinition> {
        if (keywords.isBlank()) return emptyList()
        val lower = keywords.lowercase()
        return skillMap.values
            .filter { skill ->
                // 匹配 skill 的 name 或 description 中的关键词
                skill.name.lowercase() in lower ||
                skill.description.lowercase().split("，", "、", " ", ",")
                    .any { word -> word.length >= 2 && word in lower }
            }
    }

    fun allSummaries(): List<SkillSummary> =
        skillMap.values.map { SkillSummary(it.name, it.description, it.tools) }

    fun isLoaded(): Boolean = loaded
}

data class SkillSummary(
    val name: String,
    val description: String,
    val tools: List<String>
)
```

### 4.3 SkillParser

```kotlin
object SkillParser {

    private val FRONT_MATTER_REGEX =
        Regex("^---\\s*\\n(.*?)\\n---\\s*\\n(.*)", RegexOption.DOT_MATCHES_ALL)

    fun parse(content: String, filePath: String): SkillDefinition? {
        val match = FRONT_MATTER_REGEX.find(content) ?: return null
        val yamlBlock = match.groupValues[1]
        val guidance = match.groupValues[2].trim()

        val meta = parseYamlBlock(yamlBlock)

        val name = meta["name"] ?: return null
        val description = meta["description"] ?: ""
        val tools = meta["tools"]
            ?.split(",")
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?: emptyList()

        val behavior = SkillBehavior(
            maxSteps = meta["max_steps"]?.toIntOrNull(),
            outputFormat = meta["output_format"]?.let { parseOutputFormat(it) },
            temperature = meta["temperature"]?.toFloatOrNull(),
            priority = meta["priority"]?.toIntOrNull() ?: 0
        )

        return SkillDefinition(name, description, tools, guidance, filePath, behavior)
    }

    // 轻量 YAML 解析：只处理单行 key: value 格式
    // 使用 substringAfter(":") 取第一个冒号后全部内容，值中含冒号不影响
    // 不支持多行值（| 或 >），所有字段必须是单行
    private fun parseYamlBlock(yaml: String): Map<String, String> {
        return yaml.lines()
            .filter { it.contains(":") }
            .associate { line ->
                val key = line.substringBefore(":").trim()
                val value = line.substringAfter(":").trim()
                key to value
            }
    }

    private fun parseOutputFormat(value: String): OutputFormat? {
        return when (value.lowercase()) {
            "free_text" -> OutputFormat.FREE_TEXT
            "structured" -> OutputFormat.STRUCTURED
            "step_by_step" -> OutputFormat.STEP_BY_STEP
            else -> null
        }
    }
}
```

### 4.4 生命周期与单例保证

`SkillRegistry` 必须是单例（`@Singleton`），在 Hilt `AppModule` 中提供：

```kotlin
@Module
@InstallIn(SingletonComponent::class)
object SkillModule {
    @Provides
    @Singleton
    fun provideSkillRegistry(@ApplicationContext context: Context): SkillRegistry {
        return SkillRegistry(context)
    }
}
```

`loadAll()` 在 `Application.onCreate()` 中通过协程调用：

```kotlin
applicationScope.launch {
    skillRegistry.loadAll()
}
```

`@Volatile` + `loaded` 标记确保重复调用幂等，不需要额外加锁（assets 文件只读，加载过程没有并发写入）。

---

## 5. SkillAgentPool（池化管理层）

### 5.1 职责

- 以 signature 为 key 存取 SkillAgent
- 池满（5 个）时自动 LRU 淘汰
- 提供 tool overlap 能力匹配
- **协程安全**（Mutex 保护）

### 5.2 实现

```kotlin
class SkillAgentPool(private val maxSize: Int = 5) {

    private val mutex = Mutex()

    private val pool = object : LinkedHashMap<String, SkillAgent>(
        maxSize, 0.75f, true  // accessOrder=true → LRU
    ) {
        override fun removeEldestEntry(
            eldest: Map.Entry<String, SkillAgent>
        ): Boolean = size > maxSize
    }

    // 精确匹配：signature 完全一致
    suspend fun getBySignature(signature: String): SkillAgent? = mutex.withLock {
        pool[signature]
    }

    // 能力匹配：找 tool 覆盖度最高的 Agent
    suspend fun findByToolOverlap(requiredTools: Set<String>): SkillAgent? = mutex.withLock {
        if (requiredTools.isEmpty()) return@withLock null
        pool.values
            .map { agent ->
                val overlap = agent.toolNames.intersect(requiredTools).size
                val coverage = overlap.toFloat() / requiredTools.size
                agent to coverage
            }
            .filter { it.second >= 0.8f }  // 覆盖率 >= 80% 视为可复用
            .maxByOrNull { it.second }
            ?.first
    }

    suspend fun put(agent: SkillAgent) = mutex.withLock {
        pool[agent.signature] = agent
    }

    suspend fun allSummaries(): List<AgentSummary> = mutex.withLock {
        pool.values.map { it.summary() }
    }

    suspend fun size(): Int = mutex.withLock { pool.size }
}
```

### 5.3 为什么用 Mutex 而不是 @Synchronized

`SkillAgentPool` 的所有公开方法都是 `suspend` 函数，在协程上下文中被调用。`@Synchronized` 会阻塞线程，而 `Mutex` 只挂起协程，不阻塞底层线程，更适合协程环境。

### 5.4 数据结构选择

使用 `LinkedHashMap(accessOrder=true)`：
- get/put 均 O(1)
- access-order 模式下每次 get 自动移到尾部
- removeEldestEntry 自动淘汰头部（最久未访问）
- 标准库自带，零外部依赖

---

## 6. SkillAgentResolver（路由决策层）

### 6.1 设计变更说明

**原设计**：独立的 `SkillAgentRouter` 调 LLM 做路由决策，导致多一次 LLM 调用。

**现设计**：取消独立 LLM 调用，改为 `SkillAgentResolver`，基于已有的 `IntentResult` 做规则路由。**零额外 LLM 开销**。

### 6.2 延迟对比

```
原来的调用链：
  意图识别 LLM → ReAct Step 1 LLM → ReAct Step 2 LLM → ...
  （2-4 次 LLM 调用）

加 SkillAgentRouter 后（旧设计，已废弃）：
  意图识别 LLM → Skill 路由 LLM → ReAct Step 1 LLM → ...
  （3-5 次 LLM 调用，多了一次）

现设计：
  意图识别 LLM → SkillAgentResolver（规则匹配，毫秒级）→ ReAct Step 1 LLM → ...
  （2-4 次 LLM 调用，与原来相同）
```

### 6.3 路由结果

```kotlin
sealed class RouteResult {
    data class ReuseAgent(val agent: SkillAgent) : RouteResult()
    data class CreateAgent(val skills: List<SkillDefinition>) : RouteResult()
    object UseDefault : RouteResult()
}
```

### 6.4 实现

```kotlin
class SkillAgentResolver(
    private val registry: SkillRegistry,
    private val pool: SkillAgentPool
) {
    /**
     * 基于 IntentResult 做规则路由，不调用 LLM。
     *
     * 路由策略：
     * 1. TOOL_CALL 意图 → 从 reasoning 关键词匹配 skill → 尝试池中复用 → 创建新 Agent
     * 2. CHAT / 其他意图 → 尝试关键词匹配 → 无匹配则走默认流程
     */
    suspend fun resolve(intentResult: IntentResult): RouteResult {
        // 第一步：根据意图类型和 reasoning 找出候选 skill
        val candidateSkills = findCandidateSkills(intentResult)

        if (candidateSkills.isEmpty()) {
            return RouteResult.UseDefault
        }

        // 第二步：计算候选 skill 的 signature
        val candidateSignature = candidateSkills
            .map { it.name }.sorted().joinToString("+")

        // 第三步：精确匹配池中 Agent
        val exactMatch = pool.getBySignature(candidateSignature)
        if (exactMatch != null) {
            return RouteResult.ReuseAgent(exactMatch)
        }

        // 第四步：能力匹配（tool overlap >= 80%）
        val requiredTools = candidateSkills.flatMap { it.tools }.toSet()
        val overlapMatch = pool.findByToolOverlap(requiredTools)
        if (overlapMatch != null) {
            return RouteResult.ReuseAgent(overlapMatch)
        }

        // 第五步：创建新 Agent
        return RouteResult.CreateAgent(candidateSkills)
    }

    private fun findCandidateSkills(intentResult: IntentResult): List<SkillDefinition> {
        val reasoning = intentResult.rawEntities["reasoning"]?.toString() ?: ""

        return when (intentResult.intent) {
            IntentType.TOOL_CALL -> {
                // TOOL_CALL 意图：先从 reasoning 关键词匹配
                val byKeywords = registry.findBestMatchByKeywords(reasoning)
                if (byKeywords.isNotEmpty()) byKeywords
                else {
                    // 降级：从 entities 中提取 tool 名，反查关联 skill
                    val toolNames = intentResult.entities
                        .filter { it.type == "tool" }
                        .map { it.value }
                        .toSet()
                    registry.findBestSkillsByTools(toolNames)
                }
            }
            IntentType.CHAT -> {
                // CHAT 意图：也尝试关键词匹配（可能有需要 skill 的对话）
                registry.findBestMatchByKeywords(reasoning)
            }
            else -> emptyList()
        }
    }
}
```

### 6.5 集成位置

在 `ReActChatCoordinator.generateViaReAct()` 中，意图识别已完成后调用：

```kotlin
// 伪代码，展示集成点
private suspend fun generateViaReAct(
    intentResult: IntentResult,
    context: IntentProcessContext
): Response {
    // Skill 路由（规则匹配，毫秒级，不调 LLM）
    val skillAgent = skillCoordinator.resolve(intentResult)

    // 构建 AgentInput，注入 skillAgent
    val agentInput = AgentInput(
        userMessage = context.userMessage.content,
        // ... 现有字段
        activeSkillAgent = skillAgent
    )

    return reActAgent.run(agentInput, config, callback)
}
```

### 6.6 未来升级路径

当前基于关键词的规则匹配足以覆盖大部分场景。未来如果匹配精度不足，可以升级为：

1. **方案 A（推荐）**：将 skill 摘要合并进 `IntentLLMRecognizer.buildSystemPrompt()`，让意图识别的同一次 LLM 调用同时返回 `intent` + `skills` 字段，零额外开销
2. **方案 B**：引入 embedding 做语义匹配（本地轻量模型），仍然不需要额外 LLM 调用

这两个方案预留在设计中，但当前不实现。

---

## 7. SkillAgentCoordinator（编排层）

### 7.1 职责

串联 Resolver → Pool，不持有业务逻辑。

### 7.2 实现

```kotlin
class SkillAgentCoordinator(
    private val resolver: SkillAgentResolver,
    private val pool: SkillAgentPool
) {
    suspend fun resolve(intentResult: IntentResult): SkillAgent? {
        return when (val result = resolver.resolve(intentResult)) {
            is RouteResult.ReuseAgent -> result.agent
            is RouteResult.CreateAgent -> {
                // 创建前再尝试一次 pool 的 tool overlap 匹配
                val requiredTools = result.skills.flatMap { it.tools }.toSet()
                pool.findByToolOverlap(requiredTools)
                    ?: run {
                        val agent = SkillAgent(
                            id = UUID.randomUUID().toString(),
                            skills = result.skills,
                            toolNames = requiredTools
                        )
                        pool.put(agent)
                        agent
                    }
            }
            is RouteResult.UseDefault -> null
        }
    }
}
```

### 7.3 职责边界

| 组件 | 管什么 | 不管什么 |
|------|--------|---------|
| `SkillRegistry` | 加载、索引、反查 skill | 不管 Agent 创建和池管理 |
| `SkillAgentPool` | 存取、LRU 淘汰、能力匹配 | 不管路由决策 |
| `SkillAgentResolver` | 基于 IntentResult 规则路由 | 不管池管理，不调 LLM |
| `SkillAgentCoordinator` | 串联流程 | 不持有任何业务逻辑 |

---

## 8. 集成到 ReActAgent

### 8.1 AgentInput 扩展

```kotlin
data class AgentInput(
    val userMessage: String,
    val conversationHistory: List<Message>,
    val role: String,
    // ... 现有字段
    val activeSkillAgent: SkillAgent? = null  // 新增
)
```

### 8.2 Behavior 注入

ReActAgent.run() 内部根据 SkillAgent 的 behavior 覆盖运行参数：

```kotlin
val behavior = input.activeSkillAgent?.mergeBehavior()
val effectiveConfig = AgentConfig(
    maxSteps = behavior?.maxSteps ?: config.maxSteps,
    temperature = behavior?.temperature ?: config.temperature
)
```

### 8.3 Prompt 注入（Guidance）

ReActPromptBuilder 构建 system prompt 时追加 skill guidance：

```kotlin
fun buildSystemPrompt(input: AgentInput, agents: List<ToolExecutorAgent>): String {
    val base = buildBasePrompt(input, agents)
    val skillGuidance = input.activeSkillAgent?.buildGuidancePrompt() ?: ""
    return if (skillGuidance.isNotEmpty()) {
        "$base\n\n## 当前任务专用指导\n$skillGuidance"
    } else {
        base
    }
}
```

### 8.4 Tool Soft Ranking

不做硬过滤，分层排序——skill 声明的 tool 排前面作为"推荐"，其余 tool 仍可用：

```kotlin
fun buildToolsPrompt(
    agents: List<ToolExecutorAgent>,
    activeSkillAgent: SkillAgent?
): String {
    val allTools = agents.flatMap { it.getToolDefinitions() }

    if (activeSkillAgent == null) {
        return allTools.buildPrompt()
    }

    val primaryTools = activeSkillAgent.toolNames
    val primary = allTools.filter { it.name in primaryTools }
    val secondary = allTools.filter { it.name !in primaryTools }

    val sb = StringBuilder()
    sb.appendLine("## 推荐工具（优先使用）")
    primary.forEach { sb.appendLine("- ${it.name}: ${it.description}") }
    sb.appendLine()
    sb.appendLine("## 其他可用工具")
    secondary.forEach { sb.appendLine("- ${it.name}: ${it.description}") }
    return sb.toString()
}
```

### 8.5 Tool 执行路径不变

SkillAgent 不参与 tool 执行。ReActAgent 的 Delegate action 仍通过 `AgentRegistry.findAgentForTool(toolName)` 路由到 LocalToolAgent / McpToolAgent，现有执行链路无需改动。

---

## 9. 完整调用流程

```
用户消息到达
    ↓
recognizeIntent()（现有逻辑，不变）
    ↓
IntentResult
    ↓
shouldUseFastPath()
    ├── true → FastPath（不需要 skill）
    └── false ↓
SkillAgentCoordinator.resolve(intentResult)  ← 规则匹配，毫秒级
    ↓
SkillAgentResolver.resolve(intentResult)
    ├── 从 reasoning 关键词匹配 skill
    ├── 或从 entities 中提取 tool 名反查 skill
    └── 尝试池中精确匹配 → tool overlap 匹配 → 创建新 Agent
    ↓
┌───────────────────────────────────────────────────────────┐
│ ReuseAgent  → Pool.getBySignature()，触发 LRU 更新        │
│ CreateAgent → findByToolOverlap 兜底 → 新建 → Pool.put()  │
│ UseDefault  → 返回 null，走现有默认流程                     │
└───────────────────────────────────────────────────────────┘
    ↓
构建 AgentInput（注入 activeSkillAgent）
    ↓
ReActAgent.run()
    ├── system prompt = base + skill guidance（按 priority 排序）
    ├── tool 列表 = soft ranking（推荐 + 其他）
    ├── config = behavior 覆盖（maxSteps / temperature）
    └── 推理循环 → Delegate → AgentRegistry → 现有链路
    ↓
返回 AgentOutput
```

---

## 10. 文件结构

```
app/src/main/java/com/example/chat/core/agent/skill/
├── model/
│   ├── SkillDefinition.kt        # skill 数据模型
│   ├── SkillBehavior.kt          # behavior 配置（含 priority）
│   └── SkillAgent.kt             # Agent 实体（配置容器）
├── registry/
│   ├── SkillRegistry.kt          # 能力索引层（@Singleton, suspend loadAll）
│   └── SkillParser.kt            # YAML front matter 解析器
├── pool/
│   └── SkillAgentPool.kt         # LRU 池化管理（Mutex 保护）
├── resolver/
│   └── SkillAgentResolver.kt     # 规则路由（基于 IntentResult，不调 LLM）
└── SkillAgentCoordinator.kt      # 编排层入口

app/src/main/java/com/example/chat/di/
└── SkillModule.kt                 # Hilt DI 模块

app/src/main/assets/skills/
├── weather-assistant.md           # 示例 skill
├── news-reader.md                 # 示例 skill
└── app-manager.md                 # 示例 skill
```

---

## 11. 对现有代码的改动范围

| 文件 | 改动类型 | 说明 |
|------|----------|------|
| `AgentInput.kt` | 新增字段 | `activeSkillAgent: SkillAgent? = null` |
| `ReActPromptBuilder.kt` | 追加逻辑 | 注入 skill guidance + tool soft ranking |
| `ReActAgent.kt` | 追加逻辑 | behavior 覆盖 config |
| `ReActChatCoordinator.kt` | 追加调用 | 在 `generateViaReAct()` 中调用 `SkillAgentCoordinator.resolve()` |
| `core/agent/skill/` | 全部新增 | 新模块 |
| `di/SkillModule.kt` | 全部新增 | Hilt 注入配置 |
| `assets/skills/` | 全部新增 | skill md 文件 |

**核心原则**：现有的 AgentRegistry → LocalToolAgent → LocalToolCenter → ToolInvoker 链路完全不改动。

---

## 12. v2 修正记录

| 问题 | 原设计 | 修正后 |
|------|--------|--------|
| LLM 调用延迟叠加 | 独立 SkillAgentRouter 调 LLM | SkillAgentResolver 基于 IntentResult 规则匹配，零额外 LLM 调用 |
| Pool 线程不安全 | 裸 LinkedHashMap | Mutex 保护所有公开方法 |
| findByToolOverlap 死代码 | 定义了但没人调用 | 在 Coordinator 的 CreateAgent 分支中作为兜底使用 |
| loadAll() 无时机保证 | 普通函数 | suspend + Dispatchers.IO，Application.onCreate 中 launch |
| SkillRegistry 非单例 | 普通类 | @Singleton + Hilt @Provides |
| YAML 多行值风险 | 未说明 | 明确文档：所有 front matter 值必须单行 |
| mergeBehavior 排序无保证 | 依赖 LLM 输出的 list 顺序 | 改为显式 priority 字段，按优先级排序后合并 |
