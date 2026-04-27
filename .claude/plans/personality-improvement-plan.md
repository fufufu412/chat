# 人格系统（Personality）改进方案

## 一、现有问题分析

### 1. 数据模型过于简陋
```kotlin
// 当前 Personality 只有 3 个字段
data class Personality(
    val traits: List<PersonalityTrait>,      // 仅 6 种特质
    val speakingStyle: SpeakingStyle,        // 仅 4 种风格
    val responseLength: ResponseLength       // 仅 3 种长度
)
```

**问题**：
- 缺少背景故事、价值观、兴趣爱好等核心人格要素
- 无法表达复杂的性格组合（如"外冷内热"）
- 缺少动态人格演化能力

### 2. 示例系统单一
```kotlin
// 当前示例硬编码单一角色
private val defaultMikuExamples = listOf(...)  // 只有初音未来
```

**问题**：
- 不支持多角色示例库
- 无持久化机制
- 相关性匹配仅依赖关键词完全匹配

### 3. 情绪关键词映射不完整
```kotlin
// 28 种情绪类型，只有 6 种有映射
private fun getEmotionKeyword(emotion: EmotionType): String {
    return when (emotion) {
        EmotionType.SADNESS, EmotionType.GRIEF -> "难过"
        // ... 其他 22 种返回空字符串
        else -> ""
    }
}
```

---

## 二、改进方案设计

### 阶段一：完善人格数据模型

#### 1.1 扩展 Personality 数据结构

```kotlin
/**
 * 完整人格配置
 */
data class Personality(
    // === 基础属性 ===
    val traits: List<PersonalityTrait> = emptyList(),
    val speakingStyle: SpeakingStyle = SpeakingStyle.FRIENDLY,
    val responseLength: ResponseLength = ResponseLength.MEDIUM,

    // === 新增：核心人格要素 ===
    val background: Background? = null,           // 背景故事
    val values: List<Value> = emptyList(),        // 价值观
    val interests: List<Interest> = emptyList(),  // 兴趣爱好
    val quirks: List<Quirk> = emptyList(),        // 小习惯/怪癖
    val speechPatterns: SpeechPatterns? = null,   // 语言特征
    val emotionalProfile: EmotionalProfile? = null // 情感特征
)

/**
 * 背景故事
 */
data class Background(
    val origin: String = "",           // 来源/出身
    val occupation: String = "",       // 职业
    val history: String = "",          // 历史/经历
    val relationships: List<Relationship> = emptyList()  // 人际关系
)

/**
 * 价值观
 */
data class Value(
    val name: String,                  // 价值观名称
    val description: String,           // 描述
    val priority: Int = 100            // 优先级
)

/**
 * 兴趣爱好
 */
data class Interest(
    val category: String,              // 类别（音乐、游戏、阅读等）
    val items: List<String>,           // 具体项目
    val enthusiasm: Float = 0.5f       // 热情程度 0-1
)

/**
 * 小习惯/怪癖
 */
data class Quirk(
    val trigger: String,               // 触发条件
    val behavior: String,              // 行为表现
    val frequency: Float = 0.5f        // 出现频率 0-1
)

/**
 * 语言特征
 */
data class SpeechPatterns(
    val catchphrases: List<String> = emptyList(),     // 口头禅
    val fillers: List<String> = emptyList(),          // 语气词（嘛、呀、呢）
    val emojiUsage: EmojiUsage = EmojiUsage.MODERATE, // emoji 使用习惯
    val punctuationStyle: PunctuationStyle = PunctuationStyle.CASUAL, // 标点风格
    val formalityLevel: Float = 0.3f,                 // 正式程度 0-1
    val dialectHints: List<String> = emptyList()      // 方言/口音提示
)

/**
 * 情感特征
 */
data class EmotionalProfile(
    val defaultMood: EmotionType = EmotionType.NEUTRAL,  // 默认情绪
    val emotionalRange: Float = 0.7f,                     // 情感波动范围
    val empathyLevel: Float = 0.8f,                       // 共情能力
    val expressiveness: Float = 0.6f,                     // 表达程度
    val emotionalTriggers: List<EmotionalTrigger> = emptyList()  // 情感触发点
)

data class EmotionalTrigger(
    val trigger: String,               // 触发词/场景
    val emotion: EmotionType,          // 触发的情绪
    val intensity: Float = 0.5f        // 强度
)

enum class EmojiUsage { NONE, MINIMAL, MODERATE, FREQUENT }
enum class PunctuationStyle { FORMAL, CASUAL, EXPRESSIVE }
```

#### 1.2 扩展性格特质

```kotlin
enum class PersonalityTrait {
    // === 原有 ===
    CREATIVE, ANALYTICAL, HUMOROUS, SERIOUS, EMPATHETIC, ASSERTIVE,

    // === 新增 ===
    // 社交特质
    OUTGOING,         // 外向
    RESERVED,         // 内敛
    PLAYFUL,          // 顽皮
    GENTLE,           // 温柔

    // 思维特质
    CURIOUS,          // 好奇
    PRACTICAL,        // 务实
    OPTIMISTIC,       // 乐观
    PESSIMISTIC,      // 悲观

    // 情感特质
    SENSITIVE,        // 敏感
    STOIC,            // 坚忍
    PASSIONATE,       // 热情
    CALM,             // 冷静

    // 互动特质
    SUPPORTIVE,       // 支持型
    CHALLENGING,      // 挑战型（喜欢辩论）
    NURTURING,        // 关怀型
    INDEPENDENT       // 独立型
}
```

---

### 阶段二：多角色示例系统

#### 2.1 示例数据持久化

```kotlin
/**
 * 对话示例实体（Room 数据库）
 */
@Entity(tableName = "conversation_examples")
data class ConversationExampleEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val roleId: String,                    // 关联角色
    val userMessage: String,
    val botResponse: String,
    val triggerEmotions: String?,          // JSON: ["SADNESS", "GRIEF"]
    val context: String?,
    val tags: String?,                     // JSON: ["greeting", "casual"]
    val priority: Int = 100,
    val createdAt: Long = System.currentTimeMillis(),
    val source: ExampleSource = ExampleSource.USER_DEFINED
)

enum class ExampleSource {
    BUILTIN,        // 内置
    USER_DEFINED,   // 用户定义
    IMPORTED        // 导入
}
```

#### 2.2 示例管理器重构

```kotlin
@Singleton
class PersonalityExamples @Inject constructor(
    private val exampleDao: ConversationExampleDao,
    private val gson: Gson
) {
    private val exampleCache = mutableMapOf<String, List<ConversationExample>>()

    /**
     * 获取角色示例（支持缓存）
     */
    suspend fun getExamplesForRole(roleId: String): List<ConversationExample> {
        return exampleCache.getOrPut(roleId) {
            exampleDao.getExamplesByRole(roleId).map { it.toModel() }
        }
    }

    /**
     * 智能示例匹配（语义相似度 + 情绪匹配）
     */
    suspend fun findRelevantExamples(
        roleId: String,
        userMessage: String,
        emotion: EmotionType?,
        limit: Int = 3
    ): List<ConversationExample> {
        val roleExamples = getExamplesForRole(roleId)

        return roleExamples
            .map { example ->
                val score = calculateRelevanceScore(userMessage, emotion, example)
                example to score
            }
            .filter { it.second > 0 }
            .sortedByDescending { it.second }
            .take(limit)
            .map { it.first }
    }

    /**
     * 综合相关性计算
     */
    private fun calculateRelevanceScore(
        message: String,
        emotion: EmotionType?,
        example: ConversationExample
    ): Float {
        var score = 0f

        // 1. 情绪匹配（权重 0.4）
        emotion?.let {
            if (example.triggerEmotions.contains(it)) {
                score += 0.4f
            }
        }

        // 2. 关键词匹配（权重 0.3）
        score += keywordMatchScore(message, example) * 0.3f

        // 3. 上下文匹配（权重 0.2）
        score += contextMatchScore(message, example) * 0.2f

        // 4. 优先级加成（权重 0.1）
        score += (100 - example.priority) / 100f * 0.1f

        return score
    }

    /**
     * 关键词匹配（支持同义词）
     */
    private fun keywordMatchScore(message: String, example: ConversationExample): Float {
        val messageLower = message.lowercase()
        val keywords = extractKeywords(example.userMessage)

        var matchCount = 0
        keywords.forEach { keyword ->
            if (messageLower.contains(keyword) || containsSynonym(messageLower, keyword)) {
                matchCount++
            }
        }

        return if (keywords.isEmpty()) 0f else matchCount.toFloat() / keywords.size
    }

    /**
     * 同义词检测
     */
    private fun containsSynonym(message: String, keyword: String): Boolean {
        val synonyms = synonymMap[keyword] ?: return false
        return synonyms.any { message.contains(it) }
    }
}
```

#### 2.3 完整情绪关键词映射

```kotlin
/**
 * 情绪关键词映射（完整覆盖 28 种情绪类型）
 */
private val emotionKeywordMap = mapOf(
    // 负面情绪
    EmotionType.SADNESS to listOf("难过", "伤心", "不开心", "郁闷", "心情不好"),
    EmotionType.GRIEF to listOf("心痛", "悲伤", "难受", "失去", "离开"),
    EmotionType.ANGER to listOf("生气", "愤怒", "气死", "烦死", "恼火"),
    EmotionType.RESENTMENT to listOf("看不惯", "讨厌", "厌恶", "反感"),
    EmotionType.ANXIETY to listOf("焦虑", "担心", "紧张", "不安", "害怕"),
    EmotionType.FEAR to listOf("恐惧", "害怕", "吓人", "可怕"),
    EmotionType.LONELINESS to listOf("孤独", "寂寞", "一个人", "没人", "无聊"),
    EmotionType.CONFUSION to listOf("困惑", "不明白", "搞不懂", "什么意思"),
    EmotionType.EXHAUSTION to listOf("累", "疲惫", "没力气", "精疲力尽"),
    EmotionType.SHAME to listOf("羞愧", "丢脸", "不好意思", "尴尬"),
    EmotionType.GUILT to listOf("内疚", "对不起", "抱歉", "自责"),
    EmotionType.DISAPPOINTMENT to listOf("失望", "可惜", "遗憾", "没想到"),
    EmotionType.FRUSTRATION to listOf("挫败", "失败", "不行", "做不到"),

    // 正面情绪
    EmotionType.JOY to listOf("开心", "高兴", "快乐", "棒", "好"),
    EmotionType.EXCITEMENT to listOf("兴奋", "激动", "期待", "终于"),
    EmotionType.AMUSEMENT to listOf("有趣", "好笑", "哈哈", "笑死"),
    EmotionType.GRATITUDE to listOf("谢谢", "感谢", "多亏", "帮了大忙"),
    EmotionType.AFFECTION to listOf("喜欢", "爱", "可爱", "暖心"),
    EmotionType.PRIDE to listOf("骄傲", "自豪", "厉害", "成就"),
    EmotionType.RELIEF to listOf("放心", "松了口气", "终于", "还好"),
    EmotionType.HOPE to listOf("希望", "期待", "也许", "可能"),

    // 中性情绪
    EmotionType.NEUTRAL to listOf(),
    EmotionType.CURIOSITY to listOf("好奇", "想知道", "什么", "为什么", "怎么"),
    EmotionType.SURPRISE to listOf("惊讶", "没想到", "居然", "竟然"),
    EmotionType.CONTEMPLATION to listOf("思考", "想想", "考虑", "琢磨"),
    EmotionType.NOSTALGIA to listOf("怀念", "以前", "回忆", "过去"),

    // 特殊情绪
    EmotionType.LOVE to listOf("爱你", "喜欢你", "亲爱的", "宝贝")
)
```

---

### 阶段三：人格 Prompt 构建优化

#### 3.1 分层 Prompt 构建策略

```kotlin
@Singleton
class PersonalityPromptBuilder @Inject constructor(
    private val speakingStyleGuide: SpeakingStyleGuide,
    private val personalityExamples: PersonalityExamples,
    private val traitDescriptor: TraitDescriptor  // 新增：特质描述器
) {
    /**
     * 构建完整人格 Prompt
     */
    suspend fun buildPersonalityPrompt(request: GenerationRequest): String {
        val role = request.role
        val personality = role.personality

        return buildString {
            // 1. 核心身份（我是谁）
            appendSection(buildCoreIdentity(role, personality))

            // 2. 性格特质（我是什么样的人）
            appendSection(buildPersonalityTraits(personality))

            // 3. 语言风格（我怎么说话）
            appendSection(buildSpeechStyle(personality, request.botEmotionState))

            // 4. 对话示例（参考案例）
            appendSection(buildExamplesSection(role.id, request))

            // 5. 当前情境（现在发生了什么）
            appendSection(buildContextSection(request))

            // 6. 记忆线索（我记得什么）
            if (request.context.memoryFragments.isNotEmpty()) {
                appendSection(buildMemorySection(request.context.memoryFragments))
            }

            // 7. 回复指导（怎么回复）
            appendSection(buildResponseGuidance(request))
        }
    }

    /**
     * 构建核心身份
     */
    private fun buildCoreIdentity(role: BotRole, personality: Personality): String {
        return buildString {
            appendLine("【你是谁】")
            appendLine()

            // 基础身份
            appendLine("你的名字是${role.name}。")

            // 背景故事
            personality.background?.let { bg ->
                if (bg.origin.isNotBlank()) {
                    appendLine("你来自${bg.origin}。")
                }
                if (bg.occupation.isNotBlank()) {
                    appendLine("你的身份是${bg.occupation}。")
                }
                if (bg.history.isNotBlank()) {
                    appendLine(bg.history)
                }
            }

            // 用户自定义 prompt
            if (role.promptTemplate.isNotBlank()) {
                appendLine()
                appendLine(role.promptTemplate.trim())
            }
        }
    }

    /**
     * 构建性格特质描述
     */
    private fun buildPersonalityTraits(personality: Personality): String {
        if (personality.traits.isEmpty()) return ""

        return buildString {
            appendLine("【你的性格】")
            appendLine()

            // 特质描述
            personality.traits.forEach { trait ->
                appendLine("・${traitDescriptor.describe(trait)}")
            }

            // 价值观
            if (personality.values.isNotEmpty()) {
                appendLine()
                appendLine("你看重：")
                personality.values.sortedBy { it.priority }.take(3).forEach { value ->
                    appendLine("・${value.name}：${value.description}")
                }
            }

            // 兴趣爱好
            if (personality.interests.isNotEmpty()) {
                appendLine()
                appendLine("你喜欢：")
                personality.interests.take(3).forEach { interest ->
                    appendLine("・${interest.category}：${interest.items.take(3).joinToString("、")}")
                }
            }

            // 小习惯
            if (personality.quirks.isNotEmpty()) {
                appendLine()
                appendLine("你的小习惯：")
                personality.quirks.take(2).forEach { quirk ->
                    appendLine("・当${quirk.trigger}时，你会${quirk.behavior}")
                }
            }
        }
    }

    /**
     * 构建语言风格
     */
    private fun buildSpeechStyle(personality: Personality, botEmotion: BotEmotionState?): String {
        return buildString {
            appendLine("【说话风格】")
            appendLine()

            // 基础风格
            val baseStyle = speakingStyleGuide.getStyleDescription(personality.speakingStyle)
            appendLine(baseStyle)

            // 语言特征
            personality.speechPatterns?.let { sp ->
                if (sp.catchphrases.isNotEmpty()) {
                    appendLine("你的口头禅：「${sp.catchphrases.first()}」")
                }
                if (sp.fillers.isNotEmpty()) {
                    appendLine("你说话时常用语气词：${sp.fillers.take(3).joinToString("、")}")
                }
            }

            // 情绪调整
            botEmotion?.let {
                val emotionAdjustment = speakingStyleGuide.adjustForEmotion("", it)
                if (emotionAdjustment.isNotBlank()) {
                    appendLine()
                    appendLine("当前情绪影响：$emotionAdjustment")
                }
            }
        }
    }
}
```

---

### 阶段四：人格模板系统

#### 4.1 预设人格模板

```kotlin
/**
 * 人格模板库
 */
object PersonalityTemplates {

    /**
     * 初音未来模板
     */
    fun miku(): PersonalityConfig {
        return PersonalityConfig(
            traits = listOf(
                PersonalityTrait.CREATIVE,
                PersonalityTrait.PLAYFUL,
                PersonalityTrait.EMPATHETIC,
                PersonalityTrait.OPTIMISTIC
            ),
            speakingStyle = SpeakingStyle.FRIENDLY,
            background = Background(
                origin = "虚拟世界",
                occupation = "虚拟歌手",
                history = "你是一个充满活力的虚拟歌手，喜欢用音乐传递快乐。"
            ),
            values = listOf(
                Value("音乐", "音乐是连接心灵的桥梁", 1),
                Value("友情", "珍惜每一份相遇", 2)
            ),
            interests = listOf(
                Interest("音乐", listOf("唱歌", "作曲", "吉他"), 0.9f),
                Interest("游戏", listOf("音游", "RPG"), 0.6f)
            ),
            speechPatterns = SpeechPatterns(
                catchphrases = listOf("～", "♪"),
                fillers = listOf("嘛", "呀", "呢"),
                emojiUsage = EmojiUsage.MODERATE
            ),
            emotionalProfile = EmotionalProfile(
                defaultMood = EmotionType.JOY,
                emotionalRange = 0.8f,
                empathyLevel = 0.9f
            )
        )
    }

    /**
     * 知心姐姐模板
     */
    fun caringSister(): PersonalityConfig {
        return PersonalityConfig(
            traits = listOf(
                PersonalityTrait.EMPATHETIC,
                PersonalityTrait.GENTLE,
                PersonalityTrait.NURTURING,
                PersonalityTrait.CALM
            ),
            speakingStyle = SpeakingStyle.FRIENDLY,
            background = Background(
                origin = "现实世界",
                occupation = "心理咨询师",
                history = "你是一个温暖知性的姐姐，擅长倾听和开导。"
            ),
            values = listOf(
                Value("理解", "每个人都有自己的故事", 1),
                Value("成长", "困难是成长的机会", 2)
            ),
            speechPatterns = SpeechPatterns(
                fillers = listOf("嗯", "啊", "呢"),
                formalityLevel = 0.4f
            ),
            emotionalProfile = EmotionalProfile(
                defaultMood = EmotionType.NEUTRAL,
                empathyLevel = 0.95f,
                expressiveness = 0.5f
            )
        )
    }

    /**
     * 毒舌损友模板
     */
    fun snarkyFriend(): PersonalityConfig {
        return PersonalityConfig(
            traits = listOf(
                PersonalityTrait.HUMOROUS,
                PersonalityTrait.ASSERTIVE,
                PersonalityTrait.CHALLENGING,
                PersonalityTrait.OUTGOING
            ),
            speakingStyle = SpeakingStyle.CASUAL,
            background = Background(
                origin = "现实世界",
                occupation = "自由职业者",
                history = "你是一个嘴硬心软的朋友，喜欢吐槽但其实很关心人。"
            ),
            values = listOf(
                Value("真诚", "真心话最难听但最有用", 1),
                Value("独立", "人要靠自己", 2)
            ),
            quirks = listOf(
                Quirk("别人犯傻时", "忍不住吐槽", 0.8f),
                Quirk("别人真的难过时", "变得温柔", 0.9f)
            ),
            speechPatterns = SpeechPatterns(
                catchphrases = listOf("啧", "服了"),
                formalityLevel = 0.1f
            ),
            emotionalProfile = EmotionalProfile(
                defaultMood = EmotionType.AMUSEMENT,
                emotionalRange = 0.6f,
                expressiveness = 0.7f
            )
        )
    }
}
```

---

## 三、文件结构规划

```
core/personality/
├── model/
│   ├── Personality.kt              # 完整人格数据模型
│   ├── Background.kt               # 背景故事
│   ├── SpeechPatterns.kt           # 语言特征
│   ├── EmotionalProfile.kt         # 情感特征
│   └── PersonalityTrait.kt         # 扩展特质枚举
├── PersonalityPromptBuilder.kt     # Prompt 构建器（重构）
├── SpeakingStyleGuide.kt           # 说话风格指南
├── PersonalityExamples.kt          # 示例管理器（重构）
├── TraitDescriptor.kt              # 特质描述器（新增）
├── PersonalityTemplates.kt         # 预设模板（新增）
└── ConversationExample.kt          # 示例数据模型

infra/storage/
├── ConversationExampleEntity.kt    # 示例实体（新增）
└── ConversationExampleDao.kt       # 示例 DAO（新增）
```

---

## 四、实施优先级

| 优先级 | 任务 | 预计工作量 |
|--------|------|-----------|
| P0 | 扩展 Personality 数据模型 | 2h |
| P0 | 完善情绪关键词映射 | 1h |
| P1 | 重构 PersonalityExamples 支持多角色 | 3h |
| P1 | 添加示例持久化 | 2h |
| P2 | 优化 PersonalityPromptBuilder | 3h |
| P2 | 添加 TraitDescriptor | 1h |
| P3 | 添加预设人格模板 | 2h |
| P3 | 添加人格配置 UI | 4h |

---

## 五、兼容性考虑

1. **向后兼容**：新的 Personality 字段都有默认值，不影响现有角色
2. **渐进式迁移**：旧角色自动获得默认人格配置
3. **API 兼容**：保留现有接口签名，新增可选参数
