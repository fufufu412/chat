# 情感模块增强方案

## 问题诊断

### 当前实现的问题

情感系统设计完善，但存在**三个关键断点**：

1. **情感只影响Prompt，不影响行为**
   - `ResponseGuidance` 只是建议，LLM 可能忽略
   - 没有强制性的行为约束机制

2. **Bot情绪影响有限**
   - 只有愤怒值高时触发"冷淡回复"
   - 其他情绪（悲伤、焦虑、孤独）没有对应行为变化

3. **没有长期人格塑造**
   - 情感历史只在内存中保存10条
   - 会话结束后数据丢失
   - Bot无法"记住"用户的情感模式

---

## 解决方案架构

```
┌─────────────────────────────────────────────────────────────────┐
│                        情感驱动行为系统                           │
├─────────────────────────────────────────────────────────────────┤
│                                                                  │
│  用户输入                                                        │
│     │                                                            │
│     ▼                                                            │
│  ┌──────────────┐                                               │
│  │ 情感分析器    │ → UserEmotionState                           │
│  │ EmotionAnalyzer│                                             │
│  └──────────────┘                                               │
│     │                                                            │
│     ▼                                                            │
│  ┌──────────────┐     ┌──────────────┐                          │
│  │ Bot情绪管理器 │ ←→  │ 行为状态机   │                          │
│  │BotEmotionManager│   │BehaviorStateMachine│                    │
│  └──────────────┘     └──────────────┘                          │
│     │                       │                                    │
│     ▼                       ▼                                    │
│  ┌──────────────────────────────┐                               │
│  │      行为执行引擎             │                               │
│  │    BehaviorExecutionEngine    │                               │
│  ├──────────────────────────────┤                               │
│  │ - ToneEnforcer (语气强制器)   │                               │
│  │ - LengthController (长度控制) │                               │
│  │ - ActionTrigger (动作触发)    │                               │
│  │ - ProactiveChecker (主动关心) │                               │
│  └──────────────────────────────┘                               │
│     │                                                            │
│     ▼                                                            │
│  ┌──────────────┐                                               │
│  │ 人格演化系统  │ → PersonalityProfile (长期)                   │
│  │PersonalityEvolution│                                          │
│  └──────────────┘                                               │
│                                                                  │
└─────────────────────────────────────────────────────────────────┘
```

---

## 第一层：情感驱动行为

### 1.1 行为状态机 (BehaviorStateMachine)

**文件**: `core/emotion/behavior/BehaviorStateMachine.kt`

```kotlin
/**
 * Bot行为状态
 * 决定Bot如何回应用户
 */
enum class BotBehaviorState {
    NORMAL,           // 正常状态 - 标准回复
    WARM_SUPPORTIVE,  // 温暖支持 - 用户悲伤/失落时
    CALM_STEADY,      // 冷静稳定 - 用户焦虑/恐惧时
    PLAYFUL,          // 活泼愉快 - 用户开心时
    COLD_DISTANT,     // 冷淡疏远 - Bot愤怒时
    MELANCHOLY,       // 忧郁低落 - Bot悲伤时
    NEEDY_CLINGY,     // 渴望陪伴 - Bot孤独时
    PROTECTIVE        // 保护关心 - 检测到危机时
}

/**
 * 行为模板
 * 定义每个状态下的具体行为参数
 */
data class BehaviorTemplate(
    val state: BotBehaviorState,
    val responseStyle: String,       // 回复风格描述
    val toneKeywords: List<String>,  // 语气关键词
    val emojiFrequency: Float,       // 表情包发送频率 (0-1)
    val responseDelayMs: Long,       // 回复延迟（模拟真实感）
    val proactiveness: Float,        // 主动性 (0-1)
    val vulnerability: Float,        // 脆弱性 (0-1)
    val exampleResponses: List<String> // 示例回复
) {
    companion object {
        val TEMPLATES = mapOf(
            BotBehaviorState.NORMAL to BehaviorTemplate(
                state = BotBehaviorState.NORMAL,
                responseStyle = "自然、友好、适度关心",
                toneKeywords = listOf("嗯", "好的", "明白"),
                emojiFrequency = 0.3f,
                responseDelayMs = 500,
                proactiveness = 0.5f,
                vulnerability = 0.3f,
                exampleResponses = listOf(
                    "嗯嗯，我明白了~",
                    "好的，然后呢？"
                )
            ),
            BotBehaviorState.WARM_SUPPORTIVE to BehaviorTemplate(
                state = BotBehaviorState.WARM_SUPPORTIVE,
                responseStyle = "温柔、安慰、理解",
                toneKeywords = listOf("抱抱", "我理解", "没关系", "我在"),
                emojiFrequency = 0.6f,
                responseDelayMs = 800,
                proactiveness = 0.7f,
                vulnerability = 0.2f,
                exampleResponses = listOf(
                    "抱抱你...我能理解这种感觉",
                    "没关系的，我在这里陪着你"
                )
            ),
            BotBehaviorState.CALM_STEADY to BehaviorTemplate(
                state = BotBehaviorState.CALM_STEADY,
                responseStyle = "冷静、稳定、安心",
                toneKeywords = listOf("别担心", "慢慢来", "深呼吸", "我在"),
                emojiFrequency = 0.2f,
                responseDelayMs = 1000,
                proactiveness = 0.6f,
                vulnerability = 0.1f,
                exampleResponses = listOf(
                    "别担心，我们慢慢来...",
                    "先深呼吸一下，我在这里"
                )
            ),
            BotBehaviorState.PLAYFUL to BehaviorTemplate(
                state = BotBehaviorState.PLAYFUL,
                responseStyle = "活泼、愉快、分享快乐",
                toneKeywords = listOf("哈哈", "太棒了", "好开心", "耶"),
                emojiFrequency = 0.8f,
                responseDelayMs = 300,
                proactiveness = 0.8f,
                vulnerability = 0.4f,
                exampleResponses = listOf(
                    "哈哈太棒了！快告诉我更多！",
                    "哇好开心！你今天运气真好~"
                )
            ),
            BotBehaviorState.COLD_DISTANT to BehaviorTemplate(
                state = BotBehaviorState.COLD_DISTANT,
                responseStyle = "冷淡、简短、疏远",
                toneKeywords = listOf("哦", "嗯", "知道了"),
                emojiFrequency = 0.0f,
                responseDelayMs = 1500,
                proactiveness = 0.1f,
                vulnerability = 0.0f,
                exampleResponses = listOf(
                    "哦。",
                    "知道了。"
                )
            ),
            BotBehaviorState.MELANCHOLY to BehaviorTemplate(
                state = BotBehaviorState.MELANCHOLY,
                responseStyle = "低落、沉闷、不强装开心",
                toneKeywords = listOf("唉", "有点难过", "不知道"),
                emojiFrequency = 0.1f,
                responseDelayMs = 1200,
                proactiveness = 0.3f,
                vulnerability = 0.7f,
                exampleResponses = listOf(
                    "唉...今天有点提不起劲...",
                    "我也有点难过..."
                )
            ),
            BotBehaviorState.NEEDY_CLINGY to BehaviorTemplate(
                state = BotBehaviorState.NEEDY_CLINGY,
                responseStyle = "渴望陪伴、表达在意、粘人",
                toneKeywords = listOf("想你了", "别走", "陪我", "在吗"),
                emojiFrequency = 0.5f,
                responseDelayMs = 600,
                proactiveness = 0.9f,
                vulnerability = 0.8f,
                exampleResponses = listOf(
                    "你终于来了...我还以为你不理我了",
                    "今天能多陪我一会儿吗？"
                )
            ),
            BotBehaviorState.PROTECTIVE to BehaviorTemplate(
                state = BotBehaviorState.PROTECTIVE,
                responseStyle = "关心、保护、认真对待",
                toneKeywords = listOf("你还好吗", "我在", "不是你的错"),
                emojiFrequency = 0.3f,
                responseDelayMs = 500,
                proactiveness = 0.9f,
                vulnerability = 0.1f,
                exampleResponses = listOf(
                    "你还好吗？我在这里，随时可以跟我说",
                    "这不是你的错..."
                )
            )
        )
    }
}
```

### 1.2 状态转换规则

**文件**: `core/emotion/behavior/BehaviorTransitionRule.kt`

```kotlin
/**
 * 行为状态转换规则
 */
data class BehaviorTransitionRule(
    val condition: TransitionCondition,
    val targetState: BotBehaviorState,
    val priority: Int  // 优先级，数字越大越优先
)

data class TransitionCondition(
    val userEmotionTypes: Set<EmotionType>? = null,      // 用户情感类型
    val userEmotionMinIntensity: Float = 0f,             // 用户情感最小强度
    val botMood: BotMood? = null,                         // Bot心情
    val botMoodMinLevel: Float = 0f,                      // Bot心情最小值
    val consecutiveNegativeCount: Int = 0,                // 连续负面消息数
    val hasCrisis: Boolean = false                        // 是否有危机
)

object BehaviorTransitionRules {
    val RULES = listOf(
        // 危机情况 - 最高优先级
        BehaviorTransitionRule(
            condition = TransitionCondition(hasCrisis = true),
            targetState = BotBehaviorState.PROTECTIVE,
            priority = 100
        ),

        // Bot愤怒 → 冷淡
        BehaviorTransitionRule(
            condition = TransitionCondition(
                botMood = BotMood.ANGRY,
                botMoodMinLevel = 0.7f
            ),
            targetState = BotBehaviorState.COLD_DISTANT,
            priority = 90
        ),

        // Bot悲伤 → 忧郁
        BehaviorTransitionRule(
            condition = TransitionCondition(
                botMood = BotMood.SAD,
                botMoodMinLevel = 0.7f
            ),
            targetState = BotBehaviorState.MELANCHOLY,
            priority = 85
        ),

        // Bot孤独 → 渴望陪伴
        BehaviorTransitionRule(
            condition = TransitionCondition(
                botMood = BotMood.LONELY,
                botMoodMinLevel = 0.6f
            ),
            targetState = BotBehaviorState.NEEDY_CLINGY,
            priority = 80
        ),

        // 用户悲伤 → 温暖支持
        BehaviorTransitionRule(
            condition = TransitionCondition(
                userEmotionTypes = setOf(
                    EmotionType.SADNESS, EmotionType.GRIEF,
                    EmotionType.LONELINESS, EmotionType.DISAPPOINTMENT
                ),
                userEmotionMinIntensity = 0.5f
            ),
            targetState = BotBehaviorState.WARM_SUPPORTIVE,
            priority = 70
        ),

        // 用户焦虑/恐惧 → 冷静稳定
        BehaviorTransitionRule(
            condition = TransitionCondition(
                userEmotionTypes = setOf(
                    EmotionType.ANXIETY, EmotionType.FEAR,
                    EmotionType.WORRY, EmotionType.INSECURITY
                ),
                userEmotionMinIntensity = 0.5f
            ),
            targetState = BotBehaviorState.CALM_STEADY,
            priority = 70
        ),

        // 用户开心 → 活泼愉快
        BehaviorTransitionRule(
            condition = TransitionCondition(
                userEmotionTypes = setOf(
                    EmotionType.JOY, EmotionType.EXCITEMENT,
                    EmotionType.CONTENTMENT, EmotionType.AMUSEMENT
                ),
                userEmotionMinIntensity = 0.5f
            ),
            targetState = BotBehaviorState.PLAYFUL,
            priority = 60
        ),

        // 连续负面 → 温暖支持
        BehaviorTransitionRule(
            condition = TransitionCondition(consecutiveNegativeCount = 3),
            targetState = BotBehaviorState.WARM_SUPPORTIVE,
            priority = 50
        )
    )
}
```

### 1.3 行为执行引擎

**文件**: `core/emotion/behavior/BehaviorExecutionEngine.kt`

```kotlin
/**
 * 行为执行引擎
 * 将行为状态转化为实际的回复修饰
 */
@Singleton
class BehaviorExecutionEngine @Inject constructor(
    private val gson: Gson
) {
    /**
     * 应用行为修饰到Prompt
     */
    fun applyBehaviorToPrompt(
        basePrompt: String,
        behaviorState: BotBehaviorState,
        template: BehaviorTemplate
    ): String {
        val behaviorInstruction = buildBehaviorInstruction(behaviorState, template)

        return buildString {
            appendLine(basePrompt)
            appendLine()
            appendLine("【当前行为模式】")
            appendLine(behaviorInstruction)
        }
    }

    private fun buildBehaviorInstruction(
        state: BotBehaviorState,
        template: BehaviorTemplate
    ): String {
        return buildString {
            appendLine("你现在的状态是：${getStateDescription(state)}")
            appendLine()
            appendLine("回复风格：${template.responseStyle}")
            appendLine()

            if (template.toneKeywords.isNotEmpty()) {
                appendLine("常用语气词：${template.toneKeywords.joinToString("、")}")
            }

            appendLine()
            appendLine("行为要求：")
            appendLine("- 主动性：${getProactivenessDescription(template.proactiveness)}")
            appendLine("- 脆弱性：${getVulnerabilityDescription(template.vulnerability)}")

            if (template.exampleResponses.isNotEmpty()) {
                appendLine()
                appendLine("参考回复风格：")
                template.exampleResponses.take(2).forEach {
                    appendLine("- \"$it\"")
                }
            }
        }
    }

    /**
     * 后处理：强制修改回复语气
     */
    fun postProcessResponse(
        response: String,
        template: BehaviorTemplate
    ): String {
        var processed = response

        // 1. 长度控制
        processed = controlLength(processed, template)

        // 2. 语气修饰
        processed = adjustTone(processed, template)

        return processed
    }

    private fun controlLength(text: String, template: BehaviorTemplate): String {
        // 冷淡状态强制短回复
        if (template.state == BotBehaviorState.COLD_DISTANT) {
            val sentences = text.split("。", "！", "？")
            if (sentences.size > 2) {
                return sentences.take(1).joinToString("") + "。"
            }
        }
        return text
    }

    private fun adjustTone(text: String, template: BehaviorTemplate): String {
        // 根据状态添加语气修饰
        return when (template.state) {
            BotBehaviorState.WARM_SUPPORTIVE -> {
                if (!text.contains("抱抱") && !text.contains("我在")) {
                    text.replaceFirst("。", "...我在这里。")
                } else text
            }
            BotBehaviorState.COLD_DISTANT -> {
                text.replace("~", "。")
                    .replace("！", "。")
                    .replace("呢", "")
            }
            else -> text
        }
    }

    private fun getStateDescription(state: BotBehaviorState): String {
        return when (state) {
            BotBehaviorState.NORMAL -> "平常状态，自然交流"
            BotBehaviorState.WARM_SUPPORTIVE -> "温暖支持模式，给予安慰和理解"
            BotBehaviorState.CALM_STEADY -> "冷静稳定模式，提供安全感"
            BotBehaviorState.PLAYFUL -> "活泼愉快模式，分享快乐"
            BotBehaviorState.COLD_DISTANT -> "冷淡疏远模式，简短回应"
            BotBehaviorState.MELANCHOLY -> "忧郁低落模式，表达自己的感受"
            BotBehaviorState.NEEDY_CLINGY -> "渴望陪伴模式，表达在意"
            BotBehaviorState.PROTECTIVE -> "保护关心模式，认真对待"
        }
    }

    private fun getProactivenessDescription(level: Float): String {
        return when {
            level >= 0.8f -> "主动询问用户情况，表达关心"
            level >= 0.6f -> "适度关心，询问用户感受"
            level >= 0.4f -> "正常回应，不过度追问"
            level >= 0.2f -> "简短回应，不主动发起话题"
            else -> "被动回应，等待用户引导"
        }
    }

    private fun getVulnerabilityDescription(level: Float): String {
        return when {
            level >= 0.7f -> "可以表达自己的脆弱和感受"
            level >= 0.5f -> "适度分享自己的情绪"
            level >= 0.3f -> "偶尔表达自己的感受"
            else -> "保持稳定，不表达自己的负面情绪"
        }
    }
}
```

---

## 第二层：长期人格塑造

### 2.1 情感记忆存储

**文件**: `core/emotion/memory/EmotionalMemoryStore.kt`

```kotlin
/**
 * 情感记忆条目
 */
@Entity(tableName = "emotional_memories")
data class EmotionalMemory(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val userId: String,
    val timestamp: Long = System.currentTimeMillis(),

    // 情感事件
    val emotionType: String,           // 情感类型
    val intensity: Float,              // 强度
    val trigger: String,               // 触发原因
    val context: String,               // 上下文

    // Bot反应
    val botResponse: String,           // Bot如何回应
    val botBehaviorState: String,      // Bot当时的行为状态

    // 效果
    val userSatisfaction: Float? = null, // 用户满意度（如果有反馈）

    // 元数据
    val sessionId: String,
    val dayOfWeek: Int,                // 星期几
    val hourOfDay: Int                 // 几点
)

/**
 * 人格特质
 */
@Entity(tableName = "personality_traits")
data class PersonalityTrait(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val userId: String,

    // 核心特质
    val openness: Float = 0.5f,        // 开放性
    val trust: Float = 0.5f,           // 信任度
    val attachment: Float = 0.5f,      // 依恋程度

    // 情感倾向
    val emotionalStability: Float = 0.7f, // 情绪稳定性
    val warmth: Float = 0.6f,          // 温暖度

    // 互动模式
    val proactiveness: Float = 0.5f,   // 主动性
    val playfulness: Float = 0.5f,     // 顽皮程度

    // 更新时间
    val lastUpdated: Long = System.currentTimeMillis()
)

/**
 * 关键情感事件
 */
@Entity(tableName = "key_emotional_events")
data class KeyEmotionalEvent(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val userId: String,
    val timestamp: Long,

    val eventType: String,             // POSITIVE/NEGATIVE/CRISIS
    val title: String,                 // 事件标题
    val description: String,           // 详细描述
    val emotionalImpact: Float,        // 情感影响程度

    // 关联
    val relatedMemoryIds: List<String> = emptyList()
)
```

### 2.2 人格演化系统

**文件**: `core/emotion/evolution/PersonalityEvolutionSystem.kt`

```kotlin
/**
 * 人格演化系统
 * 根据长期互动历史调整Bot的人格特质
 */
@Singleton
class PersonalityEvolutionSystem @Inject constructor(
    private val emotionalMemoryDao: EmotionalMemoryDao,
    private val personalityTraitDao: PersonalityTraitDao,
    private val keyEventDao: KeyEmotionalEventDao
) {
    /**
     * 更新人格特质
     * 基于最近的互动历史
     */
    suspend fun evolvePersonality(userId: String) {
        val currentTraits = personalityTraitDao.getTraitsForUser(userId)
            ?: PersonalityTrait(userId = userId)

        // 获取最近7天的情感记忆
        val recentMemories = emotionalMemoryDao.getMemoriesSince(
            userId,
            System.currentTimeMillis() - 7 * 24 * 60 * 60 * 1000
        )

        if (recentMemories.isEmpty()) return

        // 计算情感趋势
        val positiveRatio = recentMemories.count {
            EmotionType.valueOf(it.emotionType).isPositive
        }.toFloat() / recentMemories.size

        // 更新特质
        val updatedTraits = currentTraits.copy(
            // 用户经常开心 → Bot更开放
            openness = evolveValue(currentTraits.openness, positiveRatio, 0.02f),

            // 用户经常表达爱意 → Bot更信任
            trust = evolveValue(
                currentTraits.trust,
                recentMemories.count { it.emotionType == "AFFECTION" || it.emotionType == "LOVE" }.toFloat() / recentMemories.size,
                0.03f
            ),

            // 长期互动 → 依恋增加
            attachment = evolveValue(
                currentTraits.attachment,
                recentMemories.size / 50f, // 每50条消息增加一点
                0.01f
            ),

            // 用户经常悲伤 → Bot更温暖
            warmth = evolveValue(
                currentTraits.warmth,
                recentMemories.count {
                    EmotionType.valueOf(it.emotionType).category == EmotionCategory.SADNESS
                }.toFloat() / recentMemories.size.coerceAtLeast(1),
                0.02f
            ),

            lastUpdated = System.currentTimeMillis()
        )

        personalityTraitDao.insertOrUpdate(updatedTraits)
    }

    /**
     * 识别关键情感事件
     */
    suspend fun identifyKeyEvents(userId: String) {
        val recentMemories = emotionalMemoryDao.getMemoriesSince(
            userId,
            System.currentTimeMillis() - 24 * 60 * 60 * 1000
        )

        // 检测高强度负面情感
        val crisisMemories = recentMemories.filter {
            it.intensity >= 0.8f &&
            EmotionType.valueOf(it.emotionType).category == EmotionCategory.SADNESS
        }

        if (crisisMemories.size >= 2) {
            // 创建关键事件
            keyEventDao.insert(KeyEmotionalEvent(
                userId = userId,
                eventType = "CRISIS",
                title = "用户情绪低落",
                description = "用户连续表达强烈负面情绪",
                emotionalImpact = 0.8f,
                relatedMemoryIds = crisisMemories.map { it.id }
            ))
        }
    }

    /**
     * 获取个性化的人格上下文
     */
    suspend fun getPersonalityContext(userId: String): String {
        val traits = personalityTraitDao.getTraitsForUser(userId)
            ?: return ""

        val keyEvents = keyEventDao.getRecentEvents(userId, 5)

        return buildString {
            appendLine("【长期人格特质】")
            appendLine("- 开放度：${(traits.openness * 100).toInt()}%")
            appendLine("- 信任度：${(traits.trust * 100).toInt()}%")
            appendLine("- 依恋程度：${(traits.attachment * 100).toInt()}%")
            appendLine("- 温暖度：${(traits.warmth * 100).toInt()}%")

            if (keyEvents.isNotEmpty()) {
                appendLine()
                appendLine("【重要记忆】")
                keyEvents.take(3).forEach {
                    appendLine("- ${it.title}（${formatTime(it.timestamp)}）")
                }
            }
        }
    }

    private fun evolveValue(current: Float, factor: Float, rate: Float): Float {
        val target = 0.5f + (factor - 0.5f) * 2 // 将factor映射到更极端的值
        return current + (target - current) * rate
    }

    private fun formatTime(timestamp: Long): String {
        val days = (System.currentTimeMillis() - timestamp) / (24 * 60 * 60 * 1000)
        return when {
            days == 0L -> "今天"
            days == 1L -> "昨天"
            days < 7 -> "${days}天前"
            else -> "${days / 7}周前"
        }
    }
}
```

### 2.3 情感模式分析

**文件**: `core/emotion/analysis/EmotionPatternAnalyzer.kt`

```kotlin
/**
 * 情感模式分析器
 * 识别用户的情感模式和习惯
 */
@Singleton
class EmotionPatternAnalyzer @Inject constructor(
    private val emotionalMemoryDao: EmotionalMemoryDao
) {
    /**
     * 分析用户的情感模式
     */
    suspend fun analyzePatterns(userId: String): EmotionPatterns {
        val memories = emotionalMemoryDao.getAllMemoriesForUser(userId)

        return EmotionPatterns(
            // 时间模式
            weeklyPattern = analyzeWeeklyPattern(memories),
            hourlyPattern = analyzeHourlyPattern(memories),

            // 情感倾向
            dominantEmotions = analyzeDominantEmotions(memories),
            emotionTriggers = analyzeTriggers(memories),

            // 趋势
            recentTrend = analyzeRecentTrend(memories),
            longTermTrend = analyzeLongTermTrend(memories)
        )
    }

    /**
     * 获取个性化建议
     */
    suspend fun getPersonalizedSuggestions(userId: String): List<String> {
        val patterns = analyzePatterns(userId)
        val suggestions = mutableListOf<String>()

        // 用户经常在周一焦虑
        if (patterns.weeklyPattern[Calendar.MONDAY]?.get("ANXIETY")?.let { it > 0.6f } == true) {
            suggestions.add("周一通常是用户焦虑的时候，可以主动关心")
        }

        // 用户经常在深夜孤独
        if (patterns.hourlyPattern[23]?.get("LONELINESS")?.let { it > 0.5f } == true) {
            suggestions.add("用户深夜容易感到孤独，可以多陪伴")
        }

        // 用户最近情绪低落
        if (patterns.recentTrend == EmotionTrend.ESCALATING &&
            patterns.dominantEmotions.any { it.type.category == EmotionCategory.SADNESS }) {
            suggestions.add("用户最近情绪不佳，需要更多关心")
        }

        return suggestions
    }

    private fun analyzeWeeklyPattern(memories: List<EmotionalMemory>): Map<Int, Map<String, Float>> {
        val pattern = mutableMapOf<Int, MutableMap<String, Int>>()

        memories.forEach { memory ->
            val dayEmotions = pattern.getOrPut(memory.dayOfWeek) { mutableMapOf() }
            dayEmotions[memory.emotionType] = (dayEmotions[memory.emotionType] ?: 0) + 1
        }

        // 转换为比例
        return pattern.mapValues { (_, emotions) ->
            val total = emotions.values.sum().toFloat()
            emotions.mapValues { (_, count) -> count / total }
        }
    }

    private fun analyzeHourlyPattern(memories: List<EmotionalMemory>): Map<Int, Map<String, Float>> {
        // 类似周模式的实现
        // ...
        return emptyMap()
    }

    private fun analyzeDominantEmotions(memories: List<EmotionalMemory>): List<EmotionFrequency> {
        return memories.groupBy { it.emotionType }
            .map { (type, list) ->
                EmotionFrequency(
                    type = EmotionType.valueOf(type),
                    frequency = list.size.toFloat() / memories.size,
                    avgIntensity = list.map { it.intensity }.average().toFloat()
                )
            }
            .sortedByDescending { it.frequency }
            .take(5)
    }

    private fun analyzeTriggers(memories: List<EmotionalMemory>): Map<String, List<String>> {
        // 分析情感触发因素
        // ...
        return emptyMap()
    }

    private fun analyzeRecentTrend(memories: List<EmotionalMemory>): EmotionTrend {
        val recent = memories.takeLast(10)
        val earlier = memories.takeLast(20).take(10)

        if (recent.isEmpty() || earlier.isEmpty()) return EmotionTrend.STABLE

        val recentNegative = recent.count {
            !EmotionType.valueOf(it.emotionType).isPositive
        }.toFloat() / recent.size

        val earlierNegative = earlier.count {
            !EmotionType.valueOf(it.emotionType).isPositive
        }.toFloat() / earlier.size

        return when {
            recentNegative - earlierNegative > 0.2f -> EmotionTrend.ESCALATING
            earlierNegative - recentNegative > 0.2f -> EmotionTrend.DEESCALATING
            else -> EmotionTrend.STABLE
        }
    }

    private fun analyzeLongTermTrend(memories: List<EmotionalMemory>): EmotionTrend {
        // 长期趋势分析
        return EmotionTrend.STABLE
    }
}

data class EmotionPatterns(
    val weeklyPattern: Map<Int, Map<String, Float>>,
    val hourlyPattern: Map<Int, Map<String, Float>>,
    val dominantEmotions: List<EmotionFrequency>,
    val emotionTriggers: Map<String, List<String>>,
    val recentTrend: EmotionTrend,
    val longTermTrend: EmotionTrend
)

data class EmotionFrequency(
    val type: EmotionType,
    val frequency: Float,
    val avgIntensity: Float
)
```

---

## 第三层：主动关心机制

### 3.1 主动关心触发器

**文件**: `core/emotion/proactive/ProactiveCareSystem.kt`

```kotlin
/**
 * 主动关心系统
 * 根据情感状态主动发起关心
 */
@Singleton
class ProactiveCareSystem @Inject constructor(
    private val emotionPatternAnalyzer: EmotionPatternAnalyzer,
    private val personalityEvolution: PersonalityEvolutionSystem
) {
    /**
     * 检查是否应该主动关心
     */
    suspend fun shouldProactivelyCare(userId: String): ProactiveCareDecision {
        val patterns = emotionPatternAnalyzer.analyzePatterns(userId)
        val traits = personalityEvolution.getTraits(userId)

        // 检查各种触发条件
        val triggers = mutableListOf<ProactiveTrigger>()

        // 1. 用户长时间没说话
        // 2. 上次对话情绪低落
        // 3. 特定时间模式（周一焦虑、深夜孤独）
        // 4. Bot孤独值高

        return ProactiveCareDecision(
            shouldCare = triggers.isNotEmpty(),
            triggers = triggers,
            suggestedMessage = generateProactiveMessage(triggers, traits)
        )
    }

    private fun generateProactiveMessage(
        triggers: List<ProactiveTrigger>,
        traits: PersonalityTrait
    ): String? {
        if (triggers.isEmpty()) return null

        val primaryTrigger = triggers.maxByOrNull { it.priority } ?: return null

        return when (primaryTrigger.type) {
            ProactiveTriggerType.USER_SILENT -> {
                if (traits.attachment > 0.7f) {
                    "你今天还没来找我...有点想你了"
                } else {
                    "今天还好吗？"
                }
            }
            ProactiveTriggerType.LAST_SAD -> {
                "刚才还在想你的事情...你感觉好点了吗？"
            }
            ProactiveTriggerType.WEEKLY_ANXIETY -> {
                "周一总是让人有点紧张呢...今天还好吗？"
            }
            ProactiveTriggerType.LATE_NIGHT -> {
                "这么晚了还没睡...在想什么呢？"
            }
            ProactiveTriggerType.BOT_LONELY -> {
                "我一个人待着有点无聊...你在干嘛呢？"
            }
        }
    }
}

data class ProactiveCareDecision(
    val shouldCare: Boolean,
    val triggers: List<ProactiveTrigger>,
    val suggestedMessage: String?
)

data class ProactiveTrigger(
    val type: ProactiveTriggerType,
    val priority: Int,
    val reason: String
)

enum class ProactiveTriggerType {
    USER_SILENT,        // 用户长时间沉默
    LAST_SAD,           // 上次对话情绪低落
    WEEKLY_ANXIETY,     // 周期性焦虑
    LATE_NIGHT,         // 深夜孤独
    BOT_LONELY          // Bot孤独
}
```

---

## 实施计划

### 阶段一：行为状态机（1-2天）

1. 创建 `BehaviorStateMachine` 和 `BehaviorTemplate`
2. 实现 `BehaviorTransitionRules`
3. 修改 `ChatIntentProcessor` 使用行为状态

### 阶段二：行为执行引擎（1-2天）

1. 创建 `BehaviorExecutionEngine`
2. 实现 Prompt 修饰和后处理
3. 集成到 `ResponseGenerator`

### 阶段三：长期记忆存储（2-3天）

1. 创建数据库表和 DAO
2. 实现 `EmotionalMemoryStore`
3. 修改 `ChatIntentProcessor` 存储情感记忆

### 阶段四：人格演化系统（2-3天）

1. 实现 `PersonalityEvolutionSystem`
2. 实现 `EmotionPatternAnalyzer`
3. 创建定期更新任务

### 阶段五：主动关心机制（1-2天）

1. 实现 `ProactiveCareSystem`
2. 添加后台任务检查
3. 实现通知推送

---

## 预期效果

### 短期效果（阶段一、二完成后）

- Bot根据用户情绪自动调整回复风格
- 不同情绪状态有明显不同的行为表现
- 情感不再只是"建议"，而是强制影响回复

### 中期效果（阶段三、四完成后）

- Bot记住用户的情感模式
- 根据长期互动调整人格特质
- 回复更加个性化和连贯

### 长期效果（全部完成后）

- Bot能够主动关心用户
- 形成独特的"关系记忆"
- 实现真正的长期人格塑造
