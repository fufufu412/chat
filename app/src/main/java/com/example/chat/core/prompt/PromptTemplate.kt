package com.example.chat.core.prompt

/**
 * Prompt 模板数据模型
 *
 * @param id 模板唯一标识
 * @param name 模板名称
 * @param description 模板描述
 * @param category 模板分类（如：intent, emotion, chat, image）
 * @param version 模板版本
 * @param template 模板内容，支持变量占位符 {{variableName}}
 * @param variables 变量定义列表
 * @param metadata 元数据（如作者、创建时间等）
 */
data class PromptTemplate(
    val id: String,
    val name: String,
    val description: String = "",
    val category: PromptCategory,
    val version: String = "1.0.0",
    val template: String,
    val variables: List<PromptVariable> = emptyList(),
    val metadata: PromptMetadata = PromptMetadata()
) {
    /**
     * 验证模板完整性
     */
    fun validate(): ValidationResult {
        val errors = mutableListOf<String>()

        // 检查必填字段
        if (id.isBlank()) errors.add("模板 id 不能为空")
        if (template.isBlank()) errors.add("模板内容不能为空")

        // 检查模板中的变量是否都有定义
        val templateVariables = extractVariablesFromTemplate(template)
        val definedVariables = variables.map { it.name }.toSet()

        templateVariables.forEach { varName ->
            if (varName !in definedVariables) {
                errors.add("模板中使用了未定义的变量: $varName")
            }
        }

        // 检查必填变量是否有默认值
        variables.filter { it.required }.forEach { variable ->
            if (variable.defaultValue == null && !template.contains("{{${variable.name}}}")) {
                errors.add("必填变量 ${variable.name} 未在模板中使用")
            }
        }

        return ValidationResult(
            isValid = errors.isEmpty(),
            errors = errors
        )
    }

    /**
     * 从模板内容中提取变量名
     * 过滤掉 Handlebars 特殊关键字和循环内部变量
     */
    private fun extractVariablesFromTemplate(template: String): Set<String> {
        val regex = Regex("""\{\{(\w+)\}\}""")
        // Handlebars 特殊关键字，不需要在 variables 中定义
        val handlebarsKeywords = setOf(
            "if", "else", "each", "this", "with", "unless",
            "true", "false", "null"
        )

        // 提取循环变量名（如 {{#each toolRecords}} 中的 toolRecords）
        val eachPattern = Regex("""\{\{#each\s+(\w+)\}\}""")
        val loopVariables = eachPattern.findAll(template)
            .map { it.groupValues[1] }
            .toSet()

        // 找出所有循环块的范围，循环内部的变量不需要在顶层定义
        val loopRanges = mutableListOf<Pair<Int, Int>>()
        var searchStart = 0
        while (searchStart < template.length) {
            val eachMatch = eachPattern.find(template, searchStart) ?: break

            val eachStart = eachMatch.range.first
            // 找到对应的 {{/each}}
            val eachEnd = template.indexOf("{{/each}}", eachMatch.range.last + 1)
            if (eachEnd == -1) break

            loopRanges.add(eachStart to eachEnd + "{{/each}}".length)
            searchStart = eachEnd + "{{/each}}".length
        }

        // 检查变量是否在循环块内部
        fun isInLoop(position: Int): Boolean {
            return loopRanges.any { (start, end) -> position in start until end }
        }

        return regex.findAll(template)
            .filter { matchResult -> !isInLoop(matchResult.range.first) }
            .map { it.groupValues[1] }
            .filter { it !in handlebarsKeywords }
            .filter { it !in loopVariables } // 循环变量本身也不需要定义
            .toSet()
    }
}

/**
 * Prompt 变量定义
 */
data class PromptVariable(
    val name: String,
    val type: VariableType = VariableType.STRING,
    val required: Boolean = true,
    val defaultValue: String? = null,
    val description: String = ""
)

/**
 * 变量类型
 */
enum class VariableType {
    STRING,      // 字符串
    NUMBER,      // 数字
    BOOLEAN,     // 布尔值
    LIST,        // 列表
    OBJECT,      // 对象
    EXPRESSION   // 表达式（需要计算）
}

/**
 * Prompt 分类
 */
enum class PromptCategory {
    INTENT,          // 意图识别
    EMOTION,         // 情感分析
    CHAT,            // 聊天对话
    IMAGE,           // 图片生成
    MEMORY,          // 记忆相关
    PERSONALITY,     // 人格设定
    SYSTEM,          // 系统指令
    SCHEDULER,       // 行程调度
    AGENT,           // Agent 相关（子代理、计划生成等）
    RESPONSE         // 响应润色（工具结果、FastFinish、表情包策略）
}

/**
 * Prompt 元数据
 */
data class PromptMetadata(
    val author: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val tags: List<String> = emptyList(),
    val deprecated: Boolean = false,
    val deprecatedMessage: String? = null
)

/**
 * 验证结果
 */
data class ValidationResult(
    val isValid: Boolean,
    val errors: List<String> = emptyList()
)
