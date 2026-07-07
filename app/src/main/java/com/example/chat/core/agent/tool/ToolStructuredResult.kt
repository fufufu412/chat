package com.example.chat.core.agent.tool

/**
 * 工具结构化返回结果
 *
 * 三通道设计，按对 LLM 的可见性区分：
 *
 * | 通道          | 是否对 LLM 可见 | 用途                                                 |
 * |---------------|----------------|------------------------------------------------------|
 * | [userMessage] | ✅ 可见         | 给 LLM 看的友好文本，进入 Observation                |
 * | [structured]  | ✅ 可见         | 给 LLM 看的结构化字段，进入 ToolNodeOutput.output，  |
 * |               |                | 让下游通过 {{stepN.output.<field>}} 占位符精确引用    |
 * | [extra]       | ❌ 不可见       | 系统内部元数据（如 filePath），仅供 UI/回调消费       |
 *
 * 任何工具都可以让自己的返回类型实现该接口，ToolExecutor 会自动拆分到对应通道。
 */
interface ToolStructuredResult {
    /** LLM 可见的友好文本。ToolExecutor 会作为 [ToolExecuteResult.text] 返回。 */
    val userMessage: String

    /**
     * LLM 可见的结构化业务字段。经 sub-agent 透传到 ToolNodeOutput.output 后
     * 被 SubAgentExecutionUtils.aggregateStructuredOutput 字段提升，让
     * {{stepN.output.<field>}} 占位符直接命中。默认空 Map，已有实现无需迁移。
     */
    val structured: Map<String, Any?>
        get() = emptyMap()

    /** 系统内部使用的元数据。ToolExecutor 会作为 [ToolExecuteResult.extra] 返回，LLM 看不到。 */
    val extra: Map<String, Any?>
}
