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

    /** 匹配围栏代码块 ```...```（含语言标识与跨行），清理换行时需保护其内部内容 */
    private val FENCED_CODE = Regex("""```[\s\S]*?```""")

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
        markwon.setMarkdown(textView, preprocessInlineLatex(cleanupNewlines(raw)))
    }

    /**
     * 清理模型回复中的意外换行：把仅含空白的行清空，将 3 个及以上连续换行折叠为
     * 最多一个空行，并去掉首尾空白。围栏代码块内的内容原样保留（占位保护），
     * 避免破坏代码缩进与空行。
     */
    private fun cleanupNewlines(input: String): String {
        if (input.isEmpty()) return input

        val codeBlocks = mutableListOf<String>()
        val withPlaceholders = FENCED_CODE.replace(input) { m ->
            codeBlocks.add(m.value)
            "\u0000CB${codeBlocks.size - 1}\u0000"
        }

        var cleaned = withPlaceholders
            .replace(Regex("""(?m)^[ \t]+$"""), "")   // 仅含空白的行清空，便于后续折叠
            .replace(Regex("""\n{3,}"""), "\n\n")       // 折叠多余空行，最多保留一个空行
            .trim()

        codeBlocks.forEachIndexed { i, block ->
            cleaned = cleaned.replace("\u0000CB${i}\u0000", block)
        }
        return cleaned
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
