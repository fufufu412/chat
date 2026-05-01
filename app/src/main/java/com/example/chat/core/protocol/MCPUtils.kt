package com.example.chat.core.protocol

import com.google.gson.JsonObject

/**
 * Convert MCP tool to OpenAI function definition format
 */
fun MCPTool.toFunctionDefinition(): FunctionDefinition {
    val parameters = mutableMapOf<String, Any>()
    val required = mutableListOf<String>()

    inputSchema.getAsJsonArray("required")?.forEach {
        required.add(it.asString)
    }

    val properties = mutableMapOf<String, Map<String, Any>>()
    inputSchema.getAsJsonObject("properties")?.let { propsObj ->
        propsObj.entrySet().forEach { (key, value) ->
            if (value.isJsonObject) {
                val propObj = value.asJsonObject
                val propMap = mutableMapOf<String, Any>()
                propObj.get("type")?.let { propMap["type"] = it.asString }
                propObj.get("description")?.let { propMap["description"] = it.asString }
                properties[key] = propMap
            }
        }
    }

    parameters["type"] = "object"
    parameters["properties"] = properties
    if (required.isNotEmpty()) {
        parameters["required"] = required
    }

    return FunctionDefinition(name = name, description = description, parameters = parameters)
}

/**
 * Convert MCP tool to OpenAI ToolDefinition format
 */
fun MCPTool.toToolDefinition(): ToolDefinition {
    return ToolDefinition(type = "function", function = toFunctionDefinition())
}
