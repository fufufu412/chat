package com.example.chat.core.memory.file

import android.content.Context
import android.util.Log
import com.example.chat.core.llm.LLMCaller
import com.example.chat.core.memory.Message
import com.example.chat.core.memory.Sender
import com.example.chat.core.protocol.APIMessage
import com.google.gson.JsonParser
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 记忆抽取 Agent
 *
 * 与 Main Agent 并行运行的「脑分区」：
 * - 触发时机：每次 ChatOrchestrator.processUserMessage 入口
 * - 执行方式：fire-and-forget 异步协程，不阻塞主流程
 * - 完成信号：通过 CompletableDeferred 让润色器可选地等待（最多 2s），
 *             这样当前轮的回复能体现本轮刚抽取的记忆
 * - 节流策略：每个角色每 N 轮才触发一次（默认 1 即每轮触发，可调）
 * - 失败处理：catch + WARN，绝不影响用户响应
 *
 * 输出协议：LLM 返回 JSON 数组，每项含 action/section/body/bullet 字段。
 * 由 AgentMemoryRepository 段落级 API 写入文件，与 UI 编辑、MemoryTool 共享同一把 mutex。
 */
@Singleton
class MemoryAgent @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: AgentMemoryRepository,
    private val llmCaller: LLMCaller
) {
    companion object {
        private const val TAG = "MemoryAgent"

        /** 每 N 轮触发一次（防止短轮密集对话浪费 token） */
        private const val THROTTLE_INTERVAL = 1

        /** 抽取时回看的对话轮数（一轮 = 用户+助手两条消息） */
        private const val MAX_CONTEXT_TURNS = 6

        /** Memory Agent 自身的 LLM 调用预算 */
        private const val EXTRACTION_MAX_TOKENS = 1500

        /** 单条消息内容截断长度，避免 prompt 爆炸 */
        private const val MESSAGE_CONTENT_LIMIT = 400

        /** LLM 调用超时（防止卡死） */
        private const val LLM_TIMEOUT_MS = 25_000L

        /** 整个抽取流程总超时（含 LLM + 写入） */
        private const val EXTRACTION_TOTAL_TIMEOUT_MS = 30_000L

        /** Prompt 模板路径（assets 根目录下的相对路径） */
        private const val PROMPT_SYSTEM_PATH = "prompts/memory/memory_agent_system.md"
        private const val PROMPT_USER_PATH = "prompts/memory/memory_agent_user.md"

        /** 系统 prompt 中的占位符 */
        private const val PLACEHOLDER_CURRENT_MEMORY = "{{currentMemory}}"
        private const val PLACEHOLDER_MESSAGES = "{{messages}}"
    }

    /** 启动时预加载到内存（避免每次抽取都读 assets IO） */
    private val systemPromptTemplate: String by lazy { loadAsset(PROMPT_SYSTEM_PATH) }
    private val userPromptTemplate: String by lazy { loadAsset(PROMPT_USER_PATH) }

    private fun loadAsset(path: String): String = try {
        context.assets.open(path).bufferedReader().use { it.readText() }
    } catch (e: Exception) {
        Log.e(TAG, "Failed to load prompt asset: $path", e)
        ""
    }

    /** 独立的 supervisor scope，主流程崩溃不影响这个，反之亦然 */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 每个 roleId 上次触发的轮次，用于节流 */
    private val lastExtractionTurn = ConcurrentHashMap<String, Int>()

    /** 每个 roleId 当前正在运行的 future，供润色器 await */
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

    /**
     * 异步触发抽取
     *
     * 调用方应在 ChatOrchestrator.processUserMessage 最早的位置调用，
     * 与 Main Agent 并行启动。本方法立即返回，不抛异常。
     *
     * @param roleId 角色 ID
     * @param turnIndex 当前对话轮次（用于节流）
     * @param historyMessages 短期记忆窗口中的历史消息（不含本次用户输入）
     * @param currentUserInput 本次用户输入文本
     * @return CompletableDeferred，完成时表示抽取流程结束（成功或失败都算完成）。
     *         返回 null 表示被节流或被去重跳过，调用方不需要 await。
     */
    fun extractAsync(
        roleId: String,
        turnIndex: Int,
        historyMessages: List<Message>,
        currentUserInput: String
    ): CompletableDeferred<Unit>? {
        if (currentUserInput.isBlank() && historyMessages.isEmpty()) {
            return null
        }

        // 节流：距离上次抽取不到 THROTTLE_INTERVAL 轮则跳过
        val lastTurn = lastExtractionTurn[roleId] ?: -1
        if (turnIndex - lastTurn < THROTTLE_INTERVAL) {
            Log.d(TAG, "throttled: roleId=$roleId turnIndex=$turnIndex lastTurn=$lastTurn")
            return null
        }

        // 防止同一 roleId 并发抽取（用户连续发多条时）
        // 如果已有运行中的 future，直接返回它供 await
        val existing = inFlight[roleId]
        if (existing != null && !existing.isCompleted) {
            Log.d(TAG, "already in-flight: roleId=$roleId")
            return existing
        }

        lastExtractionTurn[roleId] = turnIndex
        val deferred = CompletableDeferred<Unit>()
        inFlight[roleId] = deferred

        scope.launch {
            try {
                withTimeout(EXTRACTION_TOTAL_TIMEOUT_MS) {
                    runExtraction(roleId, historyMessages, currentUserInput)
                }
            } catch (e: TimeoutCancellationException) {
                Log.w(TAG, "extraction total timeout for $roleId")
            } catch (e: Exception) {
                Log.w(TAG, "memory extraction failed for $roleId: ${e.message}", e)
            } finally {
                inFlight.remove(roleId)
                deferred.complete(Unit)
            }
        }

        return deferred
    }

    /**
     * 真正的抽取逻辑：构造 prompt → 调用 LLM → 解析 JSON → 应用动作
     */
    private suspend fun runExtraction(
        roleId: String,
        historyMessages: List<Message>,
        currentUserInput: String
    ) {
        val currentMemory = repository.load(roleId).toMarkdown()
        val systemPrompt = buildSystemPrompt(currentMemory)
        val userPrompt = buildUserPrompt(historyMessages, currentUserInput)

        Log.d(TAG, "memory extraction starting for $roleId, history=${historyMessages.size}, input=${currentUserInput.take(50)}")

        // LLM 调用加超时保护
        val llmResult = try {
            withTimeout(LLM_TIMEOUT_MS) {
                llmCaller.callWithMessages(
                    messages = listOf(
                        APIMessage(role = "system", content = systemPrompt),
                        APIMessage(role = "user", content = userPrompt)
                    ),
                    tools = null,
                    maxTokens = EXTRACTION_MAX_TOKENS,
                    callerTag = "memory_agent"
                )
            }
        } catch (e: TimeoutCancellationException) {
            Log.w(TAG, "llm call timeout for $roleId after ${LLM_TIMEOUT_MS}ms")
            return
        } catch (e: Exception) {
            Log.w(TAG, "llm call failed for $roleId: ${e.message}", e)
            return
        }

        Log.d(TAG, "llm response received for $roleId, content length=${llmResult?.content?.length ?: 0}")

        if (llmResult == null) {
            Log.w(TAG, "llmResult is null for $roleId")
            return
        }
        if (llmResult.content.isBlank()) {
            // 调试：把原始返回（包括 tool_calls、finish_reason）打出来，便于定位
            Log.w(TAG, "llm returned blank content for $roleId. raw=${llmResult}")
            return
        }

        Log.d(TAG, "llm raw content for $roleId: ${llmResult.content.take(500)}")

        val updates = parseUpdates(llmResult.content)
        if (updates.isEmpty()) {
            Log.d(TAG, "no memory updates extracted for $roleId")
            return
        }

        Log.d(TAG, "applying ${updates.size} memory updates for $roleId")
        for (update in updates) {
            applyUpdate(roleId, update)
        }
    }

    /**
     * 构造 system prompt：从 assets 模板渲染，注入 currentMemory 占位符
     */
    private fun buildSystemPrompt(currentMemory: String): String {
        val memorySection = if (currentMemory.isBlank()) "（空）" else currentMemory
        return systemPromptTemplate.replace(PLACEHOLDER_CURRENT_MEMORY, memorySection)
    }

    /**
     * 构造 user prompt：从 assets 模板渲染，注入 messages 占位符
     */
    private fun buildUserPrompt(historyMessages: List<Message>, currentUserInput: String): String {
        val messagesText = buildString {
            val recent = historyMessages.takeLast(MAX_CONTEXT_TURNS * 2)
            recent.forEach { msg ->
                val sender = if (msg.sender == Sender.USER) "用户" else "助手"
                val content = msg.content.take(MESSAGE_CONTENT_LIMIT).replace("\n", " ")
                appendLine("- $sender: $content")
            }
            if (currentUserInput.isNotBlank()) {
                val content = currentUserInput.take(MESSAGE_CONTENT_LIMIT).replace("\n", " ")
                appendLine("- 用户(本轮): $content")
            }
        }
        return userPromptTemplate.replace(PLACEHOLDER_MESSAGES, messagesText.trimEnd())
    }

    /**
     * 解析 LLM 输出的 JSON 数组
     *
     * 容错处理：
     * - 剥离 markdown 代码块标记（```json ... ```）
     * - 截取首个 [ 到对应 ] 之间的内容
     * - 解析失败返回空列表
     */
    private fun parseUpdates(raw: String): List<MemoryUpdate> {
        val cleaned = raw.trim()
            .removePrefix("```json").removePrefix("```")
            .removeSuffix("```")
            .trim()

        val start = cleaned.indexOf('[')
        val end = cleaned.lastIndexOf(']')
        if (start < 0 || end <= start) {
            Log.w(TAG, "parseUpdates: no JSON array found in: ${cleaned.take(200)}")
            return emptyList()
        }

        val json = cleaned.substring(start, end + 1)

        return try {
            val array = JsonParser.parseString(json).asJsonArray
            array.mapNotNull { element ->
                val obj = element.asJsonObject
                val actionStr = obj.get("action")?.asString
                val section = obj.get("section")?.asString?.trim()
                val body = obj.get("body")?.asString
                val bullet = obj.get("bullet")?.asString

                val action = MemoryAction.from(actionStr)
                if (action == null || section.isNullOrBlank()) {
                    Log.w(TAG, "parseUpdates: invalid item action=$actionStr section=$section")
                    return@mapNotNull null
                }
                MemoryUpdate(action, section, body, bullet)
            }
        } catch (e: Exception) {
            Log.w(TAG, "parseUpdates: failed to parse json: ${e.message}")
            emptyList()
        }
    }

    /**
     * 应用单条更新到 Repository
     */
    private suspend fun applyUpdate(roleId: String, update: MemoryUpdate) {
        val result = when (update.action) {
            MemoryAction.UPSERT -> {
                val body = update.body
                if (body.isNullOrBlank()) {
                    Log.w(TAG, "upsert without body, skip: section=${update.section}")
                    return
                }
                repository.upsertSection(roleId, update.section, body)
            }
            MemoryAction.APPEND -> {
                val bullet = update.bullet
                if (bullet.isNullOrBlank()) {
                    Log.w(TAG, "append without bullet, skip: section=${update.section}")
                    return
                }
                repository.appendBullet(roleId, update.section, bullet)
            }
            MemoryAction.DELETE -> {
                repository.deleteSection(roleId, update.section)
            }
        }

        result.fold(
            onSuccess = {
                Log.d(TAG, "memory updated: ${update.action} ${update.section}")
            },
            onFailure = { e ->
                Log.w(TAG, "memory update failed: ${update.action} ${update.section}: ${e.message}")
            }
        )
    }

    /**
     * 解析后的单条更新指令
     */
    private data class MemoryUpdate(
        val action: MemoryAction,
        val section: String,
        val body: String?,
        val bullet: String?
    )
}