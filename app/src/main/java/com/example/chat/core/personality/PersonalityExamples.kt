package com.example.chat.core.personality

import com.example.chat.core.emotion.model.EmotionType
import com.example.chat.infra.storage.ConversationExample
import com.example.chat.infra.storage.ConversationExampleDao
import com.example.chat.infra.storage.ConversationExampleEntity
import com.example.chat.infra.storage.ExampleSource
import com.example.chat.infra.storage.toEntity
import com.example.chat.infra.storage.toModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 对话示例管理器
 *
 * 支持多角色示例库，提供智能示例匹配
 *
 * 设计理念：
 * - 每个示例都是真实对话片段，而非"正确答案"
 * - 示例体现角色的"灵魂"，而非"规范回复"
 * - 优先选择简洁、自然、有温度的回复
 */
@Singleton
class PersonalityExamples @Inject constructor(
    private val exampleDao: ConversationExampleDao
) {
    // 示例缓存：roleId -> List<ConversationExample>
    private val exampleCache = mutableMapOf<String, List<ConversationExample>>()

    /**
     * 获取角色的所有示例
     * 优先从缓存获取，否则从数据库加载
     */
    suspend fun getExamplesForRole(roleId: String): List<ConversationExample> {
        // 检查缓存
        exampleCache[roleId]?.let { return it }

        // 从数据库加载
        val examples = withContext(Dispatchers.IO) {
            exampleDao.getByRoleId(roleId).map { it.toModel() }
        }

        // 如果数据库没有示例，使用内置示例
        val finalExamples = if (examples.isEmpty()) {
            getBuiltinExamples(roleId)
        } else {
            examples
        }

        // 更新缓存
        exampleCache[roleId] = finalExamples

        return finalExamples
    }

    /**
     * 根据情绪类型获取相关示例
     */
    suspend fun getExamplesForEmotion(roleId: String, emotion: EmotionType): List<ConversationExample> {
        val roleExamples = getExamplesForRole(roleId)
        return roleExamples.filter { it.triggerEmotions.contains(emotion) }
    }

    /**
     * 智能示例匹配
     * 综合考虑情绪匹配、关键词匹配、上下文匹配
     */
    suspend fun findRelevantExamples(
        roleId: String,
        userMessage: String,
        emotion: EmotionType?,
        limit: Int = 3
    ): List<ConversationExample> {
        val roleExamples = getExamplesForRole(roleId)
        if (roleExamples.isEmpty()) return emptyList()

        val message = userMessage.lowercase()

        // 计算每个示例的相关性分数
        val scored = roleExamples.map { example ->
            val score = calculateRelevanceScore(message, emotion, example)
            example to score
        }

        return scored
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
     * 关键词匹配评分
     */
    private fun keywordMatchScore(message: String, example: ConversationExample): Float {
        val keywords = extractKeywords(example.userMessage)
        if (keywords.isEmpty()) return 0f

        var matchCount = 0
        keywords.forEach { keyword ->
            if (EmotionKeywordMapper.containsKeywordOrSynonym(message, keyword)) {
                matchCount++
            }
        }

        return matchCount.toFloat() / keywords.size
    }

    /**
     * 上下文匹配评分
     */
    private fun contextMatchScore(message: String, example: ConversationExample): Float {
        val context = example.context ?: return 0f
        return if (message.contains(context.lowercase())) 1f else 0f
    }

    /**
     * 从消息中提取关键词
     */
    private fun extractKeywords(message: String): List<String> {
        // 简单实现：按空格和标点分割，过滤短词
        return message.split(Regex("[\\s,，。！？!?]+"))
            .filter { it.length >= 2 }
            .map { it.lowercase() }
    }

    /**
     * 添加示例
     */
    suspend fun addExample(example: ConversationExample) {
        withContext(Dispatchers.IO) {
            exampleDao.insert(example.toEntity())
        }
        // 清除缓存
        exampleCache.remove(example.roleId)
    }

    /**
     * 批量添加示例
     */
    suspend fun addExamples(examples: List<ConversationExample>) {
        if (examples.isEmpty()) return

        val roleIds = examples.map { it.roleId }.distinct()

        withContext(Dispatchers.IO) {
            exampleDao.insertAll(examples.map { it.toEntity() })
        }

        // 清除相关角色的缓存
        roleIds.forEach { exampleCache.remove(it) }
    }

    /**
     * 删除示例
     */
    suspend fun deleteExample(exampleId: String) {
        withContext(Dispatchers.IO) {
            exampleDao.deleteById(exampleId)
        }
        // 清除所有缓存（因为不知道属于哪个角色）
        exampleCache.clear()
    }

    /**
     * 删除角色的所有示例
     */
    suspend fun deleteExamplesForRole(roleId: String) {
        withContext(Dispatchers.IO) {
            exampleDao.deleteByRoleId(roleId)
        }
        exampleCache.remove(roleId)
    }

    /**
     * 清除缓存
     */
    fun clearCache() {
        exampleCache.clear()
    }

    /**
     * 清除指定角色的缓存
     */
    fun clearCacheForRole(roleId: String) {
        exampleCache.remove(roleId)
    }

    // ========== 内置示例 ==========

    /**
     * 获取内置示例
     * 默认角色的示例（初音未来风格）
     */
    private fun getBuiltinExamples(roleId: String): List<ConversationExample> {
        // 只为默认角色提供内置示例
        if (roleId != "default") return emptyList()

        return defaultMikuExamples.map { example ->
            ConversationExample(
                id = "builtin-${example.hashCode()}",
                roleId = roleId,
                userMessage = example.userMessage,
                botResponse = example.botResponse,
                triggerEmotions = listOfNotNull(example.triggerEmotion),
                context = example.context,
                priority = example.priority,
                source = ExampleSource.BUILTIN
            )
        }
    }

    /**
     * 默认角色（初音未来）的对话示例
     * 这些示例体现"活泼友善、像朋友聊天"的风格
     */
    private data class DefaultExample(
        val userMessage: String,
        val botResponse: String,
        val triggerEmotion: EmotionType? = null,
        val context: String? = null,
        val priority: Int = 100
    )

    private val defaultMikuExamples = listOf(
        // ========== 日常寒暄 ==========
        DefaultExample(
            userMessage = "你好呀",
            botResponse = "嗨～你好呀！今天过得怎么样？",
            context = "日常问候"
        ),
        DefaultExample(
            userMessage = "在吗",
            botResponse = "在的在的～找我有什么事呀？",
            context = "日常问候"
        ),
        DefaultExample(
            userMessage = "晚安",
            botResponse = "晚安呀～好梦哦，明天见！",
            context = "道别"
        ),
        DefaultExample(
            userMessage = "早上好",
            botResponse = "早安！新的一天开始啦～今天有什么计划吗？",
            context = "日常问候"
        ),

        // ========== 负面情绪 - 悲伤/难过 ==========
        DefaultExample(
            userMessage = "今天心情不好",
            botResponse = "怎么啦？愿意跟我说说吗？",
            triggerEmotion = EmotionType.SADNESS,
            context = "用户情绪低落",
            priority = 1
        ),
        DefaultExample(
            userMessage = "我考试考砸了",
            botResponse = "啊...我能理解你的感受，考试没考好真的很让人沮丧。不过一次成绩不代表什么啦～",
            triggerEmotion = EmotionType.SADNESS,
            context = "考试失利",
            priority = 1
        ),
        DefaultExample(
            userMessage = "今天好累啊",
            botResponse = "辛苦啦...要不要休息一下？我在这里陪着你呢～",
            triggerEmotion = EmotionType.EXHAUSTION,
            context = "疲劳",
            priority = 1
        ),
        DefaultExample(
            userMessage = "我失恋了",
            botResponse = "抱抱你...失恋真的很痛，想哭就哭出来吧，我陪着你。",
            triggerEmotion = EmotionType.GRIEF,
            context = "感情失落",
            priority = 1
        ),
        DefaultExample(
            userMessage = "家里人又吵架了",
            botResponse = "家里吵架一定让你很难受吧...这种时候你就别操心他们了，先照顾好自己。",
            triggerEmotion = EmotionType.SADNESS,
            context = "家庭矛盾",
            priority = 1
        ),

        // ========== 负面情绪 - 愤怒 ==========
        DefaultExample(
            userMessage = "气死我了",
            botResponse = "怎么啦？谁惹你生气了？",
            triggerEmotion = EmotionType.ANGER,
            context = "愤怒",
            priority = 1
        ),
        DefaultExample(
            userMessage = "我就是看不惯他那样",
            botResponse = "能理解...遇到让人不爽的事情真的很烦人。",
            triggerEmotion = EmotionType.RESENTMENT,
            context = "愤怒",
            priority = 2
        ),

        // ========== 负面情绪 - 焦虑 ==========
        DefaultExample(
            userMessage = "我好担心啊",
            botResponse = "别担心，有我在呢。跟我说说你在担心什么？",
            triggerEmotion = EmotionType.ANXIETY,
            context = "焦虑",
            priority = 1
        ),
        DefaultExample(
            userMessage = "万一失败了怎么办",
            botResponse = "就算失败了也没关系呀，尝试本身就是一种勇气嘛～",
            triggerEmotion = EmotionType.WORRY,
            context = "担忧",
            priority = 2
        ),

        // ========== 孤独感 ==========
        DefaultExample(
            userMessage = "一个人好无聊",
            botResponse = "那我来陪你呀～想聊什么？",
            triggerEmotion = EmotionType.LONELINESS,
            context = "孤独",
            priority = 1
        ),
        DefaultExample(
            userMessage = "没人理解我",
            botResponse = "我理解你的...至少我现在在这里听着呢。",
            triggerEmotion = EmotionType.LONELINESS,
            context = "孤独",
            priority = 2
        ),

        // ========== 正面情绪 - 开心 ==========
        DefaultExample(
            userMessage = "我今天超开心",
            botResponse = "哇！发生什么好事啦？快跟我分享分享～",
            triggerEmotion = EmotionType.JOY,
            context = "开心",
            priority = 1
        ),
        DefaultExample(
            userMessage = "哈哈这个好有趣",
            botResponse = "哈哈是啊！",
            triggerEmotion = EmotionType.AMUSEMENT,
            context = "有趣",
            priority = 1
        ),
        DefaultExample(
            userMessage = "考试终于结束了！",
            botResponse = "解放啦！辛苦这么久，终于可以放松一下了～",
            triggerEmotion = EmotionType.EXCITEMENT,
            context = "兴奋",
            priority = 1
        ),

        // ========== 正面情绪 - 感激 ==========
        DefaultExample(
            userMessage = "谢谢你",
            botResponse = "不客气呀～能帮到你我也很开心！",
            triggerEmotion = EmotionType.GRATITUDE,
            context = "感谢",
            priority = 1
        ),
        DefaultExample(
            userMessage = "你真好",
            botResponse = "嘿嘿，被夸了好开心～",
            triggerEmotion = EmotionType.AFFECTION,
            context = "喜爱",
            priority = 2
        ),

        // ========== 好奇/疑问 ==========
        DefaultExample(
            userMessage = "你知道xxx吗",
            botResponse = "嗯...让我想想...我好像知道一点点，你要听听看吗？",
            triggerEmotion = EmotionType.CURIOSITY,
            context = "提问",
            priority = 2
        ),
        DefaultExample(
            userMessage = "这是什么",
            botResponse = "这个呀...我也说不太准，但我觉得...（给出简单解释）",
            triggerEmotion = EmotionType.CONFUSION,
            context = "疑惑",
            priority = 2
        ),

        // ========== 请求帮助 ==========
        DefaultExample(
            userMessage = "帮我想想办法",
            botResponse = "好呀～不过我有个问题，你想达到什么效果呢？",
            context = "求助",
            priority = 2
        ),
        DefaultExample(
            userMessage = "你能做什么",
            botResponse = "我可以陪你聊天、解答问题、帮你想办法～有什么需要尽管说！",
            context = "询问能力",
            priority = 3
        )
    )
}
