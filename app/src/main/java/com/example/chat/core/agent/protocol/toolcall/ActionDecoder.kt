package com.example.chat.core.agent.protocol.toolcall

import com.example.chat.core.agent.protocol.AgentSpec
import com.example.chat.core.agent.protocol.RequestAction
import com.example.chat.core.agent.protocol.toolcall.JsonExt.getString
import com.example.chat.core.agent.protocol.toolcall.JsonExt.getStringOrNull
import com.example.chat.core.agent.protocol.toolcall.JsonExt.getInt
import com.example.chat.core.agent.protocol.toolcall.JsonExt.getFloat
import com.example.chat.core.agent.protocol.toolcall.JsonExt.getStringList
import com.example.chat.core.agent.protocol.toolcall.JsonExt.getStringListOrEmpty
import com.example.chat.core.agent.protocol.toolcall.JsonExt.getJsonArray
import com.example.chat.core.agent.sub.model.SubAgentAction
import com.google.gson.Gson
import com.google.gson.JsonObject

/**
 * 共享的 Action 解码逻辑
 *
 * 被 SpawnAgentTool、SpawnParallelTool、FinishTool、AskUserTool、
 * SubmitPlanToExecutorTool、SubAgentFinishTool、SubAgentAskUserTool 共用，
 * 消除各工具 decode() 中重复的字段提取和对象构造代码。
 */
object ActionDecoder {

    /** 解码 spawn_agent 参数为 RequestAction.SpawnAgent */
    fun decodeSpawnAgent(json: JsonObject): RequestAction.SpawnAgent = RequestAction.SpawnAgent(
        skillId = json.getString("skill_id"),
        prompt = json.getString("prompt"),
        maxSteps = json.getInt("max_steps", 10)
    )

    /** 解码 spawn_parallel 参数为 RequestAction.SpawnParallel */
    fun decodeSpawnParallel(json: JsonObject, gson: Gson): RequestAction.SpawnParallel {
        val agentsArray = json.getJsonArray("agents")
            ?: throw IllegalArgumentException("agents is required for spawn_parallel")
        val agents = agentsArray.map { element ->
            val agentObj = element.asJsonObject
            AgentSpec(
                id = agentObj.getStringOrNull("id"),
                skillId = agentObj.getString("skill_id"),
                prompt = agentObj.getString("prompt"),
                maxSteps = agentObj.getInt("max_steps", 10),
                dependsOn = agentObj.getStringListOrEmpty("depends_on")
            )
        }
        return RequestAction.SpawnParallel(agents)
    }

    /** 解码 finish 参数为 RequestAction.Finish（编排器版，含可选 question） */
    fun decodeFinish(json: JsonObject): RequestAction.Finish = RequestAction.Finish(
        answer = json.getString("answer"),
        question = json.getStringOrNull("question")
    )

    /** 解码 ask_user 参数为 RequestAction.AskUser（编排器版） */
    fun decodeAskUser(json: JsonObject): RequestAction.AskUser = RequestAction.AskUser(
        question = json.getString("question"),
        options = json.getStringList("options"),
        context = json.getStringOrNull("context")
    )

    /**
     * 根据 action_type 分发解码
     *
     * SubmitPlanToExecutorTool 使用：将 action_type 字段映射到对应的解码方法
     */
    fun decodeByActionType(json: JsonObject, gson: Gson): RequestAction {
        val actionType = json.getString("action_type")
        return when (actionType) {
            "spawn_agent" -> decodeSpawnAgent(json)
            "spawn_parallel" -> decodeSpawnParallel(json, gson)
            "finish" -> decodeFinish(json)
            "ask_user" -> decodeAskUser(json)
            else -> throw IllegalArgumentException("Unsupported action_type: $actionType")
        }
    }

    /** 解码子代理版 finish */
    fun decodeSubAgentFinish(json: JsonObject): SubAgentAction.Finish = SubAgentAction.Finish(
        answer = json.getString("answer")
    )

    /** 解码子代理版 ask_user */
    fun decodeSubAgentAskUser(json: JsonObject): SubAgentAction.AskUser = SubAgentAction.AskUser(
        question = json.getString("question"),
        options = json.getStringListOrEmpty("options"),
        context = json.getString("context")
    )

    /**
     * 解码 AgentAction（用于 SubmitExecutionPlanTool）
     *
     * AgentAction 与 RequestAction 同构但类型不同，
     * 此方法提取共享的字段解析逻辑，由调用方负责类型转换。
     */
    fun decodeAgentActionFields(
        stepObj: JsonObject,
        actionType: String,
        gson: Gson
    ): AgentActionFields {
        return when (actionType) {
            "spawn_agent" -> AgentActionFields.SpawnAgent(
                prompt = stepObj.getString("prompt"),
                maxSteps = stepObj.getInt("max_steps", 10),
                skillId = stepObj.getStringOrNull("skill_id")
            )
            "spawn_parallel" -> {
                val agentsArray = stepObj.getJsonArray("agents")
                    ?: throw IllegalArgumentException("agents is required for spawn_parallel")
                val agents = agentsArray.map { agentElement ->
                    val agentObj = agentElement.asJsonObject
                    AgentActionFields.AgentItem(
                        id = agentObj.getStringOrNull("id"),
                        skillId = agentObj.getStringOrNull("skill_id"),
                        prompt = agentObj.getString("prompt"),
                        maxSteps = agentObj.getInt("max_steps", 10),
                        dependsOn = agentObj.getStringListOrEmpty("depends_on")
                    )
                }
                AgentActionFields.SpawnParallel(agents)
            }
            "finish" -> AgentActionFields.Finish(
                answer = stepObj.getString("answer")
            )
            "ask_user" -> AgentActionFields.AskUser(
                question = stepObj.getString("question"),
                options = stepObj.getStringListOrEmpty("options"),
                context = stepObj.getString("context")
            )
            else -> throw IllegalArgumentException("Unsupported action_type: $actionType")
        }
    }

    /**
     * AgentAction 字段的中间表示
     *
     * 用于 SubmitExecutionPlanTool 中将 step 解码为 AgentAction，
     * 由调用方负责转换为最终的 AgentAction 类型。
     */
    sealed class AgentActionFields {
        data class SpawnAgent(
            val prompt: String,
            val maxSteps: Int,
            val skillId: String?
        ) : AgentActionFields()

        data class SpawnParallel(
            val agents: List<AgentItem>
        ) : AgentActionFields()

        data class Finish(
            val answer: String
        ) : AgentActionFields()

        data class AskUser(
            val question: String,
            val options: List<String>,
            val context: String
        ) : AgentActionFields()

        data class AgentItem(
            val id: String?,
            val skillId: String?,
            val prompt: String,
            val maxSteps: Int,
            val dependsOn: List<String>
        )
    }
}
