package com.example.chat.core.agent.tool

import com.example.chat.core.agent.tool.builtin.BuiltinToolNames
import com.example.chat.core.protocol.ToolCall

/**
 * 工具并发策略：判定同轮次多个 tool_call 能否并行执行。
 *
 * 规则：
 * 1. 内建元工具（finish / ask_user / delegate_tasks / load_skill）永远串行；
 * 2. 会修改设备状态或文件内容的写工具，按资源路径分组，同路径串行；
 * 3. checkEnvironment 必须串行（Termux 端状态探测，并发会触发多次就绪检查浪费资源）；
 * 4. execute / executeScript 允许并发（Termux 端 RUN_COMMAND service 内部会按到达顺序
 *    排队执行，但 Android 端每个 execute 用独立 UUID requestId + hashCode 作
 *    PendingIntent requestCode，不会覆盖；详见 [TermuxExecutor.sendIntent]）；
 * 5. 其余工具默认并发。
 *
 * 注意：设备写操作在 [ToolExecutor] 内部还会被 [deviceMutex] 串行化，
 * 本层分组只是减少无意义的并发调度。
 */
object ToolConcurrencyPolicy {

    /** 已知的写工具集合（会修改外部状态）。 */
    private val WRITE_TOOLS = setOf(
        // 设备操控
        "tap", "longPress", "inputText", "swipe",
        "a11yTap", "a11yLongPress", "a11ySwipe", "a11yInputText",
        "pressBack", "pressHome",
        "globalAction", "clickByText", "scrollToFind",
        // 文件写操作
        "createFile", "writeFile", "appendFile", "deleteFile", "moveFile", "copyFile"
    )

    /**
     * Termux 工具中必须串行的子集。
     *
     * 只有 checkEnvironment（一次 Termux 端就绪状态探测）保留串行：
     *  - 并发触发会产生 N 个探测 Intent，浪费 Termux 端资源；
     *  - 探测结果会写 SharedPreferences 缓存，N 个并发写无意义但能正确收敛。
     *
     * execute / executeScript 不在此集合里 —— 它们的回调靠 UUID requestId 隔离，
     * 并发是安全的（见 [TermuxExecutor.sendIntent] 的 requestId.hashCode() 用法）。
     */
    private val TERMUX_SERIAL_TOOLS = setOf("checkEnvironment")

    /**
     * 将 tool_call 列表分组。
     *
     * @return 每个组内的 tool_call 要么串行执行，要么可并发执行。
     *         调用方应顺序处理各组；组内若为并发组则并行执行。
     */
    fun group(toolCalls: List<ToolCall>, writeConflictDetection: Boolean): List<ToolGroup> {
        if (toolCalls.size <= 1) {
            return toolCalls.map { ToolGroup.Serial(listOf(it)) }
        }

        val groups = mutableListOf<ToolGroup>()
        val readBuffer = mutableListOf<ToolCall>()
        val writeBuffers = mutableMapOf<String, MutableList<ToolCall>>()

        fun flushReadBuffer() {
            if (readBuffer.isNotEmpty()) {
                groups.add(ToolGroup.Concurrent(readBuffer.toList()))
                readBuffer.clear()
            }
        }

        fun flushWriteBuffers() {
            writeBuffers.values.forEach { list ->
                if (list.isNotEmpty()) {
                    // 同一资源路径的写工具串行执行
                    groups.add(ToolGroup.Serial(list.toList()))
                }
            }
            writeBuffers.clear()
        }

        fun flushNonBuiltin() {
            flushReadBuffer()
            flushWriteBuffers()
        }

        for (toolCall in toolCalls) {
            val name = toolCall.function.name
            when {
                name in BuiltinToolNames.ALL -> {
                    // 内建工具强制打断当前分组，单独串行
                    flushNonBuiltin()
                    groups.add(ToolGroup.Serial(listOf(toolCall)))
                }
                name in TERMUX_SERIAL_TOOLS -> {
                    // checkEnvironment 等状态探测工具串行（避免 N 次重复探测）
                    flushNonBuiltin()
                    groups.add(ToolGroup.Serial(listOf(toolCall)))
                }
                name in WRITE_TOOLS -> {
                    readBuffer.clear() // 写工具前不要与读工具同批并发
                    val key = if (writeConflictDetection) resourceKeyOf(toolCall) else name
                    writeBuffers.getOrPut(key) { mutableListOf() }.add(toolCall)
                }
                else -> {
                    flushWriteBuffers() // 读工具前先把写工具刷掉
                    readBuffer.add(toolCall)
                }
            }
        }
        flushNonBuiltin()

        return groups
    }

    /**
     * 从工具参数中提取资源标识（path / filePath / fileName / url 等）。
     * 提取失败时回退到工具名，使同工具名串行。
     */
    private fun resourceKeyOf(toolCall: ToolCall): String {
        val args = toolCall.function.arguments
        if (args.isBlank()) return toolCall.function.name
        return try {
            val obj = com.google.gson.JsonParser.parseString(args).asJsonObject
            val candidates = listOf("path", "filePath", "file_name", "fileName", "url", "uri", "target")
            for (key in candidates) {
                if (obj.has(key)) {
                    val value = obj.get(key)
                    if (value != null && !value.isJsonNull) {
                        return value.asString?.takeIf { it.isNotBlank() } ?: toolCall.function.name
                    }
                }
            }
            toolCall.function.name
        } catch (e: Exception) {
            toolCall.function.name
        }
    }

    /** 工具分组结果。 */
    sealed class ToolGroup(val toolCalls: List<ToolCall>) {
        /** 组内串行执行。 */
        class Serial(toolCalls: List<ToolCall>) : ToolGroup(toolCalls)

        /** 组内可并发执行。 */
        class Concurrent(toolCalls: List<ToolCall>) : ToolGroup(toolCalls)
    }
}
