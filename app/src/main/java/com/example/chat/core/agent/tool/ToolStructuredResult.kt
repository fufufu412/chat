package com.example.chat.core.agent.tool

/**
 * 工具结构化返回结果
 *
 * 用于把"给 LLM 看的文本"和"系统内部使用的元数据"解耦：
 * - [userMessage] 会作为 Observation 注入 LLM 上下文，最终影响 LLM 的 finalAnswer
 * - [extra] 仅供系统回调消费（如 UI 渲染文件卡片），**不会进入 LLM 视野**
 *
 * 任何工具都可以让自己的返回类型实现该接口，ToolExecutor 会自动拆分。
 *
 * 为什么需要这个接口：
 * 旧实现把 filePath 等内部数据塞进 LLM 可见的 JSON 字符串，导致 LLM 经常把本地路径
 * 回显到用户回复中。该接口让工具可以从源头就不向 LLM 暴露系统内部数据。
 */
interface ToolStructuredResult {
    /** LLM 可见的友好文本。ToolExecutor 会作为 [ToolExecuteResult.text] 返回。 */
    val userMessage: String

    /** 系统内部使用的元数据。ToolExecutor 会作为 [ToolExecuteResult.extra] 返回，LLM 看不到。 */
    val extra: Map<String, Any?>
}
