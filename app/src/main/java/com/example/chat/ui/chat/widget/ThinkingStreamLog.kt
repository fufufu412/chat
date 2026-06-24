package com.example.chat.ui.chat.widget

/**
 * UI 终端日志数据层（无 View 依赖）
 *
 * 维护当前 typing 气泡终端区的"行缓冲"。三类行：
 * - THOUGHT：推理模型 reasoning_content 流（按行折叠，连续 chunk 合并到最后一行）
 * - CONTENT：assistant content 流（同样按行合并）
 * - TOOL  ：ReAct 工具事件（每条独立成行；状态变化时替换最后一行）
 * - ERROR ：错误（独立成行）
 *
 * 行环形上限 [MAX_LINES]，避免长 thinking 推爆内存 / TextView measure。
 */
class ThinkingStreamLog {

    enum class Level { THOUGHT, CONTENT, TOOL, ERROR, INFO }

    data class Line(val level: Level, val text: String)

    private val lines = ArrayDeque<Line>()

    companion object {
        const val MAX_LINES = 200
        /** 单行长度上限，超过强制软换行（避免 TextView measure 爆栈） */
        const val MAX_LINE_LEN = 240
    }

    fun snapshot(): List<Line> = lines.toList()

    fun clear() { lines.clear() }

    /** 整行追加（独立成行，不与上一行合并） */
    fun appendLine(level: Level, text: String) {
        for (chunk in softWrap(text)) {
            push(Line(level, chunk))
        }
    }

    /**
     * 流式增量：若最后一行的 level 相同则合并追加，否则起新行；
     * 内嵌 '\n' 触发新行；超长行自动软换行。
     */
    fun appendChunk(level: Level, chunk: String) {
        if (chunk.isEmpty()) return
        val parts = chunk.split('\n')
        parts.forEachIndexed { idx, piece ->
            if (piece.isNotEmpty()) mergeOrPush(level, piece)
            // 除最后一个分片外，每个分片末尾都是一个换行 → 起新行
            if (idx < parts.lastIndex) push(Line(level, ""))
        }
    }

    /** 用新行替换最后一条 level 匹配的行（用于工具事件状态翻转：Loading → Success/Error） */
    fun replaceLastOfLevel(level: Level, text: String) {
        val idx = indexOfLastByLevel(level)
        val wrapped = softWrap(text)
        if (idx < 0) {
            wrapped.forEach { push(Line(level, it)) }
            return
        }
        // 移除原行（可能是单行）
        lines.removeAt(idx)
        // 把新行插回原位置
        wrapped.forEachIndexed { offset, t ->
            lines.add(idx + offset, Line(level, t))
        }
        trim()
    }

    private fun mergeOrPush(level: Level, piece: String) {
        if (piece.isEmpty()) return
        val last = lines.lastOrNull()
        if (last != null && last.level == level && last.text.length < MAX_LINE_LEN) {
            val merged = last.text + piece
            // 末尾合并：若合并后超长，按 MAX_LINE_LEN 切回去
            lines.removeLast()
            for (chunk in softWrap(merged)) {
                push(Line(level, chunk))
            }
        } else {
            for (chunk in softWrap(piece)) {
                push(Line(level, chunk))
            }
        }
    }

    private fun indexOfLastByLevel(level: Level): Int {
        for (i in lines.indices.reversed()) {
            if (lines[i].level == level) return i
        }
        return -1
    }

    private fun push(line: Line) {
        lines.addLast(line)
        trim()
    }

    private fun trim() {
        while (lines.size > MAX_LINES) lines.removeFirst()
    }

    private fun softWrap(text: String): List<String> {
        if (text.length <= MAX_LINE_LEN) return listOf(text)
        val out = ArrayList<String>(text.length / MAX_LINE_LEN + 1)
        var i = 0
        while (i < text.length) {
            val end = minOf(i + MAX_LINE_LEN, text.length)
            out.add(text.substring(i, end))
            i = end
        }
        return out
    }
}
