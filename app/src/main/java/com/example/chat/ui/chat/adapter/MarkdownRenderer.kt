package com.example.chat.ui.chat.adapter

import android.content.Context
import android.text.Spannable
import android.text.util.Linkify
import android.widget.TextView
import io.noties.markwon.AbstractMarkwonPlugin
import io.noties.markwon.Markwon
import io.noties.markwon.ext.latex.JLatexMathPlugin
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin
import io.noties.markwon.ext.tables.TablePlugin
import io.noties.markwon.inlineparser.MarkwonInlineParserPlugin

/**
 * 聊天气泡的 Markdown / LaTeX 渲染器。
 *
 * 设计要点：
 * - LaTeX 插件默认会创建线程池，因此 Markwon 实例必须全局复用，
 *   绝不能 per-bind / per-ViewHolder 创建。这里用 [forContext] 缓存单例。
 * - 渲染前的清理换行 / 行内 LaTeX 升级已抽至 [MarkdownPreprocessor]，
 *   供分句层复用同一组"md 原子块"识别正则。
 * - 支持：标题、加粗、列表、引用、代码块（等宽灰底）、表格、删除线、
 *   链接识别、块级公式 $$...$$、行内公式（经预处理后的 $$...$$）。
 */
object MarkdownRenderer {

    @Volatile
    private var instance: Markwon? = null

    /** 公式字号：与气泡正文 15sp 对齐（按屏幕密度换算为 px） */
    private const val LATEX_TEXT_SIZE_SP = 15f

    /** 匹配真正的 HTTP/HTTPS URL，排除包名、文件路径等 */
    private val HTTP_URL_PATTERN = Regex("""https?://[^\s<>"{}|\\^`\[\]]+""")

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
     * 会先清理意外换行，再做行内公式预处理（单 $ -> $$），最后交给 Markwon。
     */
    fun setMarkdown(textView: TextView, raw: String) {
        val markwon = forContext(textView.context)
        val prepared = MarkdownPreprocessor.upgradeInlineLatex(
            MarkdownPreprocessor.normalizeNewlines(raw)
        )
        markwon.setMarkdown(textView, prepared)
    }

    private fun build(appContext: Context): Markwon {
        val latexSizePx = LATEX_TEXT_SIZE_SP * appContext.resources.displayMetrics.scaledDensity
        return Markwon.builder(appContext)
            // 行内解析插件：inline LaTeX 的前置依赖
            .usePlugin(MarkwonInlineParserPlugin.create())
            .usePlugin(TablePlugin.create(appContext))
            .usePlugin(StrikethroughPlugin.create())
            // 自定义 URL 链接插件：只识别 HTTP/HTTPS，排除包名和文件路径
            .usePlugin(object : AbstractMarkwonPlugin() {
                override fun afterSetText(textView: TextView) {
                    val text = textView.text
                    if (text is Spannable) {
                        Linkify.addLinks(text, HTTP_URL_PATTERN.toPattern(), null)
                    }
                }
            })
            .usePlugin(
                JLatexMathPlugin.create(latexSizePx) { builder ->
                    builder.inlinesEnabled(true)
                    builder.blocksEnabled(true)
                }
            )
            .build()
    }
}
