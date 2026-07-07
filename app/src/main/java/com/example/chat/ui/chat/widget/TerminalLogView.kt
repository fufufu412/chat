package com.example.chat.ui.chat.widget

import android.content.Context
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.AbsoluteSizeSpan
import android.text.style.CharacterStyle
import android.text.style.ForegroundColorSpan
import android.text.style.MetricAffectingSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.util.AttributeSet
import android.util.TypedValue
import androidx.appcompat.widget.AppCompatTextView

/**
 * 类终端日志视图（苹果 / Chrome devtools 风格）
 *
 * - 奶白底（由外部 bg_terminal.xml 提供）
 * - 按 [ThinkingStreamLog.Level] 区分排版语言：思考用 serif italic，工具调用用 monospace bold，
 *   最终回复用 sans-serif 正文，避免只靠颜色区分导致的视觉扁平
 * - 自动滚到底，只读
 *
 * 设计为 dumb view：本身只负责把 [ThinkingStreamLog.Line] 列表渲染到 spannable，
 * 不持有 log 状态。每帧调用 [render] 整体重绘；流式高频写入由调用方做节流。
 */
class TerminalLogView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : AppCompatTextView(context, attrs, defStyleAttr) {

    companion object {
        // ───── 配色（白底，莫兰迪体系）─────
        private const val COLOR_THOUGHT_TEXT = 0xFF9AA0A6.toInt()
        private const val COLOR_THOUGHT_PREFIX = 0xFFBDB7A4.toInt()
        private const val COLOR_CONTENT_TEXT = 0xFF2C2C2E.toInt()
        private const val COLOR_CONTENT_PREFIX = 0xFF8B9A82.toInt()
        private const val COLOR_TOOL_TEXT = 0xFF6E7F66.toInt()
        private const val COLOR_TOOL_PREFIX = 0xFF8B9A82.toInt()
        private const val COLOR_ERROR_TEXT = 0xFFA67373.toInt()
        private const val COLOR_ERROR_PREFIX = 0xFFC79B9B.toInt()
        private const val COLOR_INFO_TEXT = 0xFF6E7176.toInt()
        private const val COLOR_INFO_PREFIX = 0xFFB0B0B0.toInt()

        // ───── 字号（sp）─────
        /** 思考流：内心独白，比正文小，弱化呈现 */
        private const val SIZE_THOUGHT_SP = 11f
        /** 内容流：最终回复正在生成，主信息，最大 */
        private const val SIZE_CONTENT_SP = 12.5f
        /** 工具/错误：代码执行感，与正文中和 */
        private const val SIZE_TOOL_SP = 11.5f
        private const val SIZE_INFO_SP = 11f
        /** 前缀图标比正文略小，做层级 */
        private const val SIZE_PREFIX_SP = 10f

        // ───── 字体族名（TypefaceSpan 接受系统字体族字符串）─────
        private const val FAMILY_MONO = "monospace"      // 工具 / 错误
        private const val FAMILY_SERIF = "serif"          // 思考（衬线 + 斜体 → 手写笔记感）
        private const val FAMILY_SANS = "sans-serif"      // 内容 / 信息
        private const val FAMILY_SANS_MEDIUM = "sans-serif-medium"
    }

    /** 将 sp 转为像素，供 AbsoluteSizeSpan 使用（必须是 px） */
    private val Float.spPx: Int
        get() = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, this, resources.displayMetrics
        ).toInt()

    init {
        // 行间距用 sp 倍率（避免大字号挤小字号），不在 View 级别锁字体——按行分别设置
        setLineSpacing(2f, 1.20f)
        setTextColor(COLOR_CONTENT_TEXT)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, SIZE_CONTENT_SP)  // fallback 默认
        movementMethod = android.text.method.ScrollingMovementMethod.getInstance()
        isFocusable = false
        // 启用可点击 + 长按：ScrollingMovementMethod 需要 View 接收 touch 事件
        // 才能处理拖动滚动；悬浮放大时用户可触摸滑动查看内容
        isClickable = true
        isLongClickable = true
        includeFontPadding = false
    }

    /**
     * 整体重绘所有行。空列表时清空显示。
     *
     * @param preserveScroll 是否保留当前 scrollY。
     * - false（默认）：强制滚到底，用于**流式追加**场景（scheduleRender）。
     *   TextView 设置 text 后会立刻把 scrollY 重置为 0，必须 post 一帧再
     *   用"内边距修正"后的高度算 target，避免最后一行被 paddingBottom 遮住。
     * - true：保留当前 scrollY，用于**整体重渲染**场景（bind / restoreState）。
     *   设置 text 前先抓 scrollY，layout 完成后回写，避免重渲染造成的滚动跳变
     *   （用户感知为终端组件"消失一段时间之后再出现"）。
     *
     * 性能：内部记录"上次渲染签名"，签名未变时直接 return，避免 setText 触发的
     * measure/layout/draw 全链路重计算。ViewHolder 层已有同样短路，这里是
     * 兜底防御（防止直接被调用）。
     */
    fun render(lines: List<ThinkingStreamLog.Line>, preserveScroll: Boolean = false) {
        val sig = contentSignature(lines)
        if (sig == lastSignature && lines.isNotEmpty()) return
        lastSignature = sig
        if (lines.isEmpty()) {
            text = ""
            return
        }
        val sb = SpannableStringBuilder()
        lines.forEachIndexed { i, line ->
            renderPrefix(sb, line.level)
            renderBody(sb, line)
            if (i != lines.lastIndex) sb.append('\n')
        }
        if (preserveScroll) {
            // 设置 text 会把 scrollY 重置为 0，先抓当前值，layout 完成后回写
            val savedScrollY = scrollY
            text = sb
            post { restoreScrollY(savedScrollY) }
        } else {
            text = sb
            // 滚到底：等待 layout 完成后用"内边距修正"后的高度计算 scrollY，
            // 否则最后一行会被 paddingBottom 遮住
            post { scrollToBottom() }
        }
    }

    /** 上次渲染内容签名：行数 XOR 末行 hash（与 ViewHolder 的逻辑保持一致） */
    private var lastSignature: Long = 0L

    private fun contentSignature(lines: List<ThinkingStreamLog.Line>): Long {
        if (lines.isEmpty()) return -1L
        val last = lines.last()
        val lastHash = (last.text.hashCode().toLong() shl 32) xor last.level.ordinal.toLong()
        return lines.size.toLong() xor lastHash
    }

    /**
     * 把保存的 scrollY 恢复到当前 layout 上限之内。
     *
     * 新内容可能比旧内容短，原 savedScrollY 可能超过新最大滚动距离，
     * 所以必须 clamp 到 [0, maxScroll]。
     */
    private fun restoreScrollY(savedScrollY: Int) {
        val layout = layout ?: return
        val lineCount = layout.lineCount
        if (lineCount <= 0) return
        val textBottom = layout.getLineBottom(lineCount - 1)
        val innerHeight = height - paddingTop - paddingBottom
        val maxScroll = (textBottom - innerHeight).coerceAtLeast(0)
        scrollTo(0, savedScrollY.coerceIn(0, maxScroll))
    }

    /**
     * 滚到最后一行**完全可见**。
     *
     * 关键：可视文本区 = `height - paddingTop - paddingBottom`，
     * 直接用 `lineTop - height` 会少滚一个 paddingBottom 的距离，
     * 导致最后一行被底部 padding 盖住。
     */
    private fun scrollToBottom() {
        val layout = layout ?: return
        val lineCount = layout.lineCount
        if (lineCount <= 0) return
        // getLineBottom 已包含 lineSpacingExtra（最后一行也算），比 getLineTop(lineCount) 更稳
        val textBottom = layout.getLineBottom(lineCount - 1)
        val innerHeight = height - paddingTop - paddingBottom
        val target = (textBottom - innerHeight).coerceAtLeast(0)
        scrollTo(0, target)
    }

    private fun renderPrefix(sb: SpannableStringBuilder, level: ThinkingStreamLog.Level) {
        val start = sb.length
        sb.append(prefixOf(level))
        val end = sb.length
        sb.setSpan(ForegroundColorSpan(prefixColorOf(level)), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(AbsoluteSizeSpan(SIZE_PREFIX_SP.spPx), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        // 前缀统一用 sans-serif medium，与下方正文族无关——视觉上"图标"而非"文字"
        sb.setSpan(TypefaceSpan(FAMILY_SANS_MEDIUM), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        // 时尚薯风格：白色阴影描边，保证在彩色药丸背景上仍清晰
        sb.setSpan(ShadowStyleSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    private fun renderBody(sb: SpannableStringBuilder, line: ThinkingStreamLog.Line) {
        val start = sb.length
        sb.append(line.text)
        val end = sb.length

        // 颜色
        sb.setSpan(ForegroundColorSpan(textColorOf(line.level)), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        // 字号
        sb.setSpan(AbsoluteSizeSpan(sizeOf(line.level).spPx), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        // 字体族
        sb.setSpan(TypefaceSpan(familyOf(line.level)), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        // 字重 / 样式
        val styleSpan = styleOf(line.level)
        if (styleSpan != Typeface.NORMAL) {
            sb.setSpan(StyleSpan(styleSpan), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        // 时尚薯风格：白色阴影描边，保证在彩色药丸背景上仍清晰
        sb.setSpan(ShadowStyleSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    /**
     * 前缀图标：尽量保持视觉宽度一致（两字符位），避免对齐错乱。
     */
    private fun prefixOf(level: ThinkingStreamLog.Level): String = when (level) {
        ThinkingStreamLog.Level.THOUGHT -> "• "
        ThinkingStreamLog.Level.CONTENT -> "› "
        ThinkingStreamLog.Level.TOOL    -> "▸ "
        ThinkingStreamLog.Level.ERROR   -> "● "
        ThinkingStreamLog.Level.INFO    -> "· "
    }

    private fun textColorOf(level: ThinkingStreamLog.Level): Int = when (level) {
        ThinkingStreamLog.Level.THOUGHT -> COLOR_THOUGHT_TEXT
        ThinkingStreamLog.Level.CONTENT -> COLOR_CONTENT_TEXT
        ThinkingStreamLog.Level.TOOL    -> COLOR_TOOL_TEXT
        ThinkingStreamLog.Level.ERROR   -> COLOR_ERROR_TEXT
        ThinkingStreamLog.Level.INFO    -> COLOR_INFO_TEXT
    }

    private fun prefixColorOf(level: ThinkingStreamLog.Level): Int = when (level) {
        ThinkingStreamLog.Level.THOUGHT -> COLOR_THOUGHT_PREFIX
        ThinkingStreamLog.Level.CONTENT -> COLOR_CONTENT_PREFIX
        ThinkingStreamLog.Level.TOOL    -> COLOR_TOOL_PREFIX
        ThinkingStreamLog.Level.ERROR   -> COLOR_ERROR_PREFIX
        ThinkingStreamLog.Level.INFO    -> COLOR_INFO_PREFIX
    }

    private fun sizeOf(level: ThinkingStreamLog.Level): Float = when (level) {
        ThinkingStreamLog.Level.THOUGHT -> SIZE_THOUGHT_SP
        ThinkingStreamLog.Level.CONTENT -> SIZE_CONTENT_SP
        ThinkingStreamLog.Level.TOOL    -> SIZE_TOOL_SP
        ThinkingStreamLog.Level.ERROR   -> SIZE_TOOL_SP
        ThinkingStreamLog.Level.INFO    -> SIZE_INFO_SP
    }

    /**
     * 字体族：
     * - 思考 → 衬线（serif），配 italic 营造"内心独白"
     * - 工具 / 错误 → 等宽（monospace），代码执行的视觉语言
     * - 内容 / 信息 → 无衬线（sans-serif），常规正文
     */
    private fun familyOf(level: ThinkingStreamLog.Level): String = when (level) {
        ThinkingStreamLog.Level.THOUGHT -> FAMILY_SERIF
        ThinkingStreamLog.Level.CONTENT -> FAMILY_SANS
        ThinkingStreamLog.Level.TOOL    -> FAMILY_MONO
        ThinkingStreamLog.Level.ERROR   -> FAMILY_MONO
        ThinkingStreamLog.Level.INFO    -> FAMILY_SANS
    }

    /**
     * 字重 / 字形：
     * - 思考 → italic，弱化
     * - 工具 / 错误 → bold，强调"动作发生"
     * - 内容 / 信息 → normal
     */
    private fun styleOf(level: ThinkingStreamLog.Level): Int = when (level) {
        ThinkingStreamLog.Level.THOUGHT -> Typeface.ITALIC
        ThinkingStreamLog.Level.TOOL    -> Typeface.BOLD
        ThinkingStreamLog.Level.ERROR   -> Typeface.BOLD
        ThinkingStreamLog.Level.CONTENT -> Typeface.NORMAL
        ThinkingStreamLog.Level.INFO    -> Typeface.NORMAL
    }
}

/**
 * 文字阴影 Span：白色软阴影（dx=0, dy=0, radius=3）
 *
 * 时尚薯风格专用：让深色文字在彩色药丸背景上仍可清晰阅读，
 * 类似 web 中 text-shadow: 0 0 3px white 的效果。
 * 用 CharacterStyle 子类（不是 MetricAffectingSpan）避免触发额外的测量开销。
 */
private class ShadowStyleSpan : CharacterStyle() {
    override fun updateDrawState(tp: TextPaint) {
        // 半透明白色 + 较窄的 radius → 形成细腻描边，不抢戏
        tp.setShadowLayer(3f, 0f, 0f, 0x80FFFFFF.toInt())
    }
}
