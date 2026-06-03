package com.example.chat.ui.chat.adapter

import android.content.Context
import android.text.Spanned
import android.util.Log
import android.util.LruCache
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

    /** Spanned 缓存容量, 32 条足以覆盖单会话当前可见窗口 + 流式 token 增量 */
    private const val CACHE_SIZE = 32

    /** raw -> 已渲染 Spanned 的 LRU 缓存(按 content hash 索引) */
    private val cache = LruCache<Int, Spanned>(CACHE_SIZE)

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
            val cacheKey = raw.hashCode()
            val cached = cache.get(cacheKey)
            if (cached != null) {
                textView.setText(cached, TextView.BufferType.SPANNABLE)
                return
            }
            val markwon = forContext(textView.context)
            val prepared = MarkdownPreprocessor.preprocess(raw)
            val spanned = markwon.toMarkdown(prepared)
            // Markwon 4.x 的 toMarkdown 返回 Spanned; 不可变快照, 可安全共享
            if (spanned is Spanned) {
                cache.put(cacheKey, spanned)
            }
            textView.setText(spanned, TextView.BufferType.SPANNABLE)
        } catch (t: Throwable) {
            // 兜底渲染:把原文塞回去,不让坏 LaTeX / 坏 md 毁掉整条消息
            Log.w(TAG, "Markdown render failed, fallback to raw text", t)
            textView.text = raw
        }
    }

    private fun build(appContext: Context): Markwon {
        val latexSizePx = LATEX_TEXT_SIZE_SP * appContext.resources.displayMetrics.scaledDensity
        return Markwon.builder(appContext)
            // 行内解析插件:inline LaTeX 的前置依赖
            .usePlugin(MarkwonInlineParserPlugin.create())
            .usePlugin(TablePlugin.create(appContext))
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
}
