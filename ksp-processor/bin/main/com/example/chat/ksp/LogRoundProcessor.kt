package com.example.chat.ksp

import com.example.chat.annotations.LogRound
import com.example.chat.annotations.RoundType
import com.google.devtools.ksp.KspExperimental
import com.google.devtools.ksp.getAnnotationsByType
import com.google.devtools.ksp.processing.*
import com.google.devtools.ksp.symbol.*
import com.google.devtools.ksp.validate
import com.squareup.kotlinpoet.*
import com.squareup.kotlinpoet.ksp.toTypeName
import com.squareup.kotlinpoet.ksp.writeTo

/**
 * KSP 处理器 - 处理 @LogRound 注解
 *
 * 为带有 @LogRound 注解的 suspend 函数生成带日志记录的包装函数
 */
class LogRoundProcessor(
    private val codeGenerator: CodeGenerator,
    private val logger: KSPLogger
) : SymbolProcessor {

    override fun process(resolver: Resolver): List<KSAnnotated> {
        val symbols = resolver.getSymbolsWithAnnotation(LogRound::class.qualifiedName!!)
            .filterIsInstance<KSFunctionDeclaration>()

        if (!symbols.iterator().hasNext()) {
            return emptyList()
        }

        val fileSpecBuilder = FileSpec.builder(
            packageName = "com.example.chat.core.response.logging",
            fileName = "LogRoundGenerated"
        ).addImport("com.example.chat.infra.logging", "ChatLogger")
            .addImport("com.example.chat.core.response", "ResponseMetadata")
            .addImport("com.example.chat.core.response", "RoundLogEntry")
            .addImport("com.example.chat.core.response", "RoundLogCollector")
            .addImport("kotlinx.coroutines", "withContext")
            .addImport("kotlinx.coroutines", "Dispatchers")

        val deferredSymbols = mutableListOf<KSAnnotated>()

        for (function in symbols) {
            if (!function.validate()) {
                deferredSymbols.add(function)
                continue
            }

            try {
                val generatedFunction = generateLoggingWrapper(function)
                fileSpecBuilder.addFunction(generatedFunction)
            } catch (e: Exception) {
                logger.error("Failed to generate wrapper for ${function.simpleName}: ${e.message}", function)
            }
        }

        if (fileSpecBuilder.members.isNotEmpty()) {
            fileSpecBuilder.build().writeTo(codeGenerator, aggregating = false)
        }

        return deferredSymbols
    }

    @OptIn(KspExperimental::class)
    private fun generateLoggingWrapper(function: KSFunctionDeclaration): FunSpec {
        val annotation = function.getAnnotationsByType(LogRound::class).first()
        val roundType = annotation.type.name

        val functionName = function.simpleName.asString()
        val wrapperName = "${functionName}WithLogging"

        val isSuspend = function.modifiers.contains(Modifier.SUSPEND)

        val builder = FunSpec.builder(wrapperName)
            .addModifiers(KModifier.PUBLIC)
            .addParameter("messageId", String::class)
            .addParameter("chatLogger", ClassName("com.example.chat.infra.logging", "ChatLogger"))

        // Add original parameters
        function.parameters.forEach { param ->
            val paramName = param.name?.asString() ?: "param"
            val paramType = param.type.resolve().toTypeName()
            builder.addParameter(paramName, paramType)
        }

        // Set return type
        val returnType = function.returnType?.resolve()?.toTypeName()
        if (returnType != null) {
            builder.returns(returnType)
        }

        if (isSuspend) {
            builder.addModifiers(KModifier.SUSPEND)
        }

        // Build function body
        val codeBuilder = CodeBlock.builder()
        codeBuilder.add("val startTime = System.currentTimeMillis()\n")

        // Call original function
        val paramNames = function.parameters.map { it.name?.asString() ?: "param" }
        codeBuilder.add("val result = $functionName(${paramNames.joinToString(", ")})\n")

        // Log the call
        codeBuilder.add("""
            |val processingTimeMs = System.currentTimeMillis() - startTime
            |chatLogger.saveCompleteLog(
            |    messageId = messageId,
            |    requestUrl = "",
            |    requestMethod = "POST",
            |    requestBody = null,
            |    responseStatusCode = 200,
            |    responseBody = null,
            |    intentType = com.example.chat.core.intent.IntentType.CHAT,
            |    modelUsed = "",
            |    processingTimeMs = processingTimeMs,
            |    tokensUsed = 0,
            |    roundType = "$roundType",
            |    roundIndex = 0
            |)
            |return result
        """.trimMargin())

        builder.addCode(codeBuilder.build())

        return builder.build()
    }
}

class LogRoundProcessorProvider : SymbolProcessorProvider {
    override fun create(environment: SymbolProcessorEnvironment): SymbolProcessor {
        return LogRoundProcessor(environment.codeGenerator, environment.logger)
    }
}
