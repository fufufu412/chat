package com.example.chat.core.prompt

import android.util.Log
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Prompt 模板渲染引擎
 *
 * 支持的模板语法（Handlebars 风格）：
 * 1. 简单变量替换：{{variableName}}
 * 2. 条件渲染：{{#if condition}}...{{else}}...{{/if}}
 * 3. 循环渲染：{{#each items}}...{{/each}}
 * 4. 默认值：{{variableName|defaultValue}}
 *
 * 核心算法：
 * - 使用深度追踪正确处理嵌套的 {{#if}} 块
 * - depth 从 1 开始（当前 if 自己算一层）
 * - 遇到 {{#if}} -> depth++
 * - 遇到 {{/if}} -> depth--
 * - depth == 0 时匹配结束
 */
@Singleton
class PromptTemplateEngine @Inject constructor() {

    companion object {
        private const val TAG = "PromptTemplateEngine"
        private const val MAX_ITERATIONS = 100

        // 正则模式
        private val VARIABLE_PATTERN = Regex("""\{\{(\w+)\}\}""")
        private val VARIABLE_WITH_DEFAULT_PATTERN = Regex("""\{\{(\w+)\|([^}]*)\}\}""")
        private val IF_START_PATTERN = Regex("""\{\{#if\s+(\w+)\}\}""")
        private val EACH_PATTERN = Regex("""\{\{#each\s+(\w+)\}\}([\s\S]*?)\{\{/each\}\}""")
        private val THIS_PATTERN = Regex("""\{\{(this|\.)\}\}""")
        private val EXPRESSION_PATTERN = Regex("""\{\{=(.+?)\}\}""")
    }

    /**
     * 渲染模板
     */
    fun render(template: PromptTemplate, context: Map<String, Any>): RenderResult {
        return render(template.template, context, template.variables)
    }

    /**
     * 渲染模板字符串
     */
    fun render(
        templateString: String,
        context: Map<String, Any>,
        variableDefinitions: List<PromptVariable> = emptyList()
    ): RenderResult {
        return try {
            // 1. 验证必填变量
            val missingVariables = validateRequiredVariables(variableDefinitions, context)
            if (missingVariables.isNotEmpty()) {
                return RenderResult(
                    success = false,
                    result = templateString,
                    errors = missingVariables.map { "缺少必填变量: $it" }
                )
            }

            // 2. 合并默认值
            val mergedContext = mergeWithDefaults(context, variableDefinitions)

            // 3. 渲染模板
            var result = templateString

            // 3.1 处理条件块（循环处理直到所有嵌套都展开）
            result = processConditionals(result, mergedContext)

            // 3.2 处理循环块
            result = processLoops(result, mergedContext)

            // 3.3 处理表达式
            result = processExpressions(result, mergedContext)

            // 3.4 处理带默认值的变量
            result = processVariablesWithDefaults(result, mergedContext)

            // 3.5 处理简单变量
            result = processSimpleVariables(result, mergedContext)

            RenderResult(success = true, result = result.trim())
        } catch (e: Exception) {
            Log.e(TAG, "Template rendering failed", e)
            RenderResult(
                success = false,
                result = templateString,
                errors = listOf("渲染失败: ${e.message}")
            )
        }
    }

    /**
     * 处理条件块（支持 else 分支和嵌套）
     * 循环处理直到所有条件块都被展开
     */
    private fun processConditionals(template: String, context: Map<String, Any>): String {
        var result = template
        var iterations = 0

        while (iterations < MAX_ITERATIONS) {
            iterations++

            val ifStartMatch = IF_START_PATTERN.find(result) ?: break
            val ifStartIndex = ifStartMatch.range.first
            val conditionVar = ifStartMatch.groupValues[1]

            val ifEndIndex = findMatchingEndIf(result, ifStartIndex)
            if (ifEndIndex == -1) {
                Log.w(TAG, "No matching {{/if}} for: $conditionVar")
                break
            }

            // 提取 if 块内容（从 {{#if ...}} 后面到 {{/if}} 前）
            val ifBlockContent = result.substring(ifStartMatch.range.last + 1, ifEndIndex)
            val (ifContent, elseContent) = parseIfElseBranches(ifBlockContent)

            // 计算条件值
            val conditionValue = context[conditionVar]
            val shouldRender = when (conditionValue) {
                is Boolean -> conditionValue
                is String -> conditionValue.isNotBlank()
                is Number -> conditionValue.toDouble() != 0.0
                is Collection<*> -> conditionValue.isNotEmpty()
                null -> false
                else -> true
            }

            // 替换整个 if 块（{{/if}} 长度是 7）
            val replacement = if (shouldRender) ifContent else elseContent
            result = result.substring(0, ifStartIndex) + replacement + result.substring(ifEndIndex + 7)
        }

        return result
    }

    /**
     * 从指定位置开始，找到匹配的 {{/if}}
     *
     * 核心逻辑：
     * - depth 从 1 开始（当前 if 自己算第一层）
     * - 遇到 {{#if}} -> depth++
     * - 遇到 {{/if}} -> depth--
     * - depth == 0 时匹配结束
     */
    private fun findMatchingEndIf(template: String, startIndex: Int): Int {
        var depth = 1
        var currentIndex = template.indexOf("}}", startIndex) + 2

        while (currentIndex < template.length) {
            val nextIf = template.indexOf("{{#if", currentIndex)
            val nextEnd = template.indexOf("{{/if}}", currentIndex)

            when {
                nextEnd == -1 -> return -1
                nextIf != -1 && nextIf < nextEnd -> {
                    depth++
                    val ifEnd = template.indexOf("}}", nextIf)
                    if (ifEnd == -1) return -1
                    currentIndex = ifEnd + 2
                }
                else -> {
                    depth--
                    if (depth == 0) return nextEnd
                    currentIndex = nextEnd + 7
                }
            }
        }

        return -1
    }

    /**
     * 解析 if 块内容，分离 if 分支和 else 分支
     *
     * 核心逻辑：
     * - depth = 0 表示当前层级
     * - 只有 depth == 0 时的 {{else}} 才是当前层级的 else
     */
    private fun parseIfElseBranches(blockContent: String): Pair<String, String> {
        var depth = 0
        var index = 0

        while (index < blockContent.length) {
            when {
                blockContent.startsWith("{{#if", index) -> {
                    depth++
                    val ifEnd = blockContent.indexOf("}}", index)
                    if (ifEnd == -1) break
                    index = ifEnd + 2
                }
                blockContent.startsWith("{{/if}}", index) -> {
                    depth--
                    index += 7
                }
                blockContent.startsWith("{{else}}", index) && depth == 0 -> {
                    val ifContent = blockContent.substring(0, index)
                    val elseContent = blockContent.substring(index + 8)
                    return Pair(ifContent, elseContent)
                }
                else -> index++
            }
        }

        return Pair(blockContent, "")
    }

    /**
     * 处理循环块
     */
    private fun processLoops(template: String, context: Map<String, Any>): String {
        return EACH_PATTERN.replace(template) { matchResult ->
            val listVar = matchResult.groupValues[1]
            val itemTemplate = matchResult.groupValues[2]

            val listValue = context[listVar]
            val items = when (listValue) {
                is List<*> -> listValue
                is Set<*> -> listValue.toList()
                is Array<*> -> listValue.toList()
                else -> {
                    Log.w(TAG, "Variable $listVar is not a collection: $listValue")
                    return@replace ""
                }
            }

            items.mapIndexed { index, item ->
                val itemContext = mutableMapOf<String, Any>(
                    "index" to index,
                    "first" to (index == 0),
                    "last" to (index == items.size - 1)
                )

                if (item is Map<*, *>) {
                    @Suppress("UNCHECKED_CAST")
                    (item as Map<String, Any>).forEach { (k, v) ->
                        itemContext[k] = v
                    }
                } else {
                    itemContext["this"] = item ?: ""
                }

                var renderedItem = processSimpleVariables(itemTemplate, itemContext)
                renderedItem = THIS_PATTERN.replace(renderedItem) { item?.toString() ?: "" }
                renderedItem
            }.joinToString("")
        }
    }

    private fun processExpressions(template: String, context: Map<String, Any>): String {
        return EXPRESSION_PATTERN.replace(template) { matchResult ->
            evaluateExpression(matchResult.groupValues[1].trim(), context)
        }
    }

    private fun processVariablesWithDefaults(template: String, context: Map<String, Any>): String {
        return VARIABLE_WITH_DEFAULT_PATTERN.replace(template) { matchResult ->
            val varName = matchResult.groupValues[1]
            val defaultValue = matchResult.groupValues[2]
            val value = context[varName]
            if (value != null && value.toString().isNotBlank()) TemplateEscaper.escapeIfString(value) else defaultValue
        }
    }

    private fun processSimpleVariables(template: String, context: Map<String, Any>): String {
        return VARIABLE_PATTERN.replace(template) { matchResult ->
            val varName = matchResult.groupValues[1]
            // P0-5: 变量值转义，防止用户可控字符串（{{...}} / system: / tool: / ignore 等）注入模板
            TemplateEscaper.escapeIfString(context[varName])
        }
    }

    private fun validateRequiredVariables(
        definitions: List<PromptVariable>,
        context: Map<String, Any>
    ): List<String> {
        return definitions
            .filter { it.required && it.defaultValue == null }
            .filter { it.name !in context || context[it.name] == null }
            .map { it.name }
    }

    private fun mergeWithDefaults(
        context: Map<String, Any>,
        definitions: List<PromptVariable>
    ): Map<String, Any> {
        val result = context.toMutableMap()
        definitions.forEach { def ->
            if (def.name !in result && def.defaultValue != null) {
                result[def.name] = parseDefaultValue(def.defaultValue, def.type)
            }
        }
        return result
    }

    private fun parseDefaultValue(value: String, type: VariableType): Any {
        return when (type) {
            VariableType.BOOLEAN -> value.toBooleanStrictOrNull() ?: false
            VariableType.NUMBER -> value.toIntOrNull() ?: value.toDoubleOrNull() ?: 0
            else -> value
        }
    }

    private fun evaluateExpression(expression: String, context: Map<String, Any>): String {
        return try {
            var expr = expression
            context.forEach { (key, value) -> expr = expr.replace(key, value.toString()) }
            when {
                expr.contains("+") && expr.all { it.isDigit() || it == '+' || it.isWhitespace() } ->
                    expr.split("+").map { it.trim().toInt() }.sum().toString()
                expr.contains("-") && expr.count { it == '-' } == 1 ->
                    expr.split("-").map { it.trim().toInt() }.let { it[0] - it[1] }.toString()
                else -> expr
            }
        } catch (e: Exception) {
            Log.w(TAG, "Expression evaluation failed: $expression")
            expression
        }
    }

    fun extractVariables(templateString: String): Set<String> {
        val variables = mutableSetOf<String>()
        VARIABLE_PATTERN.findAll(templateString).forEach { variables.add(it.groupValues[1]) }
        VARIABLE_WITH_DEFAULT_PATTERN.findAll(templateString).forEach { variables.add(it.groupValues[1]) }
        IF_START_PATTERN.findAll(templateString).forEach { variables.add(it.groupValues[1]) }
        EACH_PATTERN.findAll(templateString).forEach { variables.add(it.groupValues[1]) }
        return variables
    }
}

data class RenderResult(
    val success: Boolean,
    val result: String,
    val errors: List<String> = emptyList()
) {
    fun getOrThrow(): String {
        if (!success) throw PromptRenderException(errors.joinToString("; "))
        return result
    }
}

class PromptRenderException(message: String) : Exception(message)
