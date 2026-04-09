package com.example.chat.core.intent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Lightweight intent recognizer with local processing
 * Uses pattern matching and keyword extraction for fast response
 */
@Singleton
class IntentRecognizer @Inject constructor() {

    private val patternCache = ConcurrentHashMap<String, Pattern>()

    // Intent patterns with priorities (higher = more specific)
    private val intentPatterns = mapOf(
        IntentType.GREETING to listOf(
            Pattern.compile("^(你好|您好|你好呀|你好啊|嗨|在吗|在不在|早上好|上午好|中午好|下午好|晚上好|晚安|哈喽|哈啰|hello|hi|hey|拜拜|再见)$", Pattern.CASE_INSENSITIVE),
            Pattern.compile("^(见到你很高兴|好久不见)$", Pattern.CASE_INSENSITIVE)
        ),
        IntentType.IMAGE_GENERATE to listOf(
            Pattern.compile("生成图片|画图|创建图像|生成图像|生成一张|生成一只|生成一幅|生成个|画一个|给我画|画个|draw|paint|generate image|create picture|generate a|create an", Pattern.CASE_INSENSITIVE),
            Pattern.compile("(帮我)?(生成|画)(一个?|一张|一只|一幅)?", Pattern.CASE_INSENSITIVE)
        ),
        IntentType.VOICE_INPUT to listOf(
            Pattern.compile("(语音|录音|声控|voice|speech)", Pattern.CASE_INSENSITIVE)
        ),
        IntentType.ROLE_SWITCH to listOf(
            Pattern.compile("切换.*角色|换.*角色|切换到|switch.*role|become", Pattern.CASE_INSENSITIVE)
        ),
        IntentType.MODEL_SWITCH to listOf(
            Pattern.compile("使用.*模型|切换.*模型|switch.*model|use.*model", Pattern.CASE_INSENSITIVE)
        ),
        IntentType.SYSTEM_COMMAND to listOf(
            Pattern.compile("^/[a-zA-Z]+", Pattern.CASE_INSENSITIVE),
            Pattern.compile("(设置|配置|系统|system|settings)", Pattern.CASE_INSENSITIVE)
        ),
        IntentType.MCP_INVOKE to listOf(
            Pattern.compile("调用.*工具|使用.*技能|mcp|tool", Pattern.CASE_INSENSITIVE)
        )
    )

    // Entity extraction patterns
    private val entityPatterns = mapOf(
        "time" to Pattern.compile("\\d{1,2}[点时]\\d{0,2}分?|\\d+分钟|\\d+小时", Pattern.CASE_INSENSITIVE),
        "number" to Pattern.compile("\\d+", Pattern.CASE_INSENSITIVE),
        "mention" to Pattern.compile("@[a-zA-Z0-9_]+", Pattern.CASE_INSENSITIVE),
        "hashtag" to Pattern.compile("#[a-zA-Z0-9_]+", Pattern.CASE_INSENSITIVE),
        "url" to Pattern.compile("https?://[^\\s]+", Pattern.CASE_INSENSITIVE),
        "email" to Pattern.compile("[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}", Pattern.CASE_INSENSITIVE)
    )

    // Sentiment keywords
    private val sentimentPatterns = mapOf(
        Sentiment.POSITIVE to listOf(
            "好|棒|赞|不错|喜欢|谢谢|厉害|牛|强|happy|good|great|excellent|thanks|love|wow",
            Pattern.CASE_INSENSITIVE
        ),
        Sentiment.NEGATIVE to listOf(
            "差|烂|糟糕|不喜欢|讨厌|生气|难过|sad|angry|bad|hate|awful|terrible",
            Pattern.CASE_INSENSITIVE
        )
    )

    // Intent confidence cache (LRU-like)
    private val confidenceCache = ConcurrentHashMap<String, Float>()

    /**
     * Main intent recognition entry point
     */
    suspend fun recognize(input: UserInput): IntentResult = withContext(Dispatchers.Default) {
        val startTime = System.currentTimeMillis()

        val text = input.text ?: when {
            input.audioData != null -> "[语音输入]"
            input.imageData != null -> "[图片输入]"
            else -> ""
        }

        // 1. Pattern-based intent classification
        val (intent, confidence) = classifyIntent(text)

        // 2. Entity extraction
        val entities = extractEntities(text)

        // 3. Sentiment analysis
        val sentiment = analyzeSentiment(text)

        // 4. Build raw entities map
        val rawEntities = buildRawEntities(entities)

        val processingTime = System.currentTimeMillis() - startTime

        IntentResult(
            intent = intent,
            entities = entities,
            sentiment = sentiment,
            confidence = confidence,
            rawEntities = rawEntities,
            originalText = text,
            processingTimeMs = processingTime
        )
    }

    private fun classifyIntent(text: String): Pair<IntentType, Float> {
        // Check cache first
        val cacheKey = text.hashCode().toString()
        confidenceCache[cacheKey]?.let { cached ->
            val cachedIntent = intentPatterns.entries.find { (_, patterns) ->
                patterns.any { p -> p.matcher(text).find() }
            }?.key ?: IntentType.CHAT
            return cachedIntent to cached
        }

        var bestIntent = IntentType.CHAT
        var bestConfidence = 0.3f

        // Check patterns in order of specificity
        val sortedPatterns = intentPatterns.entries.sortedByDescending { entry ->
            when (entry.key) {
                IntentType.GREETING -> 110
                IntentType.IMAGE_GENERATE -> 100
                IntentType.VOICE_INPUT -> 95
                IntentType.ROLE_SWITCH -> 90
                IntentType.MODEL_SWITCH -> 90
                IntentType.MCP_INVOKE -> 85
                IntentType.SYSTEM_COMMAND -> 75
                else -> 50
            }
        }

        for ((intent, patterns) in sortedPatterns) {
            for (pattern in patterns) {
                val matcher = pattern.matcher(text)
                if (matcher.find()) {
                    val confidence = calculateConfidence(matcher.group(), text.length)
                    if (confidence > bestConfidence) {
                        bestConfidence = confidence
                        bestIntent = intent
                    }
                    break
                }
            }
        }

        // Update cache
        if (confidenceCache.size > 1000) {
            // Simple cleanup: remove oldest half
            val keysToRemove = confidenceCache.keys().toList().take(500)
            keysToRemove.forEach { confidenceCache.remove(it) }
        }
        confidenceCache[cacheKey] = bestConfidence

        return bestIntent to bestConfidence
    }

    private fun calculateConfidence(match: String, textLength: Int): Float {
        // Shorter matched text with higher coverage = higher confidence
        val coverage = match.length.toFloat() / textLength
        return (0.5f + (coverage * 0.5f)).coerceIn(0.3f, 0.98f)
    }

    private fun extractEntities(text: String): List<Entity> {
        val entities = mutableListOf<Entity>()

        for ((type, pattern) in entityPatterns) {
            val matcher = pattern.matcher(text)
            while (matcher.find()) {
                entities.add(
                    Entity(
                        type = type,
                        value = matcher.group(),
                        confidence = 0.9f,
                        startIndex = matcher.start(),
                        endIndex = matcher.end()
                    )
                )
            }
        }

        return entities
    }

    private fun analyzeSentiment(text: String): Sentiment {
        var positiveCount = 0
        var negativeCount = 0

        for ((sentiment, config) in sentimentPatterns) {
            val pattern = Pattern.compile(config[0] as String, Pattern.CASE_INSENSITIVE)
            val matcher = pattern.matcher(text)
            while (matcher.find()) {
                when (sentiment) {
                    Sentiment.POSITIVE -> positiveCount++
                    Sentiment.NEGATIVE -> negativeCount++
                    else -> {}
                }
            }
        }

        return when {
            positiveCount > negativeCount + 1 -> Sentiment.POSITIVE
            negativeCount > positiveCount + 1 -> Sentiment.NEGATIVE
            positiveCount > 0 && negativeCount > 0 -> Sentiment.MIXED
            else -> Sentiment.NEUTRAL
        }
    }

    private fun buildRawEntities(entities: List<Entity>): Map<String, Any> {
        val result = mutableMapOf<String, Any>()
        for (entity in entities) {
            result[entity.type] = entity.value
        }
        return result
    }

    /**
     * Clear cache to free memory
     */
    fun clearCache() {
        confidenceCache.clear()
    }
}
