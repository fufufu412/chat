# 删除意图识别层 — 统一 Agent 路径 + Skill 驱动 实现计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 删除冗余的意图识别层，统一所有消息处理为 OrchestratorAgent 路径，图片生成等能力改为 Skill 驱动。

**Architecture:** 移除 `core/intent/` 三个文件和 `core/response/strategy/` 八个策略文件，新建 `MessagePreprocessor` 承接情感/KG 预处理逻辑，新建 `ImageGenerateTool` 和 `image_generate_agent.md` Skill 承接图片生成能力。简化 `ReActChatCoordinator` 为统一 Agent 路径，清理 UI 设置和数据存储中的意图配置。

**Tech Stack:** Kotlin, Dagger Hilt, KSP, Android Room, Coroutines

**Spec:** `docs/superpowers/specs/2026-05-25-remove-intent-layer-design.md`

---

## 前置准备：Git 分支管理

> 按照 CLAUDE.md 规范，禁止在 main/master 上直接修改。当前分支 `task/agent-protocol-versioning-1748192000` 有未提交修改，必须先提交再创建新任务分支。

- [ ] **Step 0.1: 提交当前分支的未提交修改**

```bash
cd D:/APP/chat
git add .
git commit -m "chore: save current work before switching branch"
```

- [ ] **Step 0.2: 在当前分支上创建新任务分支**

```bash
git checkout -b task/remove-intent-layer-$(date +%s)
```

验证：`git branch --show-current` 输出 `task/remove-intent-layer-XXXXXXXX`

---

## Task 1: 新建 MessagePreprocessor — 承接情感/KG 预处理

**Files:**
- Create: `app/src/main/java/com/example/chat/core/chat/MessagePreprocessor.kt`
- Reference: `app/src/main/java/com/example/chat/core/chat/ChatIntentProcessor.kt:46-111`（迁移来源）

- [ ] **Step 1.1: 创建 MessagePreprocessor.kt**

从 `ChatIntentProcessor.preprocess()` 搬迁全部逻辑，去掉 `IntentResult` 依赖。

```kotlin
package com.example.chat.core.chat

import android.util.Log
import com.example.chat.core.emotion.BotEmotionManager
import com.example.chat.core.emotion.BotEmotionState
import com.example.chat.core.emotion.EmotionAnalyzer
import com.example.chat.core.emotion.UserEmotionHistory
import com.example.chat.core.emotion.UserEmotionState
import com.example.chat.core.emotion.BotEmotionHistory
import com.example.chat.core.memory.ContextManager
import com.example.chat.core.personality.BehaviorParams
import com.example.chat.core.personality.BehaviorStateMachine
import com.example.chat.core.personality.PersonalityParser
import com.example.chat.core.protocol.Message
import com.example.chat.core.role.RoleManager
import com.example.chat.infra.storage.PreferencesStorage
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MessagePreprocessor @Inject constructor(
    private val emotionAnalyzer: EmotionAnalyzer,
    private val botEmotionManager: BotEmotionManager,
    private val behaviorStateMachine: BehaviorStateMachine,
    private val contextManager: ContextManager,
    private val roleManager: RoleManager,
    private val preferencesStorage: PreferencesStorage
) {
    companion object {
        private const val TAG = "MessagePreprocessor"
    }

    data class PreprocessResult(
        val userEmotion: UserEmotionState?,
        val botEmotion: BotEmotionState?,
        val emotionHistory: UserEmotionHistory?,
        val botEmotionHistory: BotEmotionHistory?,
        val behaviorParams: BehaviorParams?,
        val kgEnhancedContext: String?,
        val conversationContext: String?,
        val crisisDetected: Boolean = false
    )

    /**
     * 预处理用户消息（无 LLM 调用，纯本地计算）
     * 迁移自 ChatIntentProcessor.preprocess()
     */
    suspend fun preprocess(
        sessionId: String,
        userMessage: Message,
        recentMessages: List<Message>
    ): PreprocessResult {
        return try {
            // 1. 更新角色人格特质
            val activeRole = roleManager.getActiveRole()
            val promptTemplate = activeRole?.promptTemplate ?: ""
            val traits = PersonalityParser.extractTraits(promptTemplate)
            if (traits.isNotEmpty()) {
                behaviorStateMachine.updatePersonalityTraits(traits)
            }

            // 2. 分析用户情感
            val userEmotion = emotionAnalyzer.analyzeUserInput(
                userMessage.content,
                recentMessages.map { it.content }
            )

            // 3. 记录情感历史
            val emotionHistory = emotionAnalyzer.recordAndGetHistory(
                sessionId, userEmotion
            )

            // 4. 更新 Bot 情绪状态
            val botEmotion = botEmotionManager.updateOnUserMessage(
                sessionId, userEmotion
            )

            // 5. 危机检测
            val crisisDetected = emotionAnalyzer.detectCrisis(userMessage.content)
            if (crisisDetected) {
                Log.w(TAG, "Crisis detected in user message")
            }

            // 6. 计算行为参数
            val behaviorParams = behaviorStateMachine.calculateParams(
                botEmotion, userEmotion
            )

            // 7. 知识图谱存储
            var kgContext: String? = null
            if (preferencesStorage.knowledgeGraphEnabled) {
                contextManager.rememberWithKG(
                    sessionId,
                    userMessage,
                    "CHAT" // 统一使用 CHAT，不再依赖 IntentType
                )

                // 8. 知识图谱检索增强
                kgContext = contextManager.getEnhancedContext(
                    sessionId, userMessage.content
                )
            }

            // 9. 获取 Bot 情感历史
            val botEmotionHistory = botEmotionManager.getEmotionHistory(sessionId)

            PreprocessResult(
                userEmotion = userEmotion,
                botEmotion = botEmotion,
                emotionHistory = emotionHistory,
                botEmotionHistory = botEmotionHistory,
                behaviorParams = behaviorParams,
                kgEnhancedContext = kgContext,
                conversationContext = null,
                crisisDetected = crisisDetected
            )
        } catch (e: Exception) {
            Log.e(TAG, "Preprocess failed, using defaults", e)
            PreprocessResult(
                userEmotion = null,
                botEmotion = null,
                emotionHistory = null,
                botEmotionHistory = null,
                behaviorParams = null,
                kgEnhancedContext = null,
                conversationContext = null
            )
        }
    }

    /** Agent 完成后存储 Bot 回复到知识图谱 */
    suspend fun postprocess(sessionId: String, botMessage: Message) {
        try {
            if (preferencesStorage.knowledgeGraphEnabled) {
                contextManager.storeBotResponseToKG(sessionId, botMessage)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Postprocess KG storage failed", e)
        }
    }
}
```

**注意**: 上面的代码是骨架。实际实现时需要参照 `ChatIntentProcessor.kt:46-111` 的完整逻辑，确保每个方法调用的参数和返回值精确匹配。如果 `EmotionAnalyzer`、`BehaviorStateMachine` 等类的方法签名与上面不同，以实际代码为准进行调整。

- [ ] **Step 1.2: 编译验证**

```bash
cd D:/APP/chat && ./gradlew :app:compileDebugKotlin 2>&1 | tail -20
```

预期：编译通过（新文件无依赖方引用，不应报错）。如果报错，根据实际方法签名修正。

- [ ] **Step 1.3: 提交**

```bash
git add app/src/main/java/com/example/chat/core/chat/MessagePreprocessor.kt
git commit -m "feat: add MessagePreprocessor for emotion/KG preprocessing"
```

---

## Task 2: 新建 image_generate_agent.md Skill

**Files:**
- Create: `app/src/main/assets/skills/image_generate_agent.md`

- [ ] **Step 2.1: 创建 Skill 文件**

```markdown
---
id: image_generate_agent
name: 图片生成
domain: local
priority: 8
appendable: false
capabilitySummary: 根据用户描述生成图片，支持人物参考图和风格控制，同时生成配套文字回复
triggerKeywords: [生成图片, 画图, 画一张, 看看你, 想看, 给我看, 你长什么样, 自拍, 穿搭, 帮我画, 来张图, 想要图片]
toolNames: [enhanceImagePrompt, generateImage]
---

# 图片生成 Agent

## 能力
你是一个图片生成专家。根据用户请求生成图片并配套文字回复。

## 执行流程

1. **分析请求** — 判断用户意图：
   - 明确要求生成图片（"画一张猫"、"生成风景图"）
   - 想看对方样子/状态（"看看你"、"你长什么样"、"你在干嘛"）
   - 情感表达配图（"想你了，给我看看你"）

2. **提示词增强** — 调用 `enhanceImagePrompt` 工具：
   - 传入用户原始描述
   - 如果涉及"看看你"等人物请求，设置 `needCharacterRef=true`

3. **生成图片** — 调用 `generateImage` 工具：
   - 传入增强后的提示词
   - 如有参考图路径，传入 `referenceImagePath`

4. **输出回复** — finish 时包含：
   - 图片 URL 或路径
   - 配套文字（与图片呼应，保持角色人格）

## 注意事项
- 不要跳过提示词增强步骤，直接生成效果差
- "看看你"类请求一定要设置 needCharacterRef=true
- 文字回复要自然，不要像任务汇报
- 表情包请求不属于图片生成，应 finish 直接回复
```

- [ ] **Step 2.2: 提交**

```bash
git add app/src/main/assets/skills/image_generate_agent.md
git commit -m "feat: add image_generate_agent skill for image generation"
```

---

## Task 3: 新建 ImageGenerateTool — 包装图片生成为 Agent 可调用工具

**Files:**
- Create: `app/src/main/java/com/example/chat/infra/cli/tools/ImageGenerateTool.kt`
- Reference: `app/src/main/java/com/example/chat/core/response/ImageResponseGenerator.kt`（核心逻辑来源）
- Reference: `app/src/main/java/com/example/chat/core/response/ImagePromptEnhancer.kt`（提示词增强来源）

- [ ] **Step 3.1: 创建 ImageGenerateTool.kt**

```kotlin
package com.example.chat.infra.cli.tools

import android.content.Context
import com.example.chat.annotations.Tool
import com.example.chat.annotations.ToolMethod
import com.example.chat.annotations.ToolParam
import com.example.chat.core.response.ImagePromptEnhancer
import com.example.chat.core.response.ImageResponseGenerator
import com.example.chat.core.response.ReferenceImageConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Tool(name = "ImageGenerateTool", category = "图片生成")
class ImageGenerateTool(private val context: Context) {

    // 通过 LocalToolCenter 注入或延迟获取
    private val imagePromptEnhancer: ImagePromptEnhancer by lazy {
        // 从 Hilt 应用组件获取（具体实现需要匹配项目现有的 DI 模式）
        ImagePromptEnhancer.getInstance(context)
    }

    private val imageResponseGenerator: ImageResponseGenerator by lazy {
        ImageResponseGenerator.getInstance(context)
    }

    @ToolMethod(
        name = "enhanceImagePrompt",
        title = "增强图片提示词",
        description = "将用户的图片描述增强为更详细、更适合图片生成模型的提示词。返回增强后的英文提示词。"
    )
    suspend fun enhanceImagePrompt(
        @ToolParam("userPrompt", description = "用户原始图片描述") userPrompt: String,
        @ToolParam("needCharacterRef", description = "是否需要人物参考图（用户说看看你等场景）", defaultValue = "false") needCharacterRef: String
    ): String = withContext(Dispatchers.IO) {
        val needRef = needCharacterRef.toBooleanStrictOrNull() ?: false
        val refConfig = if (needRef) {
            imageResponseGenerator.prepareImageContext(userPrompt)
        } else {
            null
        }
        val enhanced = imagePromptEnhancer.enhancePrompt(
            userPrompt = userPrompt,
            referenceConfig = refConfig
        )
        // 返回增强后的提示词和参考图信息
        if (refConfig != null) {
            "enhanced_prompt=$enhanced\nreference_image_path=${refConfig.imagePath ?: ""}"
        } else {
            "enhanced_prompt=$enhanced"
        }
    }

    @ToolMethod(
        name = "generateImage",
        title = "生成图片",
        description = "根据增强后的提示词调用图片生成API，返回生成的图片URL或本地路径。"
    )
    suspend fun generateImage(
        @ToolParam("prompt", description = "增强后的图片提示词") prompt: String,
        @ToolParam("referenceImagePath", description = "人物参考图路径（可选，为空则不使用参考图）", defaultValue = "") referenceImagePath: String
    ): String = withContext(Dispatchers.IO) {
        val refConfig = if (referenceImagePath.isNotBlank()) {
            ReferenceImageConfig(imagePath = referenceImagePath)
        } else {
            null
        }
        val result = imageResponseGenerator.generateImageWithEnhancedPrompt(
            enhancedPrompt = prompt,
            referenceConfig = refConfig
        )
        result ?: "图片生成失败"
    }
}
```

**注意**: `ImagePromptEnhancer.getInstance()` 和 `ImageResponseGenerator.getInstance()` 需要匹配项目现有的 DI 模式。实际实现时检查这两个类是否通过 Hilt 注入或 companion object 提供单例。如果它们是 Hilt `@Singleton`，则需要通过 `LocalToolCenter` 的 DI 机制获取，具体参照项目中其他 `@Tool` 类的实现方式（如 `LocationTool.kt`）。

- [ ] **Step 3.2: 编译验证**

```bash
cd D:/APP/chat && ./gradlew :app:compileDebugKotlin 2>&1 | tail -20
```

预期：编译通过。KSP 会自动在 `GeneratedToolRegistry` 中生成 `enhanceImagePrompt` 和 `generateImage` 的工具定义。如果报错，根据 `ImageResponseGenerator` 和 `ImagePromptEnhancer` 的实际方法签名修正。

- [ ] **Step 3.3: 提交**

```bash
git add app/src/main/java/com/example/chat/infra/cli/tools/ImageGenerateTool.kt
git commit -m "feat: add ImageGenerateTool for agent-driven image generation"
```

---

## Task 4: 扩展日志系统 — 新增 Agent 日志类型

**Files:**
- Modify: `annotations/src/main/java/com/example/chat/annotations/LogRound.kt:22-40`
- Modify: `app/src/main/java/com/example/chat/infra/logging/ChatLogger.kt:56-71`

- [ ] **Step 4.1: 在 RoundType 枚举中新增 AGENT_THINK 和 AGENT_FINISH**

在 `LogRound.kt` 的 `RoundType` 枚举中，在 `FINAL_RESPONSE` 之后追加：

```kotlin
    AGENT_THINK,        // Agent Think 阶段
    AGENT_FINISH        // Agent Finish 输出最终回答
```

- [ ] **Step 4.2: 在 ChatLogger.saveCompleteLog() 中将 intentType 参数改为 skillId**

修改 `ChatLogger.kt:63` 行，将 `intentType: String? = null` 替换为 `skillId: String? = null`，并在方法体中将对应的数据库字段映射更新（将 `intentType` 列写入 `skillId` 值）。

同时新增可选参数 `agentStepIndex: Int? = null`。

**注意**: 数据库的 `intentType` 列名保持不变（避免 Room migration），只是写入的值从 `"CHAT"/"IMAGE_GENERATE"` 变为 skill ID（如 `"image_generate_agent"`），或 null 表示纯聊天。

- [ ] **Step 4.3: 编译验证**

```bash
cd D:/APP/chat && ./gradlew :app:compileDebugKotlin 2>&1 | tail -20
```

预期：编译通过。`saveCompleteLog` 的调用方需要同步更新参数名，但由于使用命名参数且有默认值，不会立即报错。

- [ ] **Step 4.4: 提交**

```bash
git add annotations/src/main/java/com/example/chat/annotations/LogRound.kt
git add app/src/main/java/com/example/chat/infra/logging/ChatLogger.kt
git commit -m "feat: extend logging system with AGENT_THINK/AGENT_FINISH round types"
```

---

## Task 5: 增强 OrchestratorPromptBuilder — 注入情感/KG 上下文

**Files:**
- Modify: `app/src/main/java/com/example/chat/core/agent/model/AgentInput.kt:7-15`
- Modify: `app/src/main/java/com/example/chat/core/agent/orchestrator/OrchestratorPromptBuilder.kt:42-81,133-194`

- [ ] **Step 5.1: 扩展 AgentInput 数据类，添加预处理结果字段**

在 `AgentInput.kt` 中追加字段：

```kotlin
data class AgentInput(
    val userMessage: String,
    val conversationContext: ConversationContext,
    val role: BotRole,
    val sessionId: String,
    val imageBase64List: List<String> = emptyList(),
    val quotedImageBase64: String? = null,
    val locationInfo: LocationInfo? = null,
    // 新增：预处理结果
    val emotionContext: String? = null,         // 情感状态描述
    val behaviorDescription: String? = null,    // 行为模式描述
    val kgEnhancedContext: String? = null        // 知识图谱增强上下文
)
```

- [ ] **Step 5.2: 在 OrchestratorPromptBuilder.buildSystemPrompt() 中注入情感上下文**

在 `OrchestratorPromptBuilder.kt` 的 `buildSystemPrompt()` 方法中（约第42-81行），在能力域描述之后、格式指南之前，插入情感和 KG 上下文段：

```kotlin
// 在 buildSystemPrompt() 中，拼接 capabilityDescriptions 之后追加：
val emotionSection = buildEmotionSection(input)
val kgSection = buildKGSection(input)

// 新增私有方法：
private fun buildEmotionSection(input: AgentInput): String {
    val parts = mutableListOf<String>()
    if (!input.emotionContext.isNullOrBlank()) {
        parts.add("## 用户情感状态\n${input.emotionContext}")
    }
    if (!input.behaviorDescription.isNullOrBlank()) {
        parts.add("## 行为模式\n${input.behaviorDescription}")
    }
    return parts.joinToString("\n\n")
}

private fun buildKGSection(input: AgentInput): String {
    if (input.kgEnhancedContext.isNullOrBlank()) return ""
    return "## 对话上下文（知识图谱）\n${input.kgEnhancedContext}"
}
```

- [ ] **Step 5.3: 在 orchestrator_agent.md 中增加纯聊天 finish 指导**

在 `app/src/main/assets/skills/orchestrator_agent.md` 的 `finish` 决策分支中追加：

```markdown
### finish 回复风格
- 纯聊天/闲聊/问答时，**直接以角色人格回复**，语气自然亲切
- 禁止使用任务汇报风格（如"已完成..."、"根据分析..."）
- 回复内容应与对话历史连贯，参考情感状态调整语气
```

- [ ] **Step 5.4: 编译验证**

```bash
cd D:/APP/chat && ./gradlew :app:compileDebugKotlin 2>&1 | tail -20
```

预期：编译通过。AgentInput 新增字段有默认值，不影响现有调用方。

- [ ] **Step 5.5: 提交**

```bash
git add app/src/main/java/com/example/chat/core/agent/model/AgentInput.kt
git add app/src/main/java/com/example/chat/core/agent/orchestrator/OrchestratorPromptBuilder.kt
git add app/src/main/assets/skills/orchestrator_agent.md
git commit -m "feat: inject emotion/KG context into OrchestratorAgent system prompt"
```

---

## Task 6: 简化 ReActChatCoordinator — 统一 Agent 路径

这是核心重构任务。将 `ReActChatCoordinator` 从 FastPath/ReAct 双路径简化为统一 Agent 路径。

**Files:**
- Modify: `app/src/main/java/com/example/chat/core/chat/ReActChatCoordinator.kt`

- [ ] **Step 6.1: 移除 Intent 相关的依赖注入**

在 `ReActChatCoordinator` 的构造函数中删除以下注入：
- `intentRecognizer: IntentRecognizer`
- `intentLLMRecognizer: IntentLLMRecognizer`
- `intentProcessorFactory: IntentProcessorFactory`

新增注入：
- `preprocessor: MessagePreprocessor`

同时删除以下导入：
- `com.example.chat.core.intent.*`
- `com.example.chat.core.chat.IntentProcessor`
- `com.example.chat.core.chat.IntentProcessorFactory`

- [ ] **Step 6.2: 删除 FastPath 相关方法和常量**

删除以下代码块：
- `FAST_PATH_CONFIDENCE_THRESHOLD` 常量（第78行）
- `FAST_PATH_INTENTS` 常量（第80-84行）
- `shouldUseFastPath()` 方法（第95-102行）
- `generateViaFastPath()` 方法（第238-294行）
- `recognizeIntent()` 方法（第1140-1171行）

- [ ] **Step 6.3: 重写 processUserMessage() 为统一 Agent 路径**

将 `processUserMessage()` 的步骤5-8（意图识别+路由判断）替换为：

```kotlin
// 步骤5: 预处理（替代意图识别）
val recentMessages = slidingWindowMemory.getRecentMessages(sessionId, 6)
    .filterNot { it.sender == Sender.USER && it.content == text &&
        System.currentTimeMillis() - it.timestamp < 5000 }
val preprocessResult = preprocessor.preprocess(sessionId, userMessage, recentMessages)

// 步骤6: 统一走 Agent（无分叉）
val emotionContext = buildEmotionContextString(preprocessResult)
val response = generateViaReAct(
    text = text,
    sessionId = sessionId,
    userMessage = userMessage,
    preprocessResult = preprocessResult,
    imageDataList = imageDataList,
    quotedImageBase64 = quotedImageBase64,
    messageId = messageId,
    locationInfo = locationInfo,
    serverSessionContext = serverSessionContext
)
```

并添加辅助方法：

```kotlin
private fun buildEmotionContextString(result: MessagePreprocessor.PreprocessResult): String {
    val parts = mutableListOf<String>()
    result.userEmotion?.let { parts.add("用户情感: ${it.primaryEmotion}（强度: ${it.intensity}）") }
    result.botEmotion?.let { parts.add("Bot情绪: ${it.currentEmotion}") }
    if (result.crisisDetected) parts.add("⚠️ 检测到危机信号，请格外关心用户")
    return parts.joinToString("\n")
}
```

- [ ] **Step 6.4: 修改 generateViaReAct() 接收预处理结果**

在 `generateViaReAct()` 方法签名中新增 `preprocessResult: MessagePreprocessor.PreprocessResult` 参数。

在构建 `AgentInput` 时传入新字段：

```kotlin
val agentInput = AgentInput(
    userMessage = text,
    conversationContext = conversationContext,
    role = botRole,
    sessionId = sessionId,
    imageBase64List = imageDataList,
    quotedImageBase64 = quotedImageBase64,
    locationInfo = locationInfo,
    // 新增
    emotionContext = buildEmotionContextString(preprocessResult),
    behaviorDescription = preprocessResult.behaviorParams?.behaviorDescription,
    kgEnhancedContext = preprocessResult.kgEnhancedContext
)
```

- [ ] **Step 6.5: 修改 processBotResponse() 移除 IntentProcessor 依赖**

在 `processBotResponse()` 方法中（第660-967行）：

1. 删除所有 `processor.shouldStoreToKnowledgeGraph()` 和 `processor.storeBotResponseToKnowledgeGraph()` 调用
2. 替换为 `preprocessor.postprocess(sessionId, botMessage)` 调用
3. 删除 `processor` 变量（IntentProcessor 引用）
4. 删除 `response.metadata.intent` 的使用（或改为 null/空值）

- [ ] **Step 6.6: 删除 ResponseGenerator 依赖（如果仅被 FastPath 使用）**

检查 `responseGenerator`（`DefaultResponseGenerator`）是否还被其他方法引用。如果仅被 `generateViaFastPath()` 使用，从构造函数中移除注入。如果 `processBotResponse()` 中仍有引用（如日志记录），保留但标记后续清理。

- [ ] **Step 6.7: 编译验证**

```bash
cd D:/APP/chat && ./gradlew :app:compileDebugKotlin 2>&1 | tail -30
```

预期：可能因删除的方法被其他文件引用而报错。逐个修复编译错误。常见的有：
- `ChatOrchestrator.kt` 如果直接引用了 IntentProcessor
- `DefaultChatCoordinator.kt` 如果还被引用（下一步删除）

- [ ] **Step 6.8: 提交**

```bash
git add app/src/main/java/com/example/chat/core/chat/ReActChatCoordinator.kt
git commit -m "refactor: unify ChatCoordinator to single Agent path, remove FastPath/intent routing"
```

---

## Task 7: 删除意图识别层文件

**Files:**
- Delete: `app/src/main/java/com/example/chat/core/intent/IntentType.kt`
- Delete: `app/src/main/java/com/example/chat/core/intent/IntentRecognizer.kt`
- Delete: `app/src/main/java/com/example/chat/core/intent/IntentLLMRecognizer.kt`
- Delete: `app/src/main/java/com/example/chat/core/chat/IntentProcessor.kt`
- Delete: `app/src/main/java/com/example/chat/core/chat/IntentProcessorFactory.kt`
- Delete: `app/src/main/java/com/example/chat/core/chat/ChatIntentProcessor.kt`
- Delete: `app/src/main/java/com/example/chat/core/chat/NonChatIntentProcessor.kt`

- [ ] **Step 7.1: 删除 intent 目录下的三个文件**

```bash
cd D:/APP/chat
rm app/src/main/java/com/example/chat/core/intent/IntentType.kt
rm app/src/main/java/com/example/chat/core/intent/IntentRecognizer.kt
rm app/src/main/java/com/example/chat/core/intent/IntentLLMRecognizer.kt
```

- [ ] **Step 7.2: 删除 chat 目录下的四个意图处理文件**

```bash
rm app/src/main/java/com/example/chat/core/chat/IntentProcessor.kt
rm app/src/main/java/com/example/chat/core/chat/IntentProcessorFactory.kt
rm app/src/main/java/com/example/chat/core/chat/ChatIntentProcessor.kt
rm app/src/main/java/com/example/chat/core/chat/NonChatIntentProcessor.kt
```

- [ ] **Step 7.3: 编译验证并修复所有引用**

```bash
cd D:/APP/chat && ./gradlew :app:compileDebugKotlin 2>&1 | grep -i "error" | head -30
```

逐个修复报错。可能引用 `IntentType` 或 `IntentResult` 的文件：
- `ChatOrchestrator.kt` — 删除 intent 相关参数传递
- `DefaultChatCoordinator.kt` — 整个文件删除（见 Task 8）
- `DefaultResponseGenerator.kt` — 删除 `IntentType` 导入，`intent` 字段改为 String 或删除
- `ResponseModels.kt` — `ResponseMetadata.intent` 字段改为 `skillId: String? = null`
- `ChatViewModel.kt` — 删除 intent 相关引用
- Hilt Module 文件 — 删除 IntentRecognizer/IntentLLMRecognizer 的 binding

- [ ] **Step 7.4: 提交**

```bash
git add -A
git commit -m "refactor: delete intent recognition layer (3 intent files + 4 processor files)"
```

---

## Task 8: 删除响应策略层文件和旧协调器

**Files:**
- Delete: `app/src/main/java/com/example/chat/core/response/strategy/ResponseStrategy.kt`
- Delete: `app/src/main/java/com/example/chat/core/response/strategy/ResponseStrategyFactory.kt`
- Delete: `app/src/main/java/com/example/chat/core/response/strategy/ChatStrategy.kt`
- Delete: `app/src/main/java/com/example/chat/core/response/strategy/ImageGenerateStrategy.kt`
- Delete: `app/src/main/java/com/example/chat/core/response/strategy/VoiceInputStrategy.kt`
- Delete: `app/src/main/java/com/example/chat/core/response/strategy/SystemCommandStrategy.kt`
- Delete: `app/src/main/java/com/example/chat/core/response/strategy/RoleSwitchStrategy.kt`
- Delete: `app/src/main/java/com/example/chat/core/response/strategy/ModelSwitchStrategy.kt`
- Delete: `app/src/main/java/com/example/chat/core/chat/DefaultChatCoordinator.kt`

- [ ] **Step 8.1: 删除 strategy 目录下的所有策略文件**

```bash
cd D:/APP/chat
rm -rf app/src/main/java/com/example/chat/core/response/strategy/
```

- [ ] **Step 8.2: 删除旧的 DefaultChatCoordinator**

```bash
rm app/src/main/java/com/example/chat/core/chat/DefaultChatCoordinator.kt
```

- [ ] **Step 8.3: 清理 DefaultResponseGenerator**

`DefaultResponseGenerator.kt` 依赖 `ResponseStrategyFactory`。有两种处理方式：

**方案 A**（推荐）：如果 `DefaultResponseGenerator` 仅被 FastPath 使用，且现在 FastPath 已删除，则整个 `DefaultResponseGenerator.kt` 可以删除。

**方案 B**：如果 `DefaultResponseGenerator` 的 `generateAndLog()` 方法仍被 Agent 系统内部引用（如 `ToolExecutionHandler` 的多轮工具调用循环），则保留但删除策略依赖，简化为只负责工具调用循环。

检查方式：

```bash
cd D:/APP/chat && grep -r "ResponseGenerator\|DefaultResponseGenerator\|generateAndLog" \
  app/src/main/java/ --include="*.kt" -l | grep -v "strategy/"
```

根据搜索结果决定采用方案 A 或 B。

- [ ] **Step 8.4: 编译验证并修复引用**

```bash
cd D:/APP/chat && ./gradlew :app:compileDebugKotlin 2>&1 | grep -i "error" | head -30
```

修复所有因删除文件导致的编译错误。重点关注：
- Hilt Module 中的 Strategy/ResponseGenerator binding
- `ChatOrchestrator.kt` 中对 `DefaultChatCoordinator` 的引用（改为引用 `ReActChatCoordinator`）

- [ ] **Step 8.5: 提交**

```bash
git add -A
git commit -m "refactor: delete response strategy layer and DefaultChatCoordinator"
```

---

## Task 9: 清理 UI 设置层 — 移除意图识别配置

**Files:**
- Modify: `app/src/main/java/com/example/chat/ui/settings/SettingsActivity.kt:124,147-149,182-191`
- Modify: `app/src/main/java/com/example/chat/ui/settings/ModelConfigHelper.kt:28-30,52,121-141`

- [ ] **Step 9.1: 修改 SettingsActivity.kt**

删除以下代码块：
1. 第147-149行：`btnConfigIntentLLM` 点击事件
2. 第182-191行：`btnIntentLLM` 点击事件和状态切换逻辑
3. 第124行：`textIntentLLMStatus` 状态显示更新
4. 删除对应的 View 变量声明（如果有）

同时检查布局 XML 文件中是否有 `btnConfigIntentLLM`、`btnIntentLLM`、`textIntentLLMStatus`、`textIntentProvider` 等控件 ID，注释掉或删除对应 XML 元素。

查找布局文件：

```bash
cd D:/APP/chat && grep -r "btnConfigIntentLLM\|btnIntentLLM\|textIntentLLMStatus\|textIntentProvider" \
  app/src/main/res/ --include="*.xml" -l
```

- [ ] **Step 9.2: 修改 ModelConfigHelper.kt**

删除以下代码：
1. 第28-30行：`intentProvider`、`intentBaseUrl`、`intentModelId` 变量
2. 第52行：`loadIntentRecognitionSettings()` 调用
3. 第121-141行：`showIntentLLMConfigDialog()` 方法
4. 对应的 `showIntentModelConfigDialog()` 方法
5. `loadIntentRecognitionSettings()` 方法定义

- [ ] **Step 9.3: 编译验证**

```bash
cd D:/APP/chat && ./gradlew :app:compileDebugKotlin 2>&1 | grep -i "error" | head -20
```

- [ ] **Step 9.4: 提交**

```bash
git add app/src/main/java/com/example/chat/ui/settings/SettingsActivity.kt
git add app/src/main/java/com/example/chat/ui/settings/ModelConfigHelper.kt
git add app/src/main/res/  # 如果修改了布局 XML
git commit -m "refactor: remove intent recognition UI settings"
```

---

## Task 10: 清理数据存储层 — 移除意图配置字段

**Files:**
- Modify: `app/src/main/java/com/example/chat/infra/storage/SecureStorage.kt:86-112,318`
- Modify: `app/src/main/java/com/example/chat/infra/storage/PreferencesStorage.kt:543-549,652-653`

- [ ] **Step 10.1: 修改 SecureStorage.kt**

删除以下代码：
1. 第86-93行：`storeIntentModelConfig()` 方法
2. 第95-103行：`getIntentModelConfig()` 方法
3. 第107-112行：`IntentModelConfigStorage` 数据类
4. 第318行：`KEY_INTENT_PREFIX` 常量

- [ ] **Step 10.2: 修改 PreferencesStorage.kt**

删除以下代码：
1. 第543-545行：`intentRecognitionEnabled` 属性
2. 第547-549行：`intentRecognitionProvider` 属性
3. 第652行：`KEY_INTENT_ENABLED` 常量
4. 第653行：`KEY_INTENT_PROVIDER` 常量

- [ ] **Step 10.3: 编译验证**

```bash
cd D:/APP/chat && ./gradlew :app:compileDebugKotlin 2>&1 | grep -i "error" | head -20
```

修复可能引用 `intentRecognitionEnabled` 的残余代码（如 `ReActChatCoordinator` 已在 Task 6 中清理）。

- [ ] **Step 10.4: 提交**

```bash
git add app/src/main/java/com/example/chat/infra/storage/SecureStorage.kt
git add app/src/main/java/com/example/chat/infra/storage/PreferencesStorage.kt
git commit -m "refactor: remove intent recognition storage fields"
```

---

## Task 11: 删除意图识别提示模板

**Files:**
- Delete: `app/src/main/assets/prompts/intent_recognition.json`（如果存在）

- [ ] **Step 11.1: 查找并删除模板文件**

```bash
cd D:/APP/chat && find app/src/main/assets/prompts/ -name "*intent*" -type f
```

如果找到，删除。同时检查 `PromptRuntime` 中是否有 `INTENT_RECOGNITION` 常量引用：

```bash
grep -r "INTENT_RECOGNITION\|intent_recognition" app/src/main/java/ --include="*.kt" -l
```

删除 `PromptRuntime` 中的 `INTENT_RECOGNITION` 常量定义（如果有）。

- [ ] **Step 11.2: 编译验证**

```bash
cd D:/APP/chat && ./gradlew :app:compileDebugKotlin 2>&1 | grep -i "error" | head -10
```

- [ ] **Step 11.3: 提交**

```bash
git add -A
git commit -m "refactor: remove intent recognition prompt template"
```

---

## Task 12: 全量编译验证 + 清理残留引用

- [ ] **Step 12.1: 全量编译**

```bash
cd D:/APP/chat && ./gradlew :app:compileDebugKotlin 2>&1 | tail -30
```

- [ ] **Step 12.2: 搜索残留的 IntentType/IntentResult 引用**

```bash
cd D:/APP/chat && grep -rn "IntentType\|IntentResult\|IntentRecognizer\|IntentLLMRecognizer\|IntentProcessor\|intentRecognitionEnabled\|FAST_PATH" \
  app/src/main/java/ --include="*.kt" | grep -v ".generated." | grep -v "build/"
```

逐个修复所有残留引用。

- [ ] **Step 12.3: 搜索残留的 Strategy 引用**

```bash
cd D:/APP/chat && grep -rn "ResponseStrategy\|StrategyFactory\|ChatStrategy\|ImageGenerateStrategy\|VoiceInputStrategy\|SystemCommandStrategy\|RoleSwitchStrategy\|ModelSwitchStrategy" \
  app/src/main/java/ --include="*.kt" | grep -v "build/"
```

逐个修复所有残留引用。

- [ ] **Step 12.4: 再次全量编译确认**

```bash
cd D:/APP/chat && ./gradlew :app:compileDebugKotlin 2>&1 | tail -10
```

预期：`BUILD SUCCESSFUL`

- [ ] **Step 12.5: 提交最终清理**

```bash
git add -A
git commit -m "refactor: clean up all remaining intent/strategy references"
```

---

## Task 13: 更新架构文档

**Files:**
- Modify: `docs/proiect/agent-architecture.md`

- [ ] **Step 13.1: 更新架构文档**

在 `agent-architecture.md` 中：
1. 删除意图识别层的描述
2. 更新消息处理流程图为统一 Agent 路径
3. 添加 `MessagePreprocessor` 的描述
4. 添加 `image_generate_agent` Skill 的描述
5. 更新数据流图

- [ ] **Step 13.2: 提交**

```bash
git add docs/proiect/agent-architecture.md
git commit -m "docs: update architecture doc for unified Agent path"
```

---

## 任务依赖图

```
Task 0 (Git 准备)
    ↓
Task 1 (MessagePreprocessor) ──┐
Task 2 (Skill 文件) ───────────┤
Task 3 (ImageGenerateTool) ────┤ 独立，可并行
Task 4 (日志扩展) ─────────────┤
Task 5 (OrchestratorPrompt) ───┘
    ↓
Task 6 (简化 ChatCoordinator) ← 依赖 Task 1, 5
    ↓
Task 7 (删除 Intent 层) ← 依赖 Task 6
    ↓
Task 8 (删除 Strategy 层) ← 依赖 Task 7
    ↓
Task 9 (清理 UI) ──────┐
Task 10 (清理 Storage) ─┤ 独立，可并行
Task 11 (删除模板) ─────┘
    ↓
Task 12 (全量验证)
    ↓
Task 13 (更新文档)
```
