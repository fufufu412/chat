package com.example.chat.ui.chat.adapter

import android.content.Context
import android.widget.TextView
import io.noties.markwon.Markwon
import io.noties.markwon.ext.latex.JLatexMathPlugin
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin
import io.noties.markwon.ext.tables.TablePlugin
import io.noties.markwon.inlineparser.MarkwonInlineParserPlugin
import io.noties.markwon.linkify.LinkifyPlugin

/**
 * 聊天气泡的 Markdown / LaTeX 渲染器。
 *
 * 设计要点：
 * - LaTeX 插件默认会创建线程池，因此 Markwon 实例必须全局复用，
 *   绝不能 per-bind / per-ViewHolder 创建。这里用 [forContext] 缓存单例。
 * - 支持：标题、加粗、列表、引用、代码块（等宽灰底）、表格、删除线、
 *   链接识别、块级公式 $$...$$、行内公式（经预处理后的 $$...$$）。
 */
object MarkdownRenderer {

    @Volatile
    private var instance: Markwon? = null

    /** 公式字号：与气泡正文 15sp 对齐（按屏幕密度换算为 px） */
    private const val LATEX_TEXT_SIZE_SP = 15f

    /** 匹配块级公式 $$...$$（含跨行） */
    private val BLOCK_LATEX = Regex("""\$\$[\s\S]*?\$\$""")

    /** 匹配行内单 $...$：内部非空、不含 $ 与换行，避免误吞货币/跨行 */
    private val INLINE_LATEX = Regex("""\$([^$\n]+?)\$""")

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
     * 会先做行内公式预处理（单 $ -> $$），再交给 Markwon。
     */
    fun setMarkdown(textView: TextView, raw: String) {
        val markwon = forContext(textView.context)
        markwon.setMarkdown(textView, preprocessInlineLatex(raw))
    }

    /**
     * 行内公式预处理：把单美元 `$...$` 包成 `$$...$$`，以便 Markwon 的 inline LaTeX 识别。
     *
     * Markwon 的 inline LaTeX 只认同行的 `$$...$$`，不认单个 `$`，而模型常输出
     * `$n=12$`、`$k$` 这类行内写法。这里做保守转换：
     * - 已成对的块级 `$$...$$` 先占位保留，避免被单 $ 规则二次包裹。
     * - 仅转换同一行内成对、内部不含换行/美元符的单 `$...$`。
     */
    private fun preprocessInlineLatex(input: String): String {
        if (!input.contains('$')) return input

        val blocks = mutableListOf<String>()
        val withPlaceholders = BLOCK_LATEX.replace(input) { m ->
            blocks.add(m.value)
            "\u0000LB${blocks.size - 1}\u0000"
        }

        val converted = INLINE_LATEX.replace(withPlaceholders) { m ->
            "$$${m.groupValues[1]}$$"
        }

        var result = converted
        blocks.forEachIndexed { i, block ->
            result = result.replace("\u0000LB${i}\u0000", block)
        }
        return result
    }

    private fun build(appContext: Context): Markwon {
        val latexSizePx = LATEX_TEXT_SIZE_SP * appContext.resources.displayMetrics.scaledDensity
        return Markwon.builder(appContext)
            // 行内解析插件：inline LaTeX 的前置依赖
            .usePlugin(MarkwonInlineParserPlugin.create())
            .usePlugin(TablePlugin.create(appContext))
            .usePlugin(StrikethroughPlugin.create())
            .usePlugin(LinkifyPlugin.create())
            .usePlugin(
                JLatexMathPlugin.create(latexSizePx) { builder ->
                    builder.inlinesEnabled(true)
                    builder.blocksEnabled(true)
                }
            )
            .build()
    }
}
