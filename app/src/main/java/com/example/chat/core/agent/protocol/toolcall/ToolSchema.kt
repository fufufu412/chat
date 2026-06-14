package com.example.chat.core.agent.protocol.toolcall

import com.example.chat.core.protocol.FunctionDefinition
import com.example.chat.core.protocol.ToolDefinition

/**
 * JSON Schema DSL 构建器
 *
 * 消除元工具中手写 mapOf 的样板代码，将 20-60 行的 Schema 定义缩减为 4-10 行。
 * 生成的 Map<String, Any> 与手写 mapOf 完全同构，对序列化输出无影响。
 */
object ToolSchema {

    fun tool(name: String, description: String, block: SchemaBuilder.() -> Unit): ToolDefinition {
        val builder = SchemaBuilder().apply(block)
        return ToolDefinition(
            function = FunctionDefinition(
                name = name,
                description = description,
                parameters = builder.build()
            )
        )
    }

    class SchemaBuilder {
        private val properties = mutableMapOf<String, Map<String, Any>>()
        private val requiredList = mutableListOf<String>()

        fun string(
            name: String,
            description: String,
            required: Boolean = false,
            default: String? = null
        ) {
            val props = mutableMapOf<String, Any>("type" to "string", "description" to description)
            default?.let { props["default"] = it }
            properties[name] = props
            if (required) requiredList.add(name)
        }

        fun integer(
            name: String,
            description: String,
            required: Boolean = false,
            default: Int? = null
        ) {
            val props = mutableMapOf<String, Any>("type" to "integer", "description" to description)
            default?.let { props["default"] = it }
            properties[name] = props
            if (required) requiredList.add(name)
        }

        fun number(
            name: String,
            description: String,
            required: Boolean = false,
            default: Double? = null
        ) {
            val props = mutableMapOf<String, Any>("type" to "number", "description" to description)
            default?.let { props["default"] = it }
            properties[name] = props
            if (required) requiredList.add(name)
        }

        fun bool(
            name: String,
            description: String,
            required: Boolean = false,
            default: Boolean? = null
        ) {
            val props = mutableMapOf<String, Any>("type" to "boolean", "description" to description)
            default?.let { props["default"] = it }
            properties[name] = props
            if (required) requiredList.add(name)
        }

        fun enum(
            name: String,
            values: List<String>,
            description: String,
            required: Boolean = false
        ) {
            properties[name] = mapOf(
                "type" to "string",
                "enum" to values,
                "description" to description
            )
            if (required) requiredList.add(name)
        }

        /**
         * 数组类型参数
         *
         * @param name 参数名
         * @param description 参数描述
         * @param required 是否必填
         * @param itemsType 数组元素类型（如 "string"），默认 "string"
         * @param itemsBlock 可选的嵌套对象 Schema 构建块（用于对象数组）
         */
        fun array(
            name: String,
            description: String,
            required: Boolean = false,
            itemsType: String = "string",
            itemsBlock: (SchemaBuilder.() -> Unit)? = null
        ) {
            val items = if (itemsBlock != null) {
                val nested = SchemaBuilder().apply(itemsBlock)
                mapOf(
                    "type" to "object",
                    "properties" to nested.properties,
                    "required" to nested.requiredList
                )
            } else {
                mapOf("type" to itemsType)
            }
            properties[name] = mapOf(
                "type" to "array",
                "description" to description,
                "items" to items
            )
            if (required) requiredList.add(name)
        }

        /**
         * 嵌套对象类型参数
         */
        fun obj(
            name: String,
            description: String,
            required: Boolean = false,
            block: SchemaBuilder.() -> Unit
        ) {
            val nested = SchemaBuilder().apply(block)
            properties[name] = mapOf(
                "type" to "object",
                "description" to description,
                "properties" to nested.properties,
                "required" to nested.requiredList
            )
            if (required) requiredList.add(name)
        }

        fun build(): Map<String, Any> = mapOf(
            "type" to "object",
            "properties" to properties,
            "required" to requiredList
        )
    }
}
