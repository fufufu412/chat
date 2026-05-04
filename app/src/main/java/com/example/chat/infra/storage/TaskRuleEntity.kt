package com.example.chat.infra.storage

import androidx.room.*

/**
 * Trigger type enum
 */
enum class TriggerType {
    INTERVAL,      // Fixed interval (every X minutes/hours)
    CRON,          // Cron expression
    SPECIFIC_TIME  // Specific times daily
}

/**
 * Action type enum
 */
enum class ActionType {
    LLM_QUERY,     // Call LLM with prompt
    MCP_TOOL_CALL  // Call MCP tool
}

/**
 * Trigger config for INTERVAL type
 */
data class IntervalTriggerConfig(
    val intervalMinutes: Int
)

/**
 * Trigger config for CRON type
 */
data class CronTriggerConfig(
    val expression: String
)

/**
 * Trigger config for SPECIFIC_TIME type
 */
data class SpecificTimeTriggerConfig(
    val times: List<String>  // List of "HH:mm" format times
)

/**
 * Action config for LLM_QUERY type
 */
data class LlmQueryActionConfig(
    val promptTemplate: String,
    val variables: Map<String, String> = emptyMap()
)

/**
 * Action config for MCP_TOOL_CALL type
 */
data class McpToolCallActionConfig(
    val serverId: String,
    val toolName: String,
    val parameters: Map<String, String> = emptyMap()
)
