package com.example.chat.core.prompt

import android.util.Log
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Prompt 模板渲染引擎
 *
 * 支持的模板语法：
 * 1. 简单变量替换：{{variableName}}
 * 2. 条件渲染：{{#if condition}}...{{/if}}
 * 3. 循环渲染：{{#each items}}...{{/each}}
 * 4. 默认值：{{variableName|defaultValue}}
 * 5. 表达式计算：{{=expression}}
 */
@Singleton
class PromptTemplateEngine @Inject constructor() {

    companion object {
        private const val TAG = "PromptTemplateEngine"

        // 变量匹配正则：{{variableName}}
        private val VARIABLE_PATTERN = Regex("""\{\{(\w+)\}\}""")

        // 带默认值的变量匹配：{{variableName|defaultValue}}
        private val VARIABLE_WITH_DEFAULT_PATTERN = Regex("""\{\{(\w+)\|([^}]*)\}\}""")

        // 条件块匹配：{{#if condition}}...{{/if}}
        private val IF_PATTERN = Regex("""\{\{#if\s+(\w+)\}\}([\s\S]*?)\{\{/if\}\}""")

        // 循环块匹配：{{#each items}}...{{/each}}
        private val EACH_PATTERN = Regex("""\{\{#each\s+(\w+)\}\}([\s\S]*?)\{\{/each\}\}""")

        // 循环内当前项：{{this}} 或 {{.}}
        private val THIS_PATTERN = Regex("""\{\{(this|\.)\}\}""")

        // 表达式匹配：{{=expression}}
        private val EXPRESSION_PATTERN = Regex("""\{\{=(.+?)\}\}""")
    }

    /**
     * 渲染模板
     *
     * @param template 模板对象
     * @param context 渲染上下文（变量名 -> 值）
     * @return 渲染后的字符串
     */
    fun render(template: PromptTemplate, context: Map<String, Any>): RenderResult {
        return render(template.template, context, template.variables)
    }

    /**
     * 渲染模板字符串
     *
     * @param templateString 模板字符串
     * @param context 渲染上下文
     * @param variableDefinitions 变量定义（可选，用于验证）
     * @return 渲染结果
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

            // 3.1 处理条件块
            result = processConditionals(result, mergedContext)

            // 3.2 处理循环块
            result = processLoops(result, mergedContext)

            // 3.3 处理表达式
            result = processExpressions(result, mergedContext)

            // 3.4 处理带默认值的变量
            result = processVariablesWithDefaults(result, mergedContext)

            // 3.5 处理简单变量
            result = processSimpleVariables(result, mergedContext)

            RenderResult(
                success = true,
                result = result.trim()
            )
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
     * 验证必填变量
     */
    private fun validateRequiredVariables(
        definitions: List<PromptVariable>,
        context: Map<String, Any>
    ): List<String> {
        return definitions
            .filter { it.required && it.defaultValue == null }
            .filter { it.name !in context || context[it.name] == null }
            .map { it.name }
    }

    /**
     * 合并默认值
     */
    private fun mergeWithDefaults(
        context: Map<String, Any>,
        definitions: List<PromptVariable>
    ): Map<String, Any> {
        val result = context.toMutableMap()

        definitions.forEach { def ->
            if (def.name !in result && def.defaultValue != null) {
                result[def.name] = def.defaultValue
            }
        }

        return result
    }

    /**
     * 处理条件块
     */
    private fun processConditionals(template: String, context: Map<String, Any>): String {
        return IF_PATTERN.replace(template) { matchResult ->
            val conditionVar = matchResult.groupValues[1]
            val content = matchResult.groupValues[2]

            val conditionValue = context[conditionVar]
            val shouldRender = when (conditionValue) {
                is Boolean -> conditionValue
                is String -> conditionValue.isNotBlank()
                is Number -> conditionValue.toDouble() != 0.0
                is Collection<*> -> conditionValue.isNotEmpty()
                null -> false
                else -> true
            }

            if (shouldRender) content else ""
        }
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
                // 为每个项创建上下文
                val itemContext = mutableMapOf<String, Any>(
                    "index" to index,
                    "first" to (index == 0),
                    "last" to (index == items.size - 1)
                )

                // 如果项是 Map，展开其属性
                if (item is Map<*, *>) {
                    @Suppress("UNCHECKED_CAST")
                    (item as Map<String, Any>).forEach { (k, v) ->
                        itemContext[k.toString()] = v
                    }
                } else {
                    itemContext["this"] = item ?: ""
                }

                // 渲染项模板
                var renderedItem = itemTemplate
                renderedItem = processSimpleVariables(renderedItem, itemContext)
                renderedItem = THIS_PATTERN.replace(renderedItem) { item?.toString() ?: "" }
                renderedItem
            }.joinToString("")
        }
    }

    /**
     * 处理表达式
     */
    private fun processExpressions(template: String, context: Map<String, Any>): String {
        return EXPRESSION_PATTERN.replace(template) { matchResult ->
            val expression = matchResult.groupValues[1].trim()
            evaluateExpression(expression, context)
        }
    }

    /**
     * 处理带默认值的变量
     */
    private fun processVariablesWithDefaults(template: String, context: Map<String, Any>): String {
        return VARIABLE_WITH_DEFAULT_PATTERN.replace(template) { matchResult ->
            val varName = matchResult.groupValues[1]
            val defaultValue = matchResult.groupValues[2]

            val value = context[varName]
            if (value != null && value.toString().isNotBlank()) {
                value.toString()
            } else {
                defaultValue
            }
        }
    }

    /**
     * 处理简单变量
     */
    private fun processSimpleVariables(template: String, context: Map<String, Any>): String {
        return VARIABLE_PATTERN.replace(template) { matchResult ->
            val varName = matchResult.groupValues[1]
            context[varName]?.toString() ?: ""
        }
    }

    /**
     * 计算表达式
     * 支持简单的算术和字符串操作
     */
    private fun evaluateExpression(expression: String, context: Map<String, Any>): String {
        return try {
            // 替换表达式中的变量
            var expr = expression
            context.forEach { (key, value) ->
                expr = expr.replace(key, value.toString())
            }

            // 简单的字符串操作
            when {
                expr.contains("+") && expr.all { it.isDigit() || it == '+' || it.isWhitespace() } -> {
                    expr.split("+").map { it.trim().toInt() }.sum().toString()
                }
                expr.contains("-") && expr.count { it == '-' } == 1 -> {
                    val parts = expr.split("-").map { it.trim().toInt() }
                    (parts[0] - parts[1]).toString()
                }
                else -> expr
            }
        } catch (e: Exception) {
            Log.w(TAG, "Expression evaluation failed: $expression")
            expression
        }
    }

    /**
     * 提取模板中使用的所有变量名
     */
    fun extractVariables(templateString: String): Set<String> {
        val variables = mutableSetOf<String>()

        // 提取简单变量
        VARIABLE_PATTERN.findAll(templateString).forEach {
            variables.add(it.groupValues[1])
        }

        // 提取带默认值的变量
        VARIABLE_WITH_DEFAULT_PATTERN.findAll(templateString).forEach {
            variables.add(it.groupValues[1])
        }

        // 提取条件变量
        IF_PATTERN.findAll(templateString).forEach {
            variables.add(it.groupValues[1])
        }

        // 提取循环变量
        EACH_PATTERN.findAll(templateString).forEach {
            variables.add(it.groupValues[1])
        }

        return variables
    }
}

/**
 * 渲染结果
 */
data class RenderResult(
    val success: Boolean,
    val result: String,
    val errors: List<String> = emptyList()
) {
    /**
     * 获取渲染结果，如果失败则抛出异常
     */
    fun getOrThrow(): String {
        if (!success) {
            throw PromptRenderException(errors.joinToString("; "))
        }
        return result
    }
}

/**
 * Prompt 渲染异常
 */
class PromptRenderException(message: String) : Exception(message)
