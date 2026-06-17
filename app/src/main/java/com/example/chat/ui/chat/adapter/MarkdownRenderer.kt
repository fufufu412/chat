package com.example.chat.ui.chat.adapter

import android.content.Context
import android.graphics.Color
import android.text.Spanned
import android.util.Log
import android.util.LruCache
import android.widget.TextView
import io.noties.markwon.AbstractMarkwonPlugin
import io.noties.markwon.Markwon
import io.noties.markwon.core.MarkwonTheme
import io.noties.markwon.ext.latex.JLatexMathPlugin
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin
import io.noties.markwon.ext.tables.TablePlugin
import io.noties.markwon.ext.tables.TableTheme
import io.noties.markwon.inlineparser.MarkwonInlineParserPlugin
import io.noties.markwon.linkify.LinkifyPlugin
import androidx.core.graphics.toColorInt

/**
 * 聊天气泡的 Markdown / LaTeX 渲染器。
 *
 * 设计要点：
 * - LaTeX 插件默认会创建线程池，因此 Markwon 实例必须全局复用，
 *   绝不能 per-bind / per-ViewHolder 创建。这里用 [forContext] 缓存单例。
 * - 渲染前的清理换行 / 行内 LaTeX 升级已抽至 [MarkdownPreprocessor]。
 * - 支持：标题、加粗、列表、引用、代码块（等宽灰底）、表格、删除线、
 *   链接识别、块级公式 $$...$$、行内公式（经预处理后的 $$...$$）。
 * - 渲染失败时 [setMarkdown] 内部捕获异常并回退原始字符串,避免脏 LaTeX
 *   导致整条消息崩溃。
 * - Phase 3 轻量缓存:相同 raw 文本直接复用 [Spanned], 跳过 Markwon
 *   二次 parse,主要加速"同一条历史消息从 DB 回放"以及"流式增量 token"。
 */
object MarkdownRenderer {

    @Volatile
    private var instance: Markwon? = null

    /** 公式字号：与气泡正文 15sp 对齐（按屏幕密度换算为 px） */
    private const val LATEX_TEXT_SIZE_SP = 15f

    private const val TAG = "MarkdownRenderer"

    /** Spanned 缓存容量, 64 条覆盖流式增量 token + 历史消息回访 */
    private const val CACHE_SIZE = 64

    /** raw -> 已渲染 Spanned 的 LRU 缓存(按完整字符串索引，避免 hashCode 碰撞) */
    private val cache = LruCache<String, Spanned>(CACHE_SIZE)

    /**
     * 获取全局复用的 Markwon 实例。使用 applicationContext 避免持有 Activity。
     */
    fun forContext(context: Context): Markwon {
        return instance ?: synchronized(this) {
            instance ?: build(context.applicationContext).also { instance = it }
        }
    }

    /**
     * 将 Markdown / LaTeX 文本渲染到 [textView]。
     * 会先 [MarkdownPreprocessor.preprocess] 清理换行 / 保护代码块 / 升级行内 LaTeX,
     * 最后交给 Markwon。
     *
     * 异常安全:任何渲染期异常(LaTeX 编译失败、Markwon 解析异常等)
     * 都会被捕获并回退为原始纯文本,App 不崩。
     *
     * 缓存:同 [raw] 的二次渲染直接复用 [Spanned], 跳过 parse + span 构造。
     */
    fun setMarkdown(textView: TextView, raw: String) {
        try {
            val markwon = forContext(textView.context)
            val cached = cache.get(raw)
            if (cached != null) {
                // 必须走 setParsedMarkdown 而非 setText：TablePlugin.afterSetText()
                // 依赖此调用在 TextView 布局后重新测量表格列宽，否则表格文字重叠
                markwon.setParsedMarkdown(textView, cached)
                return
            }
            val prepared = MarkdownPreprocessor.preprocess(raw)
            val spanned = markwon.toMarkdown(prepared)
            if (spanned is Spanned) {
                cache.put(raw, spanned)
            }
            markwon.setParsedMarkdown(textView, spanned)
        } catch (t: Throwable) {
            Log.w(TAG, "Markdown render failed, fallback to raw text", t)
            textView.text = raw
        }
    }

    private fun build(appContext: Context): Markwon {
        val latexSizePx = LATEX_TEXT_SIZE_SP * appContext.resources.displayMetrics.scaledDensity
        val density = appContext.resources.displayMetrics.density
        return Markwon.builder(appContext)
            // 自定义主题插件：列表用浅色小圆点，标题缩小与正文更协调
            .usePlugin(BubbleThemePlugin(density))
            // 行内解析插件:inline LaTeX 的前置依赖
            .usePlugin(MarkwonInlineParserPlugin.create())
            // 表格：简约无边框风格，仅用背景色区分表头与数据行
            .usePlugin(
                TablePlugin.create(
                    TableTheme.Builder()
                        .tableBorderWidth(0)
                        .tableCellPadding((4 * density).toInt())
                        .tableOddRowBackgroundColor("#0D000000".toColorInt())
                        .tableEvenRowBackgroundColor(Color.TRANSPARENT)
                        .tableHeaderRowBackgroundColor("#14000000".toColorInt())
                        .build()
                )
            )
            .usePlugin(StrikethroughPlugin.create())
            // 官方 Linkify 插件:同时识别 http(s) / 邮件地址,
            // 由 LinkMovementMethod 触发 Intent.ACTION_VIEW
            .usePlugin(LinkifyPlugin.create())
            .usePlugin(
                JLatexMathPlugin.create(latexSizePx) { builder ->
                    builder.inlinesEnabled(true)
                    builder.blocksEnabled(true)
                }
            )
            .build()
    }

    /**
     * 聊天气泡专用主题插件。
     *
     * 简约风格：无分隔线、无标题下划线、柔和配色，
     * 适合气泡内紧凑显示。
     */
    private class BubbleThemePlugin(private val density: Float) : AbstractMarkwonPlugin() {

        override fun configureTheme(builder: MarkwonTheme.Builder) {
            // 列表项（圆点 & 数字）颜色：莫兰迪浅灰，视觉更柔和
            builder.listItemColor("#B0A89E".toColorInt())
            // 圆点更小（2dp），不抢视觉焦点
            builder.bulletWidth((2 * density).toInt())
            // 标题字号倍数：H1~H6 逐步递减，与正文 15.5sp 差距不大
            builder.headingTextSizeMultipliers(floatArrayOf(
                1.16f,  // H1 ≈ 18sp
                1.10f,  // H2 ≈ 17sp
                1.06f,  // H3 ≈ 16.5sp
                1.03f,  // H4 ≈ 16sp
                1.00f,  // H5 ≈ 15.5sp
                0.97f   // H6 ≈ 15sp
            ))
            // 移除标题下方分隔线
            builder.headingBreakHeight(0)
            // 移除 thematic break (---/***/___) 水平分隔线
            builder.thematicBreakHeight(0)
            // 引用块：左侧竖线更细更柔和
            builder.blockQuoteColor("#C0B8AE".toColorInt())
            builder.blockQuoteWidth((2 * density).toInt())
        }
    }
}
