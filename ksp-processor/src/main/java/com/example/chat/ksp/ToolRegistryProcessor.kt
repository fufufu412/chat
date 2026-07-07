package com.example.chat.ksp

import com.example.chat.annotations.Tool
import com.example.chat.annotations.ToolMethod
import com.example.chat.annotations.ToolParam
import com.google.devtools.ksp.KspExperimental
import com.google.devtools.ksp.getAnnotationsByType
import com.google.devtools.ksp.processing.*
import com.google.devtools.ksp.symbol.*
import com.google.devtools.ksp.validate
import com.squareup.kotlinpoet.*
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.ksp.writeTo

/**
 * KSP 处理器 - 处理 @Tool / @ToolMethod / @ToolParam 注解
 *
 * 自动生成 GeneratedToolRegistry，包含：
 * 1. methodToClass: 方法名→工具类名映射
 * 2. displayInfo: 方法名→灵动岛展示信息映射
 * 3. paramDisplayInfo: 方法名→参数展示信息映射
 * 4. getToolDefinitionsJson(): LLM 工具 JSON Schema
 */
class ToolRegistryProcessor(
    private val codeGenerator: CodeGenerator,
    private val logger: KSPLogger
) : SymbolProcessor {

    private var invoked = false

    override fun process(resolver: Resolver): List<KSAnnotated> {
        if (invoked) return emptyList()

        val toolClasses = resolver.getSymbolsWithAnnotation(Tool::class.qualifiedName!!)
            .filterIsInstance<KSClassDeclaration>()
            .toList()

        if (toolClasses.isEmpty()) return emptyList()

        val deferred = mutableListOf<KSAnnotated>()
        val validClasses = mutableListOf<ToolClassInfo>()

        for (cls in toolClasses) {
            if (!cls.validate()) {
                deferred.add(cls)
                continue
            }
            try {
                val info = extractToolClassInfo(cls)
                if (info != null) validClasses.add(info)
            } catch (e: Exception) {
                logger.error("Failed to process ${cls.simpleName.asString()}: ${e.message}", cls)
            }
        }

        if (validClasses.isNotEmpty()) {
            generateRegistry(validClasses)
            invoked = true
        }

        return deferred
    }

    // ===================== 数据模型 =====================

    private data class ToolClassInfo(
        val name: String,           // 注册名，如 "AccessibilityTool"
        val category: String,       // 默认分类
        val methods: List<ToolMethodInfo>
    )

    private data class ToolMethodInfo(
        val methodName: String,     // 函数名（或 @ToolMethod.name 覆盖）
        val title: String,          // 灵动岛标题
        val description: String,    // LLM 描述
        val category: String,       // 最终分类（方法级 > 类级）
        val params: List<ToolParamInfo>,
        val mcpAppUri: String       // MCP App UI 资源 URI（空 = 不触发）
    )

    private data class ToolParamInfo(
        val name: String,           // 参数名（优先 @ToolParam.name）
        val description: String,    // @ToolParam.description
        val jsonType: String,       // JSON Schema 类型
        val required: Boolean,      // 是否必需
        val defaultValue: String?   // 默认值
    )

    // ===================== 提取注解信息 =====================

    @OptIn(KspExperimental::class)
    private fun extractToolClassInfo(cls: KSClassDeclaration): ToolClassInfo? {
        val toolAnno = cls.getAnnotationsByType(Tool::class).firstOrNull() ?: return null

        val methods = cls.getAllFunctions()
            .filter { it.getAnnotationsByType(ToolMethod::class).any() }
            .mapNotNull { extractMethodInfo(it, toolAnno.category) }
            .toList()

        if (methods.isEmpty()) {
            logger.warn("@Tool class ${cls.simpleName.asString()} has no @ToolMethod methods", cls)
            return null
        }

        return ToolClassInfo(
            name = toolAnno.name,
            category = toolAnno.category,
            methods = methods
        )
    }

    @OptIn(KspExperimental::class)
    private fun extractMethodInfo(func: KSFunctionDeclaration, classCategory: String): ToolMethodInfo? {
        val methodAnno = func.getAnnotationsByType(ToolMethod::class).firstOrNull() ?: return null
        val funcName = func.simpleName.asString()

        val methodName = methodAnno.name.ifEmpty { funcName }
        val category = methodAnno.category.ifEmpty { classCategory }

        // 过滤 Continuation 参数（suspend 函数）
        val params = func.parameters
            .filter { !isContinuationParam(it) }
            .map { extractParamInfo(it) }

        return ToolMethodInfo(
            methodName = methodName,
            title = methodAnno.title,
            description = methodAnno.description,
            category = category,
            params = params,
            mcpAppUri = methodAnno.mcpAppUri
        )
    }

    @OptIn(KspExperimental::class)
    private fun extractParamInfo(param: KSValueParameter): ToolParamInfo {
        val toolParam = param.getAnnotationsByType(ToolParam::class).firstOrNull()
        val paramName = toolParam?.name ?: param.name?.asString() ?: "param"
        val defaultValue = toolParam?.defaultValue
        val description = toolParam?.description ?: ""
        val typeOverride = toolParam?.type ?: ""

        val resolvedType = param.type.resolve()
        val jsonType = typeOverride.ifEmpty { null } ?: inferJsonType(resolvedType)

        return ToolParamInfo(
            name = paramName,
            description = description,
            jsonType = jsonType,
            required = defaultValue.isNullOrEmpty(),
            defaultValue = defaultValue?.ifEmpty { null }
        )
    }

    // ===================== 类型推断 =====================

    private fun inferJsonType(type: KSType): String {
        val name = type.declaration.qualifiedName?.asString() ?: return "string"
        return when (name) {
            "kotlin.Int", "kotlin.Long", "kotlin.Short", "kotlin.Byte",
            "java.lang.Integer", "java.lang.Long" -> "integer"
            "kotlin.Double", "kotlin.Float",
            "java.lang.Double", "java.lang.Float" -> "number"
            "kotlin.Boolean", "java.lang.Boolean" -> "boolean"
            else -> "string"
        }
    }

    private fun isContinuationParam(param: KSValueParameter): Boolean {
        val typeName = param.type.resolve().declaration.qualifiedName?.asString() ?: return false
        return typeName == "kotlin.coroutines.Continuation"
    }

    // ===================== 代码生成 =====================

    private fun generateRegistry(classes: List<ToolClassInfo>) {
        val allMethods = classes.flatMap { cls ->
            cls.methods.map { method -> cls.name to method }
        }

        val fileSpec = FileSpec.builder("com.example.chat.generated", "GeneratedToolRegistry")
            .addType(buildRegistryObject(allMethods))
            .build()

        fileSpec.writeTo(codeGenerator, aggregating = true)
        logger.info("Generated GeneratedToolRegistry with ${allMethods.size} tool methods")
    }

    private fun buildRegistryObject(
        allMethods: List<Pair<String, ToolMethodInfo>>
    ): TypeSpec {
        val displayEntryClass = TypeSpec.classBuilder("DisplayEntry")
            .addModifiers(KModifier.DATA)
            .primaryConstructor(
                FunSpec.constructorBuilder()
                    .addParameter("title", String::class)
                    .addParameter("description", String::class)
                    .addParameter("category", String::class)
                    .build()
            )
            .addProperty(PropertySpec.builder("title", String::class).initializer("title").build())
            .addProperty(PropertySpec.builder("description", String::class).initializer("description").build())
            .addProperty(PropertySpec.builder("category", String::class).initializer("category").build())
            .build()

        val paramDisplayEntryClass = TypeSpec.classBuilder("ParamDisplayEntry")
            .addModifiers(KModifier.DATA)
            .primaryConstructor(
                FunSpec.constructorBuilder()
                    .addParameter("name", String::class)
                    .addParameter("description", String::class)
                    .addParameter("jsonType", String::class)
                    .build()
            )
            .addProperty(PropertySpec.builder("name", String::class).initializer("name").build())
            .addProperty(PropertySpec.builder("description", String::class).initializer("description").build())
            .addProperty(PropertySpec.builder("jsonType", String::class).initializer("jsonType").build())
            .build()

        return TypeSpec.objectBuilder("GeneratedToolRegistry")
            .addKdoc("KSP 自动生成 - 请勿手动修改\n\n包含工具方法→类映射、灵动岛展示信息、参数展示信息、LLM JSON Schema")
            .addType(displayEntryClass)
            .addType(paramDisplayEntryClass)
            .addProperty(buildMethodToClassProperty(allMethods))
            .addProperty(buildDisplayInfoProperty(allMethods))
            .addProperty(buildParamDisplayInfoProperty(allMethods))
            .addProperty(buildMcpAppUriProperty(allMethods))
            .addFunction(buildToolDefinitionsJsonFunction(allMethods))
            .build()
    }

    /**
     * 生成 methodToClass 映射
     */
    private fun buildMethodToClassProperty(
        allMethods: List<Pair<String, ToolMethodInfo>>
    ): PropertySpec {
        val mapType = Map::class.asClassName().parameterizedBy(String::class.asClassName(), String::class.asClassName())

        val entries = allMethods.joinToString(",\n        ") { (className, method) ->
            "\"${method.methodName}\" to \"$className\""
        }

        return PropertySpec.builder("methodToClass", mapType)
            .initializer("mapOf(\n        $entries\n    )")
            .build()
    }

    /**
     * 生成 displayInfo 映射
     */
    private fun buildDisplayInfoProperty(
        allMethods: List<Pair<String, ToolMethodInfo>>
    ): PropertySpec {
        val displayEntryType = ClassName("com.example.chat.generated", "GeneratedToolRegistry", "DisplayEntry")
        val mapType = Map::class.asClassName().parameterizedBy(String::class.asClassName(), displayEntryType)

        val initializer = CodeBlock.builder()
            .add("mapOf(\n")
        allMethods.forEachIndexed { index, (_, method) ->
            val suffix = if (index < allMethods.size - 1) "," else ""
            initializer.add(
                "    %S to %T(%S, %S, %S)$suffix\n",
                method.methodName,
                displayEntryType,
                method.title,
                method.description,
                method.category
            )
        }
        initializer.add(")")

        return PropertySpec.builder("displayInfo", mapType)
            .initializer(initializer.build())
            .build()
    }

    /**
     * 生成 paramDisplayInfo 映射
     */
    private fun buildParamDisplayInfoProperty(
        allMethods: List<Pair<String, ToolMethodInfo>>
    ): PropertySpec {
        val paramDisplayEntryType = ClassName("com.example.chat.generated", "GeneratedToolRegistry", "ParamDisplayEntry")
        val listType = List::class.asClassName().parameterizedBy(paramDisplayEntryType)
        val mapType = Map::class.asClassName().parameterizedBy(String::class.asClassName(), listType)

        val initializer = CodeBlock.builder()
            .add("mapOf(\n")
        allMethods.forEachIndexed { index, (_, method) ->
            val suffix = if (index < allMethods.size - 1) "," else ""
            initializer.add("    %S to listOf(", method.methodName)
            method.params.forEachIndexed { pIndex, param ->
                val pSuffix = if (pIndex < method.params.size - 1) ", " else ""
                initializer.add(
                    "%T(%S, %S, %S)$pSuffix",
                    paramDisplayEntryType,
                    param.name,
                    param.description,
                    param.jsonType
                )
            }
            initializer.add(")$suffix\n")
        }
        initializer.add(")")

        return PropertySpec.builder("paramDisplayInfo", mapType)
            .initializer(initializer.build())
            .build()
    }

    /**
     * 生成 mcpAppUri 映射（方法名 → MCP App UI 资源 URI）
     * 仅包含声明了 mcpAppUri 的方法，空字符串不包含
     */
    private fun buildMcpAppUriProperty(
        allMethods: List<Pair<String, ToolMethodInfo>>
    ): PropertySpec {
        val mapType = Map::class.asClassName().parameterizedBy(String::class.asClassName(), String::class.asClassName())

        val entries = allMethods
            .filter { (_, method) -> method.mcpAppUri.isNotEmpty() }
            .joinToString(",\n        ") { (_, method) ->
                "\"${method.methodName}\" to \"${method.mcpAppUri}\""
            }

        return PropertySpec.builder("mcpAppUri", mapType)
            .initializer("mapOf(\n        $entries\n    )")
            .build()
    }

    /**
     * 生成 getToolDefinitionsJson() 方法
     */
    private fun buildToolDefinitionsJsonFunction(
        allMethods: List<Pair<String, ToolMethodInfo>>
    ): FunSpec {
        val jsonBuilder = StringBuilder()
        jsonBuilder.append("[\n")

        allMethods.forEachIndexed { index, (_, method) ->
            jsonBuilder.append("  {\n")
            jsonBuilder.append("    \"type\": \"function\",\n")
            jsonBuilder.append("    \"function\": {\n")
            jsonBuilder.append("      \"name\": \"${escapeJson(method.methodName)}\",\n")
            jsonBuilder.append("      \"description\": \"${escapeJson(method.description)}\",\n")
            jsonBuilder.append("      \"parameters\": {\n")
            jsonBuilder.append("        \"type\": \"object\",\n")

            // properties
            jsonBuilder.append("        \"properties\": {\n")
            method.params.forEachIndexed { pIndex, param ->
                jsonBuilder.append("          \"${escapeJson(param.name)}\": {")
                jsonBuilder.append("\"type\": \"${param.jsonType}\"")
                if (param.description.isNotEmpty()) {
                    jsonBuilder.append(", \"description\": \"${escapeJson(param.description)}\"")
                }
                if (param.defaultValue != null) {
                    // 数字类型直接输出，字符串加引号
                    val defaultVal = if (param.jsonType == "integer" || param.jsonType == "number") {
                        param.defaultValue
                    } else if (param.jsonType == "boolean") {
                        param.defaultValue
                    } else {
                        "\"${escapeJson(param.defaultValue)}\""
                    }
                    jsonBuilder.append(", \"default\": $defaultVal")
                }
                jsonBuilder.append("}")
                if (pIndex < method.params.size - 1) jsonBuilder.append(",")
                jsonBuilder.append("\n")
            }
            jsonBuilder.append("        },\n")

            // required
            val requiredParams = method.params.filter { it.required }.map { "\"${escapeJson(it.name)}\"" }
            jsonBuilder.append("        \"required\": [${requiredParams.joinToString(", ")}]\n")

            jsonBuilder.append("      }\n")
            jsonBuilder.append("    }\n")
            jsonBuilder.append("  }")
            if (index < allMethods.size - 1) jsonBuilder.append(",")
            jsonBuilder.append("\n")
        }

        jsonBuilder.append("]")

        val jsonString = jsonBuilder.toString()
            .replace("$", "\${'$'}")  // 转义 KotlinPoet 的 $ 符号

        return FunSpec.builder("getToolDefinitionsJson")
            .addKdoc("返回所有工具的 JSON Schema，兼容 OpenAI function calling 格式")
            .returns(String::class)
            .addStatement("return %S", jsonString)
            .build()
    }

    // ===================== 转义辅助 =====================

    private fun escapeJson(s: String): String {
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
    }
}

class ToolRegistryProcessorProvider : SymbolProcessorProvider {
    override fun create(environment: SymbolProcessorEnvironment): SymbolProcessor {
        return ToolRegistryProcessor(environment.codeGenerator, environment.logger)
    }
}
