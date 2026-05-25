package com.example.chat.annotations

/**
 * 标记一个函数需要记录 LLM 调用日志
 *
 * 用于 KSP 注解处理器自动生成日志记录代码
 *
 * @param type 轮次类型，用于 UI 显示
 * @param description 描述信息（可选）
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.SOURCE)
annotation class LogRound(
    val type: RoundType,
    val description: String = ""
)

/**
 * 轮次类型枚举
 * 用于标识多轮 LLM 调用中每一轮的操作类型
 */
enum class RoundType {
    /** 初始 LLM 调用 */
    INITIAL_CALL,

    /** 工具执行 */
    TOOL_EXECUTION,

    /** 工具结果处理 */
    TOOL_RESULT,

    /** 图片生成 */
    IMAGE_GENERATION,

    /** 文字回复 */
    TEXT_RESPONSE,

    /** 最终响应 */
    FINAL_RESPONSE,

    /** Agent Think 阶段 */
    AGENT_THINK,

    /** Agent Finish 输出最终回答 */
    AGENT_FINISH
}
