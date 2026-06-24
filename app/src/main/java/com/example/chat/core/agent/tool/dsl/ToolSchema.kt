package com.example.chat.core.agent.tool.dsl

import com.example.chat.core.protocol.FunctionDefinition
import com.example.chat.core.protocol.ToolDefinition

object ToolSchema {

    fun tool(
        name: String,
        description: String,
        block: ParameterBuilder.() -> Unit = {}
    ): ToolDefinition {
        val builder = ParameterBuilder()
        builder.block()
        return ToolDefinition(
            function = FunctionDefinition(
                name = name,
                description = description,
                parameters = builder.build()
            )
        )
    }

    class ParameterBuilder {
        private val properties = linkedMapOf<String, Map<String, Any>>()
        private val required = mutableListOf<String>()

        fun string(name: String, description: String, required: Boolean = false, enumValues: List<String>? = null) {
            val props = mutableMapOf<String, Any>("type" to "string", "description" to description)
            if (!enumValues.isNullOrEmpty()) {
                props["enum"] = enumValues
            }
            properties[name] = props
            if (required) this.required.add(name)
        }

        fun number(name: String, description: String, required: Boolean = false) {
            properties[name] = mapOf<String, Any>("type" to "number", "description" to description)
            if (required) this.required.add(name)
        }

        fun boolean(name: String, description: String, required: Boolean = false) {
            properties[name] = mapOf<String, Any>("type" to "boolean", "description" to description)
            if (required) this.required.add(name)
        }

        fun array(
            name: String,
            description: String,
            required: Boolean = false,
            itemsType: String = "string",
            itemsBlock: (ParameterBuilder.() -> Unit)? = null
        ) {
            val items: Map<String, Any> = if (itemsBlock != null) {
                val itemBuilder = ParameterBuilder()
                itemBuilder.itemsBlock()
                itemBuilder.build()
            } else {
                mapOf<String, Any>("type" to itemsType)
            }
            properties[name] = mapOf<String, Any>(
                "type" to "array",
                "description" to description,
                "items" to items
            )
            if (required) this.required.add(name)
        }

        fun build(): Map<String, Any> = linkedMapOf<String, Any>().also { m ->
            m["type"] = "object"
            m["properties"] = properties
            if (required.isNotEmpty()) m["required"] = required
        }
    }
}
