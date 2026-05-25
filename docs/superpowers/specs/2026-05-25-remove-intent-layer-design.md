# 删除意图识别层 — 统一 Agent 路径 + Skill 驱动

**日期**: 2026-05-25
**状态**: 设计审核中
**分支**: task/remove-intent-layer

---

## 1. 背景与动机

### 1.1 当前问题

意图识别层（`core/intent/`）存在以下问题：

1. **空壳意图类型**：`VOICE_INPUT`、`SYSTEM_COMMAND`、`ROLE_SWITCH`、`MODEL_SWITCH` 在 `IntentType` 中声明，但对应的 Strategy 实现是空壳或极简占位符，实际功能从未启用。

2. **双重 LLM 调用浪费**：开启 LLM 意图识别时，先用一次 LLM 做意图分类，再用一次 LLM 做实际响应。第一次调用完全可以省掉。

3. **与 Agent 系统职能重叠**：`OrchestratorAgent` 已有完整的 Skill 系统（`AgentSkillLoader`、`SkillRegistry`），自带 `triggerKeywords` 和能力域路由，天然替代意图分类。

4. **FastPath/ReAct 分叉增加复杂度**：`ReActChatCoordinator` 先做意图分类再决定走哪条路，但 Agent 本身就能判断是否需要工具调用。

### 1.2 目标

- 删除意图识别层，消除冗余 LLM 调用
- 统一所有消息处理为 Agent 路径
- 图片生成等能力改为 Skill 声明
- 保留情感分析 + 知识图谱逻辑（迁移到预处理器）
- 清理关联的 UI 设置和数据存储

---

## 2. 架构总览

### 2.1 Before（当前）

```
用户消息 → 意图识别（LLM/正则）→ FastPath/ReAct 分叉
              ├─ FastPath → Strategy（Chat/Image/RoleSwitch/...）→ LLM
              └─ ReAct → OrchestratorAgent → SubAgent → 工具
```

### 2.2 After（目标）

```
用户消息 → MessagePreprocessor（情感/KG，无LLM调用）
              → OrchestratorAgent.run()
                  ↓ Think
                  ├─ finish（纯聊天/简单问答，1步完成）
                  ├─ spawn image_generate_agent（图片生成）
                  ├─ spawn device_control_*_agent（设备操控）
                  ├─ spawn xxx_agent（任意 Skill）
                  └─ ask_user（需要用户确认时）
```

### 2.3 性能对比

| 场景 | 现有架构 | 新架构 |
|---|---|---|
| 纯聊天 | 1次意图LLM + 1次回复LLM = 2次 | 1次Agent LLM（Think+finish在同一输出）= 1次 |
| 图片生成 | 1次意图LLM + 1次增强LLM + 1次图片API = 3次 | 1次Agent LLM + spawn子代理（增强+生成）= 相当 |
| 工具调用 | 1次意图LLM + Agent多步 | Agent多步（省1次意图调用） |

---

## 3. 删除清单

### 3.1 完全删除的文件

| 文件路径 | 说明 |
|---|---|
| `core/intent/IntentType.kt` | 意图枚举 + UserInput + IntentResult 数据模型 |
| `core/intent/IntentRecognizer.kt` | 正则意图识别器 |
| `core/intent/IntentLLMRecognizer.kt` | LLM 意图识别器 |
| `core/chat/IntentProcessor.kt` | 意图处理接口 + IntentProcessContext |
| `core/chat/IntentProcessorFactory.kt` | 意图处理器工厂 |
| `core/chat/NonChatIntentProcessor.kt` | 非聊天意图处理器（空壳） |
| `core/response/strategy/ResponseStrategy.kt` | 策略接口 |
| `core/response/strategy/ResponseStrategyFactory.kt` | 策略工厂 |
| `core/response/strategy/ChatStrategy.kt` | 聊天策略（Agent finish 替代） |
| `core/response/strategy/ImageGenerateStrategy.kt` | 图片策略（Skill 替代） |
| `core/response/strategy/VoiceInputStrategy.kt` | 空壳 |
| `core/response/strategy/SystemCommandStrategy.kt` | 空壳 |
| `core/response/strategy/RoleSwitchStrategy.kt` | 空壳 |
| `core/response/strategy/ModelSwitchStrategy.kt` | 空壳 |
| `assets/prompts/intent_recognition.json` | 意图识别提示模板 |

### 3.2 删除的协调器

| 文件路径 | 说明 |
|---|---|
| `core/chat/DefaultChatCoordinator.kt` | 旧协调器（FastPath专用），由简化后的 ChatCoordinator 替代 |

---

## 4. 新增与迁移

### 4.1 新增：MessagePreprocessor

**文件**: `core/chat/MessagePreprocessor.kt`

**职责**: 在 Agent 执行前完成本地预处理（无 LLM 调用），保留 ChatIntentProcessor 中的情感分析和知识图谱逻辑。

```kotlin
@Singleton
class MessagePreprocessor @Inject constructor(
    private val emotionAnalyzer: EmotionAnalyzer,
    private val botEmotionManager: BotEmotionManager,
    private val behaviorStateMachine: BehaviorStateMachine,
    private val contextManager: ContextManager,
    private val roleManager: RoleManager
) {
    data class PreprocessResult(
        val userEmotion: UserEmotionState?,
        val botEmotion: BotEmotionState?,
        val emotionHistory: UserEmotionHistory?,
        val botEmotionHistory: BotEmotionHistory?,
        val behaviorParams: BehaviorParams?,
        val kgEnhancedContext: String?,
        val crisisDetected: Boolean = false
    )

    /**
     * 预处理用户消息
     * - 情感分析（本地规则，无LLM）
     * - Bot情绪时间衰减 + 用户情感影响
     * - 行为参数计算（连续参数模式）
     * - 知识图谱存储 + 上下文检索
     */
    suspend fun preprocess(
        sessionId: String,
        userMessage: Message,
        recentMessages: List<Message>
    ): PreprocessResult

    /** Agent 完成后存储 Bot 回复到知识图谱 */
    suspend fun postprocess(sessionId: String, botMessage: Message)
}
```

**迁移来源**: `ChatIntentProcessor.preprocess()` 的全部逻辑，去掉 IntentResult 依赖。

### 4.2 新增：image_generate_agent.md Skill

**文件**: `assets/skills/image_generate_agent.md`

```yaml
---
id: image_generate_agent
name: 图片生成
domain: local
priority: 8
appendable: false
capabilitySummary: 根据用户描述生成图片，支持人物参考图和风格控制，同时生成配套文字回复
triggerKeywords: [生成图片, 画图, 画一张, 看看你, 想看, 给我看, 你长什么样, 自拍, 穿搭, 帮我画]
toolNames: [generateImage, enhanceImagePrompt]
---

# 图片生成 Agent

## 能力
你是一个图片生成专家。根据用户请求生成图片并配套文字回复。

## 执行流程
1. 分析用户意图，判断是否需要人物参考图
2. 调用 enhanceImagePrompt 增强提示词
3. 调用 generateImage 生成图片
4. 输出图片URL和配套文字

## 注意事项
- 用户说"看看你"、"你长什么样"等属于需要人物参考图的场景
- 提示词增强时保留用户原始意图，增加画面细节
- 文字回复应与图片内容呼应，保持角色人格一致
```

### 4.3 新增图片生成工具注册

将 `ImageResponseGenerator` 和 `ImagePromptEnhancer` 的核心逻辑包装为两个 `@Tool` + `@ToolMethod` 工具：

**文件**: `infra/cli/tools/ImageGenerateTool.kt`（新建）

```kotlin
@Tool(name = "ImageGenerateTool", category = "图片生成")
class ImageGenerateTool(private val context: Context) {

    @ToolMethod(
        name = "enhanceImagePrompt",
        title = "增强提示词",
        description = "将用户的图片描述增强为详细的图片生成提示词"
    )
    suspend fun enhanceImagePrompt(
        @ToolParam("userPrompt", description = "用户原始描述") userPrompt: String,
        @ToolParam("needCharacterRef", description = "是否需要人物参考图", defaultValue = "false") needCharacterRef: String
    ): String

    @ToolMethod(
        name = "generateImage",
        title = "生成图片",
        description = "根据增强后的提示词生成图片"
    )
    suspend fun generateImage(
        @ToolParam("prompt", description = "增强后的图片提示词") prompt: String,
        @ToolParam("referenceImagePath", description = "参考图路径（可选）", defaultValue = "") referenceImagePath: String
    ): String  // 返回图片URL或本地路径
}
```

### 4.4 简化：ChatCoordinator

**文件**: 修改 `core/chat/ReActChatCoordinator.kt`（重命名为 ChatCoordinator 或保留文件名简化内部逻辑）

**关键变更**:
- 删除 `shouldUseFastPath()` 方法和 `FAST_PATH_INTENTS` 常量
- 删除 `generateViaFastPath()` 方法
- 删除 `recognizeIntent()` 方法
- 删除对 `IntentRecognizer`、`IntentLLMRecognizer`、`IntentProcessorFactory` 的依赖注入
- 删除对 `ResponseGenerator` 的依赖（不再走策略模式）
- `processUserMessage()` 简化为单一路径：预处理 → Agent
- `processBotResponse()` 保留，但去掉 IntentProcessor 相关调用，改用 MessagePreprocessor.postprocess()

```kotlin
// processUserMessage 简化后的核心流程
suspend fun processUserMessage(...): Response {
    // 1. 构建消息 + 存入记忆（保持不变）
    val userMessage = buildAndStoreUserMessage(text, sessionId, imageDataList, ...)

    // 2. 预处理（替代 IntentProcessor.preprocess）
    val recentMessages = slidingWindowMemory.getRecentMessages(sessionId, 6)
    val preprocessResult = preprocessor.preprocess(sessionId, userMessage, recentMessages)

    // 3. 统一走 Agent（删除 FastPath/ReAct 分叉）
    val agentInput = buildAgentInput(text, sessionId, preprocessResult, imageDataList)
    val agentOutput = orchestratorAgent.run(agentInput, buildAgentCallback(...))

    // 4. 转换为 Response
    return convertAgentOutputToResponse(agentOutput)
}
```

### 4.5 修改：OrchestratorPromptBuilder

在 `buildSystemPrompt()` 中注入预处理结果：

```
## 用户情感状态
当前情感: {userEmotion.primaryEmotion}（强度: {userEmotion.intensity}）
Bot情绪: {botEmotion.currentEmotion}
行为模式: {behaviorParams.behaviorDescription}
{crisisWarning 如果检测到危机}

## 对话上下文增强（知识图谱）
{kgEnhancedContext}
```

这些信息通过 `AgentInput.conversationContext` 传递，`OrchestratorPromptBuilder` 在构建用户提示时将其注入。

---

## 5. UI 设置层变更

### 5.1 SettingsActivity.kt

**删除的控件和逻辑**:
- `btnConfigIntentLLM`（意图识别模型配置按钮）
- `btnIntentLLM`（意图识别开关按钮）
- `textIntentProvider`（意图模型信息显示）
- `textIntentLLMStatus`（意图识别状态文本）
- 相关点击监听器和状态更新逻辑

### 5.2 ModelConfigHelper.kt

**删除的方法**:
- `showIntentLLMConfigDialog()`
- `showIntentModelConfigDialog()`
- `loadIntentRecognitionSettings()`

---

## 6. 数据存储层变更

### 6.1 SecureStorage.kt

**删除**:
- `storeIntentModelConfig(provider, apiKey, baseUrl, modelId)`
- `getIntentModelConfig(): IntentModelConfigStorage?`
- `IntentModelConfigStorage` 数据类
- `KEY_INTENT_PREFIX` 及相关 key 常量

### 6.2 PreferencesStorage.kt

**删除**:
- `intentRecognitionEnabled: Boolean` 属性
- `intentRecognitionProvider: String` 属性
- `KEY_INTENT_ENABLED` 常量
- `KEY_INTENT_PROVIDER` 常量

**注意**: 已存储的配置数据不需要主动清理，删除代码后自然成为孤儿数据，不影响功能。

---

## 7. 日志系统适配

### 7.1 RoundType 枚举扩展

在 `annotations/LogRound.kt` 中新增：

```kotlin
enum class RoundType {
    INITIAL_CALL,       // 保留
    TOOL_EXECUTION,     // 保留
    TOOL_RESULT,        // 保留
    IMAGE_GENERATION,   // 保留
    TEXT_RESPONSE,      // 保留
    FINAL_RESPONSE,     // 保留
    AGENT_THINK,        // 新增：Agent Think 阶段
    AGENT_FINISH        // 新增：Agent Finish
}
```

### 7.2 ChatLogger 适配

- `intentType` 参数改为 `skillId: String? = null`（可选）
- 新增 `agentStepIndex: Int? = null` 参数
- 保持向后兼容：旧日志中的 intentType 字段数据不受影响

### 7.3 KSP LogRoundProcessor

无需修改。新增的 RoundType 值自动被处理器识别和生成包装代码。

---

## 8. ChatIntentProcessor 逻辑迁移映射

| ChatIntentProcessor 方法 | 迁移目标 | 说明 |
|---|---|---|
| `preprocess()` 情感分析部分 | `MessagePreprocessor.preprocess()` | 完整保留 EmotionAnalyzer 调用 |
| `preprocess()` Bot情绪更新 | `MessagePreprocessor.preprocess()` | 完整保留 BotEmotionManager 调用 |
| `preprocess()` 行为参数计算 | `MessagePreprocessor.preprocess()` | 完整保留 BehaviorStateMachine 调用 |
| `preprocess()` 知识图谱存储 | `MessagePreprocessor.preprocess()` | 保留 contextManager.rememberWithKG() |
| `preprocess()` 知识图谱检索 | `MessagePreprocessor.preprocess()` | 保留 contextManager.getEnhancedContext() |
| `preprocess()` 危机检测 | `MessagePreprocessor.preprocess()` | 保留关键词匹配 |
| `getEmotionData()` | `PreprocessResult` 字段 | 数据通过结构体传递 |
| `getBehaviorParams()` | `PreprocessResult.behaviorParams` | 直接包含在结果中 |
| `storeBotResponseToKnowledgeGraph()` | `MessagePreprocessor.postprocess()` | 在 Agent finish 后调用 |
| `shouldStoreToKnowledgeGraph()` | 始终 true | 简化判断，统一存储 |

---

## 9. 风险与缓解

### 9.1 纯聊天响应质量

**风险**: Agent 的 system prompt 面向"任务编排"，纯聊天时回复风格可能偏生硬。

**缓解**: 在 `orchestrator_agent.md` 中明确指导：当判断为纯聊天时，finish 的 answer 应保持角色人格，用自然口语回复，不要使用任务汇报语气。同时在 OrchestratorPromptBuilder 中注入完整的角色人格提示。

### 9.2 图片生成延迟

**风险**: 从 FastPath 直接调用变为 Agent → spawn SubAgent → 工具调用，多了一层。

**缓解**: OrchestratorAgent 在 Think 阶段识别图片请求后直接 spawn，子代理内部流程与原 ImageGenerateStrategy 等价。额外开销仅为 1 次 Agent Think（~200ms），可接受。

### 9.3 知识图谱/情感分析一致性

**风险**: 迁移过程中逻辑遗漏。

**缓解**: MessagePreprocessor 的代码直接从 ChatIntentProcessor.preprocess() 搬迁，不做逻辑修改，只去掉 IntentResult 依赖。迁移完成后通过对比测试验证。

---

## 10. 影响范围汇总

| 层级 | 文件操作 | 数量 |
|---|---|---|
| Intent 层 | 删除 | 3 文件 |
| Chat 协调层 | 删除 4 + 修改 2 | 6 文件 |
| Response 策略层 | 删除 8 + 保留 ImageResponseGenerator/ImagePromptEnhancer | 8 文件删除 |
| Agent 层 | 修改 OrchestratorPromptBuilder | 1 文件 |
| Skill 文件 | 新增 image_generate_agent.md | 1 文件 |
| 新建预处理器 | 新增 MessagePreprocessor.kt | 1 文件 |
| 新建工具 | 新增 ImageGenerateTool.kt | 1 文件 |
| UI Settings | 修改 SettingsActivity + ModelConfigHelper | 2 文件 |
| Storage | 修改 SecureStorage + PreferencesStorage | 2 文件 |
| 日志注解 | 修改 LogRound.kt | 1 文件 |
| 日志系统 | 修改 ChatLogger.kt | 1 文件 |
| **合计** | | ~27 文件 |
