package com.example.chat.core.agent.tool.builtin

import com.example.chat.core.agent.tool.dsl.ToolSchema
import com.example.chat.core.protocol.ToolDefinition

/**
 * 提供 Planner-First 内建工具的 ToolDefinition（JSON Schema）。
 *
 * 这些定义会被注入到每次 LLM 调用的 `tools` 参数中，作为 LLM 可见的能力声明。
 * 实际执行由 [com.example.chat.core.agent.react.ReactRunner] 在
 * [com.example.chat.core.agent.tool.ToolDispatcher.DispatchResult.BuiltinIntercepted]
 * 命中后自行处理。
 *
 * 与现有 [com.example.chat.core.agent.protocol.toolcall.executor.FinishTool]/AskUserTool 的关系：
 * - 旧版基于 Markdown V1 / ToolCallV2Protocol 的 ProtocolRegistry 机制
 * - 新版仅暴露 ToolDefinition，由 ReactRunner 直接消费，绕过 ProtocolRegistry
 * - 阶段 F 清理时旧版可整体删除
 */
object BuiltinToolDefinitions {

    val finish: ToolDefinition = ToolSchema.tool(
        name = BuiltinToolNames.FINISH,
        description = "当你想回复用户时调用此工具。无论是完成了任务、给出了建议、还是只想跟用户聊天——只要你想说话，就用 finish。" +
            "这是 ReAct 循环的唯一终止方式，所有不需要工具操作的回复都必须通过 finish 输出。"
    ) {
        string(
            name = "answer",
            description = "给用户的最终回复内容。要按角色人格自然表达，不要使用助手汇报口吻。",
            required = true
        )
    }

    val askUser: ToolDefinition = ToolSchema.tool(
        name = BuiltinToolNames.ASK_USER,
        description = "当且仅当你必须从用户获取某个关键信息才能继续执行工具操作，且没有任何工具能提供该信息时，才调用此工具。" +
            "⚠️ 禁止用于普通聊天、打招呼、征求意见、询问「还需要什么帮助吗」或做任何形式的闲聊——这些情况一律使用 finish 工具直接回复用户。" +
            "判断标准：如果用户不回答这个问题你就无法执行下一步工具操作 → 用 ask_user；否则 → 用 finish。"
    ) {
        string(
            name = "question",
            description = "向用户提出的问题（中文，简洁明确，必须是一个缺失的关键信息）。",
            required = true
        )
        array(
            name = "options",
            description = "可选的回答选项（如限定为「是/否」），不限制则留空数组。",
            required = false,
            itemsType = "string"
        )
    }

    val delegateTasks: ToolDefinition = ToolSchema.tool(
        name = BuiltinToolNames.DELEGATE_TASKS,
        description = "并行/有序执行多个独立子任务。每个子任务在隔离的 ReactRunner 上下文中执行，仅返回最终摘要。" +
            "无依赖的子任务自动并行调度；声明 depends_on 时按拓扑顺序串行。"
    ) {
        array(
            name = "tasks",
            description = "要委派的子任务列表，每个任务对象包含 id/prompt/skill_id?/depends_on?",
            required = true,
            itemsBlock = {
                string("id", "任务唯一标识（如 \"a\"、\"b\"），用于 depends_on 引用", required = true)
                string("prompt", "给子任务的指令文本", required = true)
                string("skill_id", "可选：限定该子任务优先使用的 skill", required = false)
                array("depends_on", "依赖的其它任务 id 列表，留空表示无依赖可并行",
                    required = false, itemsType = "string")
            }
        )
    }

    val loadSkill: ToolDefinition = ToolSchema.tool(
        name = BuiltinToolNames.LOAD_SKILL,
        description = "加载指定技能（skill）的完整操作指南和专属工具。" +
            "当你需要对某个场景执行任务（天气查询、设备操控、图片生成、设置提醒等）" +
            "但不清楚具体有哪些可用工具和调用规范时，先调用此工具加载该技能的指南。" +
            "skill_id 来自 <available_skills> 列表中的 id 字段。" +
            "加载后你将在下一轮对话中看到该技能的完整说明和专属工具列表。" +
            "重要：当你看到 <available_skills> 中描述了与用户任务匹配的能力时，**必须**先调用本工具加载该能力的完整指南，再调用该能力下的具体工具。" +
            "**禁止**直接调用 skill 专属工具（如 executeScript、getLocation、generateImage 等），否则会因为缺少该 skill 的 instruction 而错误传参。"
    ) {
        string(
            name = "skill_id",
            description = "要加载的技能 ID，来自系统提示中的 <available_skills> 列表",
            required = true
        )
    }

    /** 所有内建工具的 ToolDefinition 列表（顺序与 LLM 看到的一致） */
    val all: List<ToolDefinition> = listOf(finish, askUser, delegateTasks, loadSkill)
}
