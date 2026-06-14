package com.example.chat.core.agent.protocol.toolcall

/**
 * 跨工具共享的 Schema 片段
 *
 * 多个元工具共享相同或相似的参数结构（如 agent 配置、ask_user 参数），
 * 提取为顶层 DSL 扩展函数消除重复定义。
 *
 * 注意：这些必须定义为顶层扩展函数（而非 object 内的成员扩展函数），
 * 否则跨包调用时无法直接 import。
 */

/**
 * 编排器 finish 工具的参数（answer + question）
 */
fun ToolSchema.SchemaBuilder.orchestratorFinishParams() {
    string("answer", "返回给用户的最终答案", required = true)
    string("question", "用户的原始问题，用于上下文理解")
}

/**
 * 子代理 finish 工具的参数（仅 answer）
 */
fun ToolSchema.SchemaBuilder.subAgentFinishParams() {
    string("answer", "任务执行结果的完整描述", required = true)
}

/**
 * ask_user 工具的参数（编排器版和子代理版共享）
 */
fun ToolSchema.SchemaBuilder.askUserParams() {
    string("question", "向用户提出的问题", required = true)
    array("options", "可选的选项列表", itemsType = "string")
    string("context", "提问的背景说明")
}

/**
 * 并行 agent/DAG 节点配置项
 *
 * 被 SpawnParallelTool、SubmitPlanToExecutorTool、SubmitExecutionPlanTool 共享
 *
 * @param skillIdDesc skill_id 的描述文本（可能包含可用技能列表）
 */
fun ToolSchema.SchemaBuilder.agentItem(skillIdDesc: String = "子代理使用的技能 ID") {
    string("id", "节点 ID，用于其他节点声明依赖（可选）")
    string("skill_id", skillIdDesc, required = true)
    string("prompt", "给子代理的任务描述", required = true)
    integer("max_steps", "最大执行步数。简单查询=5, 中等操作=10, 设备自动化=20", default = 10)
    array("depends_on", "依赖的前置节点 ID 列表，前置节点完成后结果注入到本节点 prompt", itemsType = "string")
}
