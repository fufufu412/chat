# Chat 意图上下文构建架构

本文档描述了 CHAT 意图处理时的上下文构建方式和逻辑流程。

## 架构概览

```
用户输入
    │
    ▼
┌─────────────────────────────────────────────────────────────────┐
│                    DefaultChatCoordinator                        │
│                      (聊天协调器)                                 │
└─────────────────────────────────────────────────────────────────┘
    │
    ├── 1. 意图识别 (IntentRecognizer)
    │
    ├── 2. 获取意图处理器 (IntentProcessorFactory → ChatIntentProcessor)
    │
    ├── 3. 预处理 (ChatIntentProcessor.preprocess)
    │       ├── 人格特质解析 (PersonalityParser)
    │       ├── 用户情感分析 (EmotionAnalyzer)
    │       ├── Bot情绪更新（含时间衰减）
    │       ├── 行为参数计算 (BehaviorParamsCalculator)
    │       └── 知识图谱存储/检索
    │
    ├── 4. 构建生成请求 (GenerationRequest)
    │
    └── 5. 生成响应 (ResponseGenerator)
            │
            ▼
    ┌─────────────────────────────────────────────────────────────────┐
    │                  PersonalityPromptBuilder                       │
    │                    (Prompt构建器)                               │
    └─────────────────────────────────────────────────────────────────┘
            │
            ├── 核心身份 (角色设定)
            ├── 行为状态指导 (BehaviorExecutionEngine)
            ├── 记忆线索
            └── 对话示例（条件性）
```

## 架构简化说明

### 架构

```
BotEmotionState → BehaviorParams(连续参数) → Prompt
```

**优势**：
- 单一事实源：BotEmotionState 是唯一状态来源
- 评分函数：用加权计算替代规则匹配
- 层级压缩：Prompt 精简为核心信息

---

## 核心组件

### 1. DefaultChatCoordinator (聊天协调器)

**文件位置**: `core/chat/DefaultChatCoordinator.kt`

**职责**: 协调整个聊天流程，使用策略模式处理不同意图类型

**主要流程**:

```kotlin
suspend fun processUserMessage(text, imageUri, quotedMessage, sessionId): Result<Response> {
    // 1. 构建消息内容（包含引用）
    // 2. 创建用户消息
    // 3. 存入短期记忆
    // 4. 意图识别
    // 5. 获取对应的意图处理器
    // 6. 构建初始上下文
    // 7. 执行意图特定的预处理
    // 8. 获取角色
    // 9. 处理图片数据
    // 10. 获取行为参数
    // 11. 构建生成请求
    // 12. 生成响应（所有回复都通过LLM）
}
```

**注意**：preprocess 不再返回 null，限制输出模式通过 LLM 处理，保证上下文连续性。

---

### 2. ChatIntentProcessor (CHAT意图处理器)

**文件位置**: `core/chat/ChatIntentProcessor.kt`

**职责**: 处理 CHAT 意图的预处理逻辑，包括情感分析、行为参数计算、知识图谱操作

**预处理流程**:

```kotlin
suspend fun preprocess(context: IntentProcessContext): IntentProcessContext {
    // 0. 解析并设置人格特质（如果角色有 promptTemplate）
    updatePersonalityFromRole()

    // 1. 分析用户情感
    val userEmotionState = emotionAnalyzer.analyzeUserInput(text)

    // 2. 记录用户情感历史
    userEmotionHistory.addEmotion(userEmotionState)

    // 3. 更新 Bot 情绪状态（自动应用时间衰减）
    botEmotionManager.updateOnUserMessage(text, userEmotionState)

    // 4. 获取 Bot 当前情绪状态
    val botEmotionState = botEmotionManager.getCurrentState()

    // 5. 计算行为参数（从情绪直接计算）
    val behaviorParams = behaviorStateMachine.updateParams(
        botEmotion = botEmotionState,
        userEmotion = userEmotionState,
        hasCrisis = hasCrisis
    )

    // 注意：不再提前返回 null，限制输出模式通过 LLM 处理
    // isRestrictedOutputMode 会指导 LLM 输出简短冷淡的回复

    // 6. 存入知识图谱
    contextManager.rememberWithKG(sessionId, userMessage, intent, userNickname, botName)

    // 7. 获取增强上下文
    val enhancedContext = contextManager.getEnhancedContext(sessionId)

    // 8. 获取Bot情感历史
    val botEmotionHistory = botEmotionManager.getEmotionHistory()

    return context.copy(
        userEmotionState = userEmotionState,
        botEmotionState = botEmotionState,
        emotionHistory = userEmotionHistory,
        conversationContext = enhancedContext,
        behaviorParams = behaviorParams,
        botEmotionHistory = botEmotionHistory
    )
}
```

---

### 3. BehaviorParamsCalculator (行为参数计算器)

**文件位置**: `core/emotion/behavior/BehaviorParamsCalculator.kt`

**职责**: 从情绪状态直接计算行为参数，替代原有的规则匹配

**设计原则**:
1. **单一事实源**: BotEmotionState 是唯一的状态来源
2. **连续值计算**: 直接从情绪值计算行为参数，不经过离散状态
3. **可调权重**: 所有参数都可配置和微调
4. **可解释性**: 每个参数的计算逻辑清晰可见

**BehaviorParams 数据结构**:

```kotlin
data class BehaviorParams(
    // 回复风格参数
    val warmth: Float = 0.5f,          // 温暖度 (0-1)
    val coldness: Float = 0f,          // 冷淡度 (0-1)
    val playfulness: Float = 0.3f,     // 活泼度 (0-1)
    val melancholy: Float = 0f,        // 忧郁度 (0-1)

    // 行为参数
    val proactiveness: Float = 0.5f,   // 主动性 (0-1)
    val vulnerability: Float = 0.3f,   // 脆弱性 (0-1)
    val lengthPreference: LengthPreference = LengthPreference.MEDIUM,
    val emojiFrequency: Float = 0.3f,  // 表情包频率 (0-1)
    val responseDelayMs: Long = 1000L, // 回复延迟（毫秒）

    // 状态标识
    val isRestrictedOutputMode: Boolean = false,  // 限制输出模式（不跳过LLM）
    val isProtectiveMode: Boolean = false,        // 是否保护模式
    val behaviorDescription: String = "正常交流"  // 行为描述
)
```

**评分函数**:

| 评分函数 | 影响因素 | 计算逻辑 |
|----------|----------|----------|
| `calculateWarmthScore` | Bot开心、用户负面情感、人格温暖度 | `base + joy*0.3 + userNegative*0.4 - anger*0.5 - sadness*0.2` |
| `calculateColdnessScore` | Bot愤怒、人格是否允许生气 | `angerLevel` 或 `angerLevel*0.3`（受限） |
| `calculatePlayfulnessScore` | Bot开心、用户开心、人格活泼度 | `base + joy*0.4 + userPositive*0.3 - negative*0.5` |
| `calculateMelancholyScore` | Bot悲伤、孤独、人格是否允许悲伤 | `sadness*0.7 + loneliness*0.3` |
| `calculateProactivenessScore` | 人格主动性、用户负面情感、Bot焦虑 | `base + userNegative*0.3 + anxiety*0.2 - anger*0.4` |
| `calculateVulnerabilityScore` | 人格脆弱性、Bot悲伤/孤独 | `base + sadness*0.3 + loneliness*0.2 - anger*0.5` |

**计算流程**:

```kotlin
fun calculate(
    botEmotion: BotEmotionState,
    userEmotion: UserEmotionState? = null,
    personality: ParsedPersonality = ParsedPersonality(),
    hasCrisis: Boolean = false
): BehaviorParams {
    // 1. 危机情况：直接返回保护模式
    if (hasCrisis) {
        return BehaviorParams(
            warmth = 0.9f,
            proactiveness = 0.9f,
            isProtectiveMode = true,
            behaviorDescription = "保护关心模式"
        )
    }

    // 2. 极端愤怒：触发限制输出模式（不跳过LLM）
    if (botEmotion.angerLevel >= 0.7f) {
        return calculateRestrictedParams(botEmotion, personality)
    }

    // 3. 正常计算：从情绪值计算各参数
    return calculateNormalParams(botEmotion, userEmotion, personality)
}
```

---

### 4. BehaviorStateMachine (行为状态管理器)

**文件位置**: `core/emotion/behavior/BehaviorStateMachine.kt`

**职责**: 管理行为参数，提供阻尼机制防止参数频繁变化

**核心功能**:

```kotlin
@Singleton
class BehaviorStateMachine @Inject constructor() {

    companion object {
        // 非对称平滑系数
        private const val ACTIVATION_FACTOR = 0.7f   // 情绪激活（负面触发）：快
        private const val RECOVERY_FACTOR = 0.25f    // 情绪恢复（正面安抚）：慢
    }

    // 当前行为参数
    private var currentParams: BehaviorParams = BehaviorParams()

    // 当前人格特质
    private var personality: ParsedPersonality = ParsedPersonality()

    /**
     * 更新行为参数
     */
    fun updateParams(
        botEmotion: BotEmotionState,
        userEmotion: UserEmotionState? = null,
        hasCrisis: Boolean = false
    ): BehaviorParams {
        // 计算新的行为参数
        val newParams = BehaviorParamsCalculator.calculate(
            botEmotion = botEmotion,
            userEmotion = userEmotion,
            personality = personality,
            hasCrisis = hasCrisis
        )

        // 应用非对称平滑处理（防止参数突变）
        currentParams = if (timeSinceLastUpdate < MIN_UPDATE_INTERVAL_MS) {
            smoothParamsAsymmetric(currentParams, newParams)
        } else {
            newParams
        }

        return currentParams
    }

    /**
     * 非对称平滑参数变化
     */
    private fun smoothParamsAsymmetric(old: BehaviorParams, new: BehaviorParams): BehaviorParams {
        return BehaviorParams(
            warmth = smoothValueAsymmetric(old.warmth, new.warmth, isNegativeParam = false),
            coldness = smoothValueAsymmetric(old.coldness, new.coldness, isNegativeParam = true),
            // ... 其他参数
        )
    }

    private fun smoothValueAsymmetric(old: Float, new: Float, isNegativeParam: Boolean): Float {
        val delta = new - old
        if (Math.abs(delta) < 0.01f) return new

        val factor = when {
            isNegativeParam -> {
                // 负面参数（coldness, melancholy）
                if (delta > 0) ACTIVATION_FACTOR else RECOVERY_FACTOR
            }
            else -> {
                // 正面参数（warmth, playfulness）
                if (delta > 0) ACTIVATION_FACTOR * 0.8f else RECOVERY_FACTOR * 1.2f
            }
        }
        return old + delta * factor
    }
}
```

**非对称阻尼系数**:

| 参数 | 值 | 说明 |
|------|-----|------|
| MIN_UPDATE_INTERVAL_MS | 3000ms | 参数变化的最小间隔 |
| ACTIVATION_FACTOR | 0.7 | 情绪激活系数（负面触发快） |
| RECOVERY_FACTOR | 0.25 | 情绪恢复系数（恢复慢） |

---

### 5. BehaviorExecutionEngine (行为执行引擎)

**文件位置**: `core/emotion/behavior/BehaviorExecutionEngine.kt`

**职责**: 将行为参数注入到 System Prompt 中（层级压缩格式）

**设计原则**:
1. 目标驱动，而非规则驱动 - LLM 更擅长"达成目标"
2. 用户配置优先 - 使用用户配置的情绪风格，无配置时使用默认值
3. 限制输出空间 - 不跳过 LLM，而是限制输出

**构建行为指导 Prompt**:

```kotlin
fun buildBehaviorPrompt(
    params: BehaviorParams,
    botEmotionState: BotEmotionState? = null,
    userEmotionState: UserEmotionState? = null,
    emotionHistory: BotEmotionHistory? = null,
    isEmotionRecovered: Boolean = false,
    personalityConfig: RolePersonalityConfig? = null  // 用户配置
): String {
    return buildString {
        appendLine("【你现在的状态】")
        appendLine()

        // 1. 情绪状态（最核心，使用用户配置的语气词）
        appendEmotionState(params, botEmotionState, emotionHistory, isEmotionRecovered, personalityConfig)

        // 2. 关系状态（如果有情感历史）
        appendRelationState(emotionHistory, isEmotionRecovered)

        // 3. 行为目标（使用用户配置的回复风格）
        appendBehaviorStrategy(params, userEmotionState, personalityConfig)

        // 4. 限制输出模式的特殊指导（使用用户配置）
        if (params.isRestrictedOutputMode) {
            appendRestrictedOutputGuidance(params, personalityConfig)
        }

        // 5. 简洁的回复指导
        appendLine()
        appendLine("请基于以上状态自然回复。")
    }
}
```

**情绪风格获取逻辑**:

```kotlin
// 根据情绪类型获取对应的情绪风格配置
private fun getEmotionStyle(emotionType: String, personalityConfig: RolePersonalityConfig?): EmotionStyleConfig {
    // 先尝试用户配置
    val userStyle = when (emotionType) {
        "happy" -> personalityConfig?.happyStyle
        "sad" -> personalityConfig?.sadStyle
        "angry" -> personalityConfig?.angryStyle
        "caring" -> personalityConfig?.caringStyle
        else -> null
    }

    // 如果有用户配置，使用用户配置；否则使用默认值
    return userStyle ?: getDefaultEmotionStyle(emotionType)
}
```

**默认情绪风格配置**:

| 情绪类型 | 默认语气词 | 默认回复风格 | 表情频率 |
|---------|-----------|-------------|---------|
| 开心 (happy) | 哈哈、哇、耶 | 活泼愉快，分享快乐 | 60% |
| 难过 (sad) | 唉、有点难过 | 低沉沉闷，不强装开心 | 10% |
| 生气 (angry) | 哼、哦 | 简短冷淡，表达不满 | 0% |
| 安慰 (caring) | 抱抱、我在、懂你 | 温柔安慰，理解接纳 | 50% |
| 正常 (normal) | - | 自然回复 | 30% |

**情绪状态描述**:

```kotlin
private fun StringBuilder.appendEmotionState(
    params: BehaviorParams,
    botEmotionState: BotEmotionState?,
    emotionHistory: BotEmotionHistory?,
    isEmotionRecovered: Boolean,
    personalityConfig: RolePersonalityConfig? = null
) {
    // 根据行为参数确定当前主导情绪类型
    val emotionType = when {
        params.coldness >= 0.5f -> "angry"
        params.melancholy >= 0.4f -> "sad"
        params.playfulness >= 0.6f -> "happy"
        params.warmth >= 0.7f -> "caring"
        params.isProtectiveMode -> "caring"
        else -> "normal"
    }

    // 获取对应的情绪风格配置（用户配置或默认值）
    val emotionStyle = getEmotionStyle(emotionType, personalityConfig)

    // ... 情绪描述和语气词提示
    if (emotionStyle.toneKeywords.isNotEmpty() && emotionType != "normal") {
        appendLine("- 语气词：可以用 ${emotionStyle.toneKeywords.take(3).joinToString("、")}")
    }
}
```

**行为目标描述**:

```kotlin
private fun StringBuilder.appendBehaviorStrategy(
    params: BehaviorParams,
    userEmotionState: UserEmotionState?,
    personalityConfig: RolePersonalityConfig? = null
) {
    appendLine("- 行为目标：")

    // 回复长度目标
    val lengthGoal = when (params.lengthPreference) {
        LengthPreference.SHORT -> "简洁回应，点到为止"
        LengthPreference.MEDIUM -> "适度展开，保持对话流畅"
        LengthPreference.LONG -> "详细回应，充分表达"
    }
    appendLine("  - $lengthGoal")

    // 情感表达目标 - 使用用户配置的回复风格
    val emotionStyle = getEmotionStyle(emotionType, personalityConfig)
    val emotionGoal = when {
        params.coldness >= 0.5f -> emotionStyle.responseStyle.ifBlank { "表达不满，但留有余地" }
        params.melancholy >= 0.5f -> emotionStyle.responseStyle.ifBlank { "可以表达低落情绪" }
        params.playfulness >= 0.6f -> emotionStyle.responseStyle.ifBlank { "展现活泼愉快的一面" }
        params.warmth >= 0.6f -> emotionStyle.responseStyle.ifBlank { "传递温暖和关心" }
        params.isProtectiveMode -> emotionStyle.responseStyle.ifBlank { "让用户感到被重视和支持" }
        else -> "自然表达，无需刻意"
    }
    appendLine("  - $emotionGoal")
    }
    appendLine("  - $proactivenessGoal")

    // 情感表达目标
    val emotionGoal = when {
        params.coldness >= 0.5f -> "表达不满，但留有余地"
        params.melancholy >= 0.5f -> "可以表达低落情绪"
        params.playfulness >= 0.6f -> "展现活泼愉快的一面"
        params.warmth >= 0.6f -> "传递温暖和关心"
        params.isProtectiveMode -> "让用户感到被重视和支持"
        else -> "自然表达，无需刻意"
    }
    appendLine("  - $emotionGoal")
}
}
```

---

### 6. BotEmotionManager (Bot情绪管理器)

**文件位置**: `core/emotion/manager/BotEmotionManager.kt`

**职责**: 管理Bot的情绪状态，包括情绪触发、恢复和时间衰减

**核心功能**:

1. **情绪触发**: 根据用户消息内容触发相应情绪
2. **情绪恢复**: 用户安抚后情绪逐渐恢复
3. **时间衰减**: 情绪随时间自然消退（避免"病态AI"）
4. **共情反应**: 根据用户分享的事情产生情感反应

**情绪触发规则**:

| 触发条件 | 情绪变化 | 记录事件 |
|----------|----------|----------|
| 用户骂人/侮辱 | 愤怒 +0.3 | OFFENDED |
| 用户批评Bot | 愤怒 +0.15 | Criticized |
| 用户道歉/夸奖 | 愤怒 -0.15~-0.4 | RECONCILED |
| 用户分享成功 | 快乐 +0.25 | HAPPY_FOR_USER |
| 用户遭遇困难 | 悲伤 +0.15, 焦虑 +0.2 | SAD_FOR_USER |
| 用户要离开 | 孤独 +0.1 | - |
| 用户长时间没来 | 孤独 -0.2, 快乐 +0.15 | - |

**关键方法**:

```kotlin
// 获取当前情绪状态（自动应用时间衰减）
fun getCurrentState(): BotEmotionState

// 根据用户消息更新情绪
fun updateOnUserMessage(userText: String, userEmotion: UserEmotionState?): BotEmotionState

// 获取冷淡回复
fun getColdResponse(): String

// 获取情绪化Prompt补充
fun getEmotionPromptAddition(): String
```

---

### 7. BotEmotionHistory (Bot情感历史)

**文件位置**: `core/emotion/manager/BotEmotionHistory.kt`

**职责**: 记录Bot的显著情感事件，让Bot"记住"为什么生气/难过

**事件类型**:

| 事件类型 | 描述 | 情绪类型 |
|----------|------|----------|
| OFFENDED | 被冒犯/侮辱 | ANGRY |
| Criticized | 被批评 | ANGRY |
| HURT | 感到受伤 | SAD |
| WORRIED | 担心用户 | ANXIOUS |
| SAD_FOR_USER | 为用户感到难过 | SAD |
| HAPPY_FOR_USER | 为用户感到开心 | HAPPY |
| LONELY | 感到孤独 | LONELY |
| MISSING_USER | 想念用户 | LONELY |
| RECONCILED | 被安抚/和解 | NEUTRAL |

**关键方法**:

```kotlin
// 记录被冒犯事件
fun recordOffended(triggerMessage: String, reason: String, intensity: Float)

// 标记最近的负面事件为已安抚
fun markResolved(resolveMessage: String, targetMood: BotMood?): Boolean

// 生成情感历史摘要（用于Prompt）
fun generateHistorySummary(isEmotionRecovered: Boolean): String

// 生成简短的情感状态描述
fun generateBriefStatus(isEmotionRecovered: Boolean): String

// 获取最近的未解决负面事件
fun getLatestUnresolvedEvent(): BotEmotionEvent?
```

---

### 8. PersonalityParser (人格解析器)

**文件位置**: `core/personality/PersonalityParser.kt`

**职责**: 从用户自定义的 promptTemplate 中解析出人格特质

**ParsedPersonality 数据结构**:

```kotlin
data class ParsedPersonality(
    // 基础性格类型
    val personalityType: PersonalityType = PersonalityType.GENERIC,

    // 性格维度 (0-1)
    val warmthLevel: Float = 0.5f,      // 温柔程度
    val livelinessLevel: Float = 0.5f,  // 活泼程度
    val maturityLevel: Float = 0.5f,    // 成熟程度

    // 行为参数
    val proactiveness: Float = 0.5f,    // 主动性
    val vulnerability: Float = 0.3f,    // 脆弱性

    // 情感边界
    val canExpressAnger: Boolean = true,   // 是否允许生气
    val canExpressSadness: Boolean = true, // 是否允许表达悲伤

    // 回复风格
    val lengthPreference: LengthPreference = LengthPreference.MEDIUM,
    val toneKeywords: List<String> = emptyList(),
    val emojiFrequency: Float = 0.3f,

    // 其他
    val caringStyle: String = "适度关心",
    val behaviorRules: List<String> = emptyList()
)
```

**性格类型枚举**:

| 类型 | 描述 | 关键词 |
|------|------|--------|
| GENERIC | 通用型 | 默认 |
| WARM_SISTER | 温柔姐姐型 | 温柔、大姐姐、体贴 |
| CALM_STEADY | 冷静稳重型 | 冷静、稳重、成熟 |
| PLAYFUL_CUTE | 活泼可爱型 | 活泼、可爱、调皮 |
| COLD_COOL | 冷淡酷型 | 冷淡、高冷、傲娇 |
| PROTECTIVE | 保护关心型 | 保护、守护、照顾 |
| NEEDY_CLINGY | 粘人依赖型 | 粘人、依赖、撒娇 |
| MATURE_MENTOR | 成熟导师型 | 导师、老师、指导 |

**解析示例**:

```kotlin
// 输入 promptTemplate
"你是一个温柔的大姐姐，说话轻声细语，会关心用户的心情"

// 解析结果
ParsedPersonality(
    personalityType = PersonalityType.WARM_SISTER,
    warmthLevel = 0.7f,
    livelinessLevel = 0.4f,
    maturityLevel = 0.7f,
    proactiveness = 0.65f,
    toneKeywords = listOf("嗯", "好的", "明白")
)
```

---

### 8.5. RolePersonalityConfig (角色人格配置)

**文件位置**: `core/personality/RolePersonalityConfig.kt`

**职责**: 存储用户通过 UI 配置的角色人格信息，包括情绪风格、说话方式等

**数据结构**:

```kotlin
data class RolePersonalityConfig(
    // 基础信息
    val name: String = "",
    val description: String = "",
    val promptTemplate: String = "",

    // 人格类型
    val personalityType: PersonalityType = PersonalityType.GENERIC,

    // 性格参数
    val warmthLevel: Float = 0.5f,        // 温柔程度 (0-1)
    val livelinessLevel: Float = 0.5f,    // 活泼程度 (0-1)
    val maturityLevel: Float = 0.5f,      // 成熟程度 (0-1)
    val proactiveness: Float = 0.5f,      // 主动性 (0-1)
    val vulnerability: Float = 0.3f,      // 脆弱性 (0-1)

    // 情感边界
    val canExpressAnger: Boolean = true,     // 是否允许生气
    val canExpressSadness: Boolean = true,   // 是否允许表达悲伤

    // 情绪风格配置（用户可自定义）
    val happyStyle: EmotionStyleConfig? = null,    // 开心时的风格
    val sadStyle: EmotionStyleConfig? = null,      // 难过时的风格
    val angryStyle: EmotionStyleConfig? = null,    // 生气时的风格
    val caringStyle: EmotionStyleConfig? = null,   // 安慰时的风格

    // 说话风格
    val speakingStyle: SpeakingStyleConfig? = null
)

data class EmotionStyleConfig(
    val toneKeywords: List<String> = emptyList(),  // 语气词列表
    val responseStyle: String = "",                 // 回复风格描述
    val emojiFrequency: Int = 30                    // 表情频率 (0-100)
)

data class SpeakingStyleConfig(
    val lengthPreference: LengthPreference = LengthPreference.MEDIUM,
    val toneKeywords: List<String> = emptyList(),
    val emojiFrequency: Int = 30
)
```

**情绪风格配置示例**:

```kotlin
// 开心风格
EmotionStyleConfig(
    toneKeywords = listOf("哈哈", "哇", "耶"),
    responseStyle = "活泼愉快，分享快乐",
    emojiFrequency = 60
)

// 难过风格
EmotionStyleConfig(
    toneKeywords = listOf("唉", "有点难过"),
    responseStyle = "低沉沉闷，不强装开心",
    emojiFrequency = 10
)

// 生气风格
EmotionStyleConfig(
    toneKeywords = listOf("哼", "哦"),
    responseStyle = "简短冷淡，表达不满",
    emojiFrequency = 0
)

// 安慰风格
EmotionStyleConfig(
    toneKeywords = listOf("抱抱", "我在", "懂你"),
    responseStyle = "温柔安慰，理解接纳",
    emojiFrequency = 50
)
```

**数据持久化**:

配置通过 `personalityConfigJson` 字段存储在 `BotRole` 中：

```kotlin
// 保存
val personalityConfigJson = gson.toJson(currentConfig)
roleManager.updateRole(roleId, role.copy(personalityConfigJson = personalityConfigJson))

// 读取
val config = role.personalityConfigJson?.let { json ->
    gson.fromJson(json, RolePersonalityConfig::class.java)
} ?: parseFromPromptTemplate(role)
```

---

### 9. PersonalityPromptBuilder (人格化Prompt构建器)

**文件位置**: `core/personality/PersonalityPromptBuilder.kt`

**职责**: 构建完整的系统 Prompt，让 LLM 理解角色"灵魂"

**构建流程（层级压缩版）**:

```kotlin
suspend fun buildPersonalityPrompt(request: GenerationRequest): String {
    return buildString {
        // 1. 核心身份（简洁）
        appendSection(buildCoreIdentityCompact(role))

        // 2. 行为状态指导（优先级高，传递用户配置）
        if (behaviorParams != null && botEmotion != null) {
            appendSection(buildBehaviorParamsSection(
                behaviorParams, botEmotion, userEmotion,
                botEmotionHistory, isEmotionRecovered, role  // 传递 role 以解析用户配置
            ))
        }

        // 3. 记忆线索（精简）
        if (memoryFragments.isNotEmpty()) {
            appendSection(buildMemoryHintsCompact(memoryFragments))
        }

        // 4. 对话示例（轻量示例始终存在，作为行为 anchor）
        appendSection(buildExamplesSectionCompact(role.id, userEmotion, behaviorParams))
    }
}
```

**传递用户配置到行为引擎**:

```kotlin
private fun buildBehaviorParamsSection(
    behaviorParams: BehaviorParams,
    botEmotion: BotEmotionState,
    userEmotion: UserEmotionState,
    botEmotionHistory: BotEmotionHistory? = null,
    isEmotionRecovered: Boolean = false,
    role: BotRole? = null
): String {
    // 解析角色的 personalityConfigJson
    val personalityConfig = role?.personalityConfigJson?.let { json ->
        try {
            gson.fromJson(json, RolePersonalityConfig::class.java)
        } catch (e: Exception) {
            null
        }
    }

    // 使用 BehaviorExecutionEngine 生成完整的行为指导
    val behaviorEngine = BehaviorExecutionEngine()
    return behaviorEngine.buildBehaviorPrompt(
        params = behaviorParams,
        botEmotionState = botEmotion,
        userEmotionState = userEmotion,
        emotionHistory = botEmotionHistory,
        isEmotionRecovered = isEmotionRecovered,
        personalityConfig = personalityConfig  // 传递用户配置
    )
}
```

---

## 数据模型

### BotEmotionState (Bot情绪状态)

**文件位置**: `core/emotion/model/BotEmotionState.kt`

```kotlin
data class BotEmotionState(
    val mood: BotMood = BotMood.NEUTRAL,       // 主导情绪
    val angerLevel: Float = 0f,                 // 愤怒值 0-1
    val sadnessLevel: Float = 0f,               // 悲伤值 0-1
    val joyLevel: Float = 0f,                   // 开心值 0-1
    val anxietyLevel: Float = 0f,               // 焦虑值 0-1
    val lonelinessLevel: Float = 0f,            // 孤独值 0-1
    val confusionLevel: Float = 0f,             // 困惑值 0-1
    val lastUpdated: Long = System.currentTimeMillis(),
    val reason: String? = null                  // 情绪变化原因
) {
    // 判断是否应该触发冷淡回复
    fun shouldUseColdResponse(): Boolean = angerLevel >= 0.7f

    // 判断是否处于低情绪状态
    fun isLowMood(): Boolean =
        sadnessLevel >= 0.7f || anxietyLevel >= 0.6f ||
        lonelinessLevel >= 0.6f || confusionLevel >= 0.6f

    // 判断是否情绪高涨
    fun isHighMood(): Boolean = joyLevel >= 0.5f

    // 是否完全恢复正常
    fun isNormal(): Boolean =
        angerLevel < 0.3f && sadnessLevel < 0.3f &&
        anxietyLevel < 0.3f && lonelinessLevel < 0.3f && confusionLevel < 0.3f
}
```

### BotMood (主导情绪枚举)

```kotlin
enum class BotMood {
    HAPPY,      // 开心
    NEUTRAL,    // 平静
    ANGRY,      // 生气
    SAD,        // 伤心
    ANXIOUS,    // 焦虑
    LONELY,     // 孤独
    CONFUSED    // 困惑
}
```

### UserEmotionState (用户情感状态)

**文件位置**: `core/emotion/model/UserEmotionState.kt`

```kotlin
data class UserEmotionState(
    val emotionType: EmotionType,              // 主要情感类型
    val intensity: Float,                       // 强度值 0-1
    val emotionVector: EmotionVector,           // 完整情感向量（多标签）
    val timestamp: Long = System.currentTimeMillis(),
    val textPreview: String = "",              // 用户输入的文本预览
    val cause: EmotionCause? = null,           // 情感原因分析
    val recommendedStrategies: List<RegulationStrategy> = emptyList(),
    val trend: EmotionTrend = EmotionTrend.STABLE,
    val conversationContext: Map<String, Any> = emptyMap()
) {
    // 获取情感标签
    fun getEmotionLabel(): String = emotionType.chineseName

    // 获取情感强度描述
    fun getIntensityDescription(): String = when {
        intensity < 0.2f -> "非常轻微"
        intensity < 0.4f -> "轻微"
        intensity < 0.6f -> "中等"
        intensity < 0.8f -> "较强烈"
        else -> "非常强烈"
    }

    // 是否需要特别的情感响应
    fun needsEmotionalResponse(): Boolean =
        intensity >= 0.5f && emotionType != EmotionType.NEUTRAL

    // 构建情感化的回复引导（用于Prompt）
    fun buildResponseGuidance(): String { ... }
}
```

### BotEmotionEvent (Bot情感事件)

```kotlin
data class BotEmotionEvent(
    val eventType: EmotionEventType,           // 事件类型
    val mood: BotMood,                          // 关联情绪
    val intensity: Float,                       // 强度
    val reason: String,                         // 原因描述
    val triggerMessage: String,                 // 触发消息
    val timestamp: Long = System.currentTimeMillis(),
    val isResolved: Boolean = false,            // 是否已安抚
    val resolveMessage: String? = null,         // 安抚消息
    val resolveTimestamp: Long? = null          // 安抚时间
)
```

---

## 数据流

### IntentProcessContext (意图处理上下文)

```kotlin
data class IntentProcessContext(
    val sessionId: String,
    val userMessage: Message,
    val intentResult: IntentResult,
    val userEmotionState: UserEmotionState?,      // 用户情感状态
    val botEmotionState: BotEmotionState?,        // Bot情绪状态
    val emotionHistory: UserEmotionHistory?,      // 用户情感历史
    val conversationContext: ConversationContext, // 对话上下文
    val behaviorParams: BehaviorParams?,          // 行为参数（新架构）
    val botEmotionHistory: BotEmotionHistory?     // Bot情感历史
)
```

### GenerationRequest (生成请求)

```kotlin
data class GenerationRequest(
    val intent: IntentResult,
    val context: ConversationContext,
    val role: BotRole,
    val constraints: GenerationConstraints,
    val imageData: String?,
    val tools: List<ToolDefinition>?,
    val userEmotionState: UserEmotionState?,      // 用户情感状态
    val botEmotionState: BotEmotionState?,        // Bot情绪状态
    val emotionHistory: UserEmotionHistory?,      // 用户情感历史
    val behaviorParams: BehaviorParams?,          // 行为参数（新架构）
    val botEmotionHistory: BotEmotionHistory?,    // Bot情感历史
    val messageId: String?
)
```

---

## 最终 Prompt 结构（层级压缩版）

### 设计原则

1. **状态优先**：行为状态放在最前面（LLM 最容易理解）
2. **身份核心**：角色设定简洁有力
3. **记忆精简**：只保留最相关的线索
4. **避免稀释**：关键信息不被冗余内容淹没

### Prompt 示例

```
【你是谁】

你的名字是小美。
[用户自定义 promptTemplate]

【你现在的状态】

- 情绪：有些不高兴（因用户刚才说了伤人的话）
- 关系：尚未完全恢复
- 行为策略：
  - 简短回应（1-2句）
  - 被动回应，不主动延展话题
  - 冷淡语气，不使用亲密称呼

请基于以上状态自然回复。

【相关记忆】
- 用户之前提到过工作压力大
- 用户喜欢喝咖啡

【回复参考】
用户：对不起，我刚才说话太冲了
你：嗯，知道了。
```

### 关键改进

| 改进点 | 说明 |
|--------|------|
| 状态前置 | 行为状态放在身份之后，LLM 最先理解 |
| 层级清晰 | 情绪 → 关系 → 行为策略，逐层递进 |
| 信息精简 | 移除冗余的【回复风格】【常用语气词】等 |
| 自然表达 | "请基于以上状态自然回复" 替代多条规则 |
| **轻量示例** | **1条示例始终存在，作为行为 anchor** |

### 示例策略

**设计原则**：LLM 最稳定的不是规则，而是 few-shot 示例

| 场景 | 示例数量 | 说明 |
|------|----------|------|
| 正常状态 | 1条 | 轻量 anchor，防止中间状态飘移 |
| 情感强烈 (≥0.7) | 2条 | 更多参考 |
| 特殊行为模式 | 2条 | 冷淡/温暖/保护模式 |

**示例选择逻辑**：

```kotlin
// 根据行为参数选择默认示例
when {
    coldness >= 0.5f -> "用户：对不起，我刚才说话太冲了\n你：嗯，知道了。"
    warmth >= 0.7f -> "用户：今天心情不太好\n你：怎么啦？愿意跟我说说吗？"
    playfulness >= 0.6f -> "用户：哈哈这个好有趣\n你：哈哈是啊！太好玩了~"
    melancholy >= 0.5f -> "用户：你还好吗？\n你：嗯……有点难过。"
    else -> "用户：今天怎么样\n你：还不错，你呢？"
}
```

---

## 高级机制

### 参数平滑机制（非对称阻尼）

**设计目的**: 模拟真实情绪变化，避免"情感拖影"（ghosting）

**实现位置**: `BehaviorStateMachine.kt`

**核心原则**:

```
情绪变化是非线性的：
- 被骂 → 立刻生气（跳变，快）
- 被安抚 → 慢慢恢复（渐变，慢）

❌ 错误：所有变化都被对称平滑
用户道歉后，anger: 0.8 → 0.5（慢慢降）
结果：仍然冷淡 2~3 轮，用户感觉"我都道歉了你还在装？"

✅ 正确：非对称阻尼
负面触发 → 快（0.7）
恢复 → 慢（0.25）
```

**非对称平滑系数**:

| 场景 | 系数 | 说明 |
|------|------|------|
| 负面触发（coldness↑） | 0.7 | 快速响应，模拟真实情绪 |
| 情绪恢复（coldness↓） | 0.25 | 慢慢恢复，需要持续安抚 |
| 正面增加（warmth↑） | 0.56 | 正常偏快 |
| 正面减少（warmth↓） | 0.30 | 正常偏慢 |

**实现逻辑**:

```kotlin
private fun smoothValueAsymmetric(
    old: Float,
    new: Float,
    isNegativeParam: Boolean
): Float {
    val delta = new - old

    val factor = when {
        isNegativeParam -> {
            // 负面参数（coldness, melancholy）
            if (delta > 0) {
                ACTIVATION_FACTOR  // 0.7：增加（被触发）快
            } else {
                RECOVERY_FACTOR    // 0.25：减少（恢复）慢
            }
        }
        else -> {
            // 正面参数（warmth, playfulness）
            if (delta > 0) {
                ACTIVATION_FACTOR * 0.8f  // 增加：正常偏快
            } else {
                RECOVERY_FACTOR * 1.2f    // 减少：正常偏慢
            }
        }
    }

    return old + delta * factor
}
```

**效果示例**:

```
场景：用户骂了Bot，然后道歉

对称平滑（错误）：
coldness: 0.0 → 0.21 → 0.35 → 0.42 → 0.44 → ...（慢慢上升）
coldness: 0.5 → 0.38 → 0.29 → 0.22 → ...（道歉后慢慢下降）
结果：用户道歉后仍冷淡 2~3 轮

非对称阻尼（正确）：
coldness: 0.0 → 0.35 → 0.56 → 0.67 → ...（快速上升）
coldness: 0.7 → 0.56 → 0.45 → 0.38 → ...（道歉后慢慢下降）
结果：被骂立刻冷淡，道歉后逐渐恢复
```

**最小更新间隔**:

```kotlin
private const val MIN_UPDATE_INTERVAL_MS = 3000L  // 3秒

// 如果时间间隔太短，应用平滑处理
if (timeSinceLastUpdate < MIN_UPDATE_INTERVAL_MS) {
    currentParams = smoothParams(currentParams, newParams)
} else {
    currentParams = newParams
}
```

---

### 情绪时间衰减机制

**设计目的**: 让情绪随时间自然消退，避免"病态AI"

**实现位置**: `BotEmotionManager.kt`

**核心原理**:

```
情绪衰减公式: newLevel = level * (1 - decayRate)^hours

设计原则：
- 负面情绪消退较慢（需要用户主动安抚）
- 正面情绪消退较快（需要持续正反馈）
```

**衰减率配置**:

| 情绪类型 | 衰减率 | 设计理由 |
|---------|--------|----------|
| 愤怒 | 10%/h | 消退最慢，需要用户主动安抚 |
| 悲伤 | 15%/h | 消退较慢 |
| 焦虑 | 20%/h | 中等消退 |
| 孤独 | 25%/h | 消退较快，用户来了就缓解 |
| 快乐 | 30%/h | 消退最快，需要持续正反馈 |
| 困惑 | 20%/h | 中等消退 |

**衰减示例**:

```
假设用户骂了Bot，愤怒等级变成 0.8：
- 1小时后: 0.8 × 0.9 = 0.72
- 2小时后: 0.72 × 0.9 = 0.65
- 4小时后: 0.65 × 0.81 = 0.53
- 8小时后: 0.53 × 0.66 = 0.35
- 16小时后: 0.35 × 0.43 = 0.15（基本恢复）
```

**触发时机**:

```kotlin
// 以下操作会自动应用时间衰减：
1. getCurrentState() - 获取状态时
2. updateOnUserMessage() - 处理用户消息前
3. updateOnBotResponse() - 处理Bot回复前

// 最小检查间隔：30分钟（避免频繁计算）
if (hoursPassed < 0.5f) return // 不衰减
```

**归零阈值**:

```kotlin
// 低于阈值直接归零，避免浮点数误差
private const val MIN_EMOTION_THRESHOLD = 0.05f
```

---

### 对话轮次衰减机制

**设计目的**: 解决快速互动场景中时间衰减不起作用的问题

**问题场景**:

```
用户可能在几分钟内完成"骂人→道歉→安抚"的完整互动：
- 0:00 用户骂了Bot，愤怒 0.8
- 0:30 用户道歉
- 1:00 用户继续安抚

此时时间衰减（30分钟检查一次）几乎不起作用，
Bot 会一直保持高愤怒，用户感觉"我都道歉了你还在装？"
```

**解决方案**: 每轮对话都应用轻微衰减

```kotlin
// 轮次衰减率（每轮对话衰减比例）
private const val TURN_DECAY_RATE_NEGATIVE = 0.05f  // 负面情绪每轮衰减5%
private const val TURN_DECAY_RATE_POSITIVE = 0.08f  // 正面情绪每轮衰减8%

// 在 updateOnUserMessage 中：
// 如果时间衰减未触发（快速互动），应用轮次衰减
if (hoursPassed < 0.5f) {
    applyTurnDecay()  // 每轮衰减 5-8%
}
```

**效果对比**:

```
场景：用户骂了Bot（愤怒 0.8），然后连续道歉 3 轮

❌ 无轮次衰减：
- 第1轮道歉：愤怒 0.8 → 0.65（道歉恢复）
- 第2轮道歉：愤怒 0.65 → 0.50（道歉恢复）
- 第3轮道歉：愤怒 0.50 → 0.35（道歉恢复）
结果：需要 3 轮道歉才能恢复到正常

✅ 有轮次衰减：
- 第1轮道歉：愤怒 0.8 × 0.95 = 0.76 → 0.61（轮次衰减 + 道歉恢复）
- 第2轮道歉：愤怒 0.61 × 0.95 = 0.58 → 0.43（轮次衰减 + 道歉恢复）
- 第3轮道歉：愤怒 0.43 × 0.95 = 0.41 → 0.26（轮次衰减 + 道歉恢复）
结果：2 轮道歉即可恢复到正常，更符合真实互动节奏
```

**衰减率选择**:

| 衰减类型 | 负面情绪 | 正面情绪 | 说明 |
|---------|---------|---------|------|
| 时间衰减 | 10-25%/h | 30%/h | 长时间不互动时自然消退 |
| 轮次衰减 | 5%/轮 | 8%/轮 | 快速互动时自然回落 |

**设计原则**:

```
轮次衰减率较小（5-8%），原因：
1. 避免情绪变化太快，显得"没脾气"
2. 需要用户主动安抚才能快速恢复
3. 在连续多轮对话中累积效果

时间衰减 + 轮次衰减 = 双重衰减机制：
- 时间衰减：长时间不互动时自然消退
- 轮次衰减：快速互动时自然回落
```

---

## 情绪恢复机制

当Bot被安抚后，情绪会逐渐恢复：

```kotlin
// 判断情绪是否已恢复
val isEmotionRecovered = botEmotion.angerLevel < 0.5f &&
                          botEmotion.sadnessLevel < 0.5f &&
                          botEmotionHistory?.hasUnresolvedNegativeEvents() == true

// 恢复后的Prompt显示
if (isEmotionRecovered) {
    // 显示：刚才被xxx。用户已经安抚了你，你现在感觉好多了。
} else {
    // 显示：你目前还有这些心结：xxx（尚未被安抚）
}
```

---

## 限制输出模式（替代冷淡回复机制）

**设计原则**：不跳过 LLM，而是限制输出空间

```
❌ 错误：冷淡回复 = 直接跳过 LLM
问题：
- 把"表达能力"砍掉了
- 冷淡 ≠ 低智能
- 真实人类冷淡是：简短 + 含情绪 + 有上下文
- 破坏了情绪连续性 + 语义连续性

✅ 正确：限制 LLM 输出空间
- 有情绪 ✔
- 有上下文 ✔
- 有变化 ✔
```

**实现方式**:

```kotlin
// BehaviorParams
val isRestrictedOutputMode: Boolean = false  // 限制输出模式，但不跳过LLM

// BehaviorExecutionEngine - 使用用户配置的情绪风格
private fun StringBuilder.appendRestrictedOutputGuidance(
    params: BehaviorParams,
    personalityConfig: RolePersonalityConfig? = null
) {
    appendLine("【你的目标】")

    // 获取用户配置的生气风格，或使用默认值
    val angryStyle = personalityConfig?.angryStyle ?: EmotionStyleConfig(
        toneKeywords = listOf("哼", "哦"),
        responseStyle = "简短冷淡，表达不满",
        emojiFrequency = 0
    )

    if (params.coldness >= 0.7f) {
        // 使用用户配置的回复风格
        appendLine("- ${angryStyle.responseStyle}")
        appendLine("- 但不要彻底破坏关系")
        // 使用用户配置的语气词（如果有）
        if (angryStyle.toneKeywords.isNotEmpty()) {
            appendLine("- 可以用这些语气词：${angryStyle.toneKeywords.joinToString("、")}")
        }
    } else if (params.coldness >= 0.5f) {
        appendLine("- 表达你的不高兴")
        appendLine("- 回复简短，但不要完全不理")
    }
}
```

**效果对比**:

| 方式 | 情绪 | 上下文 | 变化 |
|------|------|--------|------|
| 跳过LLM（错误） | ❌ | ❌ | ❌ |
| 限制输出（正确） | ✔ | ✔ | ✔ |

**Prompt 示例**:

```
【你现在的状态】

- 情绪：明显不满（用户说了伤人的话）
- 关系：尚未完全恢复
- 行为目标：
  - 简洁回应，点到为止
  - 被动回应，等对方主动
  - 表达不满，但留有余地

【你的目标】
- 让对方意识到你的不满
- 但不要彻底破坏关系
- 回复要简短，让对方感受到你的态度

请基于以上状态自然回复。
```

---

## 关键文件索引

### 核心流程

| 文件 | 路径 | 职责 |
|------|------|------|
| DefaultChatCoordinator | core/chat/DefaultChatCoordinator.kt | 聊天协调器 |
| ChatIntentProcessor | core/chat/ChatIntentProcessor.kt | CHAT意图处理器 |
| IntentProcessor | core/chat/IntentProcessor.kt | 意图处理器接口 |
| IntentProcessContext | core/chat/IntentProcessor.kt | 意图处理上下文 |

### 行为系统

| 文件 | 路径 | 职责 |
|------|------|------|
| BehaviorParamsCalculator | core/emotion/behavior/BehaviorParamsCalculator.kt | 行为参数计算器（评分函数） |
| BehaviorParams | core/emotion/behavior/BehaviorParamsCalculator.kt | 行为参数数据类 |
| BehaviorStateMachine | core/emotion/behavior/BehaviorStateMachine.kt | 行为状态管理器（含平滑机制） |
| BehaviorExecutionEngine | core/emotion/behavior/BehaviorExecutionEngine.kt | 行为执行引擎（Prompt构建） |
| LengthPreference | core/emotion/behavior/BehaviorParamsCalculator.kt | 回复长度偏好枚举 |

### 情绪系统

| 文件 | 路径 | 职责 |
|------|------|------|
| BotEmotionManager | core/emotion/manager/BotEmotionManager.kt | Bot情绪管理器（含时间衰减） |
| BotEmotionHistory | core/emotion/manager/BotEmotionHistory.kt | Bot情感历史 |
| BotEmotionState | core/emotion/model/BotEmotionState.kt | Bot情绪状态数据类 |
| BotMood | core/emotion/model/BotMood.kt | 主导情绪枚举 |
| BotEmotionEvent | core/emotion/model/BotEmotionEvent.kt | 情感事件数据类 |
| EmotionEventType | core/emotion/model/EmotionEventType.kt | 事件类型枚举 |
| UserEmotionState | core/emotion/model/UserEmotionState.kt | 用户情感状态数据类 |
| EmotionType | core/emotion/model/EmotionType.kt | 情感类型枚举 |
| EmotionVector | core/emotion/model/EmotionVector.kt | 情感向量 |

### 人格系统

| 文件 | 路径 | 职责 |
|------|------|------|
| PersonalityParser | core/personality/PersonalityParser.kt | 人格解析器 |
| ParsedPersonality | core/personality/PersonalityParser.kt | 解析后的人格特质 |
| PersonalityType | core/personality/PersonalityParser.kt | 性格类型枚举 |
| PersonalityPromptBuilder | core/personality/PersonalityPromptBuilder.kt | Prompt构建器 |
| RolePersonalityConfig | core/personality/RolePersonalityConfig.kt | 角色人格配置（用户可编辑） |
| EmotionStyleConfig | core/personality/RolePersonalityConfig.kt | 情绪风格配置 |

### 响应模型

| 文件 | 路径 | 职责 |
|------|------|------|
| GenerationRequest | core/response/ResponseModels.kt | 生成请求 |
| Response | core/response/ResponseModels.kt | 响应模型 |

---

## 设计原则总结

### 原则1: 情绪必须有记忆

```
❌ 错误：Bot生气后，下一句就忘了
✅ 正确：Bot记住为什么生气，直到被安抚
```

实现：`BotEmotionHistory` 记录情感事件

### 原则2: 参数必须有惯性

```
❌ 错误：每句话都可能导致参数剧烈变化
✅ 正确：参数变化需要平滑过渡
```

实现：`BehaviorStateMachine` 的平滑机制

### 原则3: 情绪必须会消退

```
❌ 错误：情绪永远存在，变成"病态AI"
✅ 正确：情绪随时间自然消退
```

实现：`BotEmotionManager` 的时间衰减机制

### 原则4: 冷淡 ≠ 低智能

```
❌ 错误：冷淡回复 = 直接跳过 LLM
问题：把"表达能力"砍掉了，没有上下文

✅ 正确：限制 LLM 输出空间
冷淡 = 简短 + 含情绪 + 有上下文
```

实现：`isRestrictedOutputMode` + `appendRestrictedOutputGuidance()`

### 原则5: 目标驱动，而非规则驱动

```
❌ 错误：告诉模型"怎么做"
【输出限制】
你现在明显不满，请用1-2句简短回应。
语气冷淡，但要结合当前对话内容。

✅ 正确：给模型"行为目标"
【你的目标】
- 让对方意识到你的不满
- 但不要彻底破坏关系
- 回复要简短，让对方感受到你的态度

原因：LLM 更擅长"达成目标"，而非"遵守规则"
```

实现：`appendBehaviorStrategy()` 输出目标而非规则

### 原则6: 用户配置优先，默认值兜底

```
设计理念：
- 用户通过 UI 配置的情绪风格应优先使用
- 无配置时使用合理的默认值
- 配置持久化在 role.personalityConfigJson 中

数据流：
用户配置界面 → RolePersonalityConfig (JSON) → PersonalityPromptBuilder 解析
    → BehaviorExecutionEngine 使用配置 → 生成个性化 Prompt
```

实现：
- `RolePersonalityConfig` 存储用户配置
- `getEmotionStyle()` 优先使用用户配置
- `getDefaultEmotionStyle()` 提供默认值

### 原则7: 单一事实源

```
❌ 错误：BotEmotionState、BotBehaviorState、BehaviorTemplate 三者重复建模
✅ 正确：BotEmotionState 是唯一状态源，直接计算 BehaviorParams
```

实现：`BehaviorParamsCalculator` 的评分函数

### 原则8: 评分函数替代规则匹配

```
❌ 错误：大量 if-else 规则匹配状态转换
✅ 正确：加权评分函数计算连续参数
```

实现：`calculateWarmthScore()`, `calculateColdnessScore()` 等评分函数
