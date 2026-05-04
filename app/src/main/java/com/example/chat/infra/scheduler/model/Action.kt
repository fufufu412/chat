package com.example.chat.infra.scheduler.model

/**
 * Action Pipeline
 * 一个任务包含多个Action，按顺序执行
 * 例如：[LLMQuery, GeneratePhoto, SendNotification]
 */
data class ItineraryTask(
    val id: String,
    val trigger: Trigger,
    val actions: List<Action>,
    val executionId: String,  // 幂等用
    val itineraryDate: String, // 行程日期 yyyy-MM-dd
    val isEnabled: Boolean = true,
    val lastTriggered: Long? = null,
    val triggerCount: Int = 0
) {
    companion object {
        fun generateExecutionId(): String = java.util.UUID.randomUUID().toString()
    }
}

/**
 * Action 类型
 * TaskExecutor 执行 Actions[0]（LLMQuery）
 * PhotoWorker 执行 Actions[1]（GeneratePhoto）异步
 */
sealed class Action {
    /**
     * LLM 查询（主任务）
     */
    data class LLMQuery(
        val promptTemplate: String,
        val variables: Map<String, String> = emptyMap()
    ) : Action()

    /**
     * 生成照片（异步执行）
     */
    data class GeneratePhoto(
        val context: String  // 用于构建生图Prompt的上下文
    ) : Action()

    /**
     * 发送通知
     */
    data class SendNotification(
        val title: String,
        val content: String
    ) : Action()
}

/**
 * Action 执行结果
 */
sealed class ActionResult {
    data class Success(val output: String, val actionIndex: Int) : ActionResult()
    data class Failure(val error: String, val actionIndex: Int) : ActionResult()
    data class Skipped(val reason: String, val actionIndex: Int) : ActionResult()
}
