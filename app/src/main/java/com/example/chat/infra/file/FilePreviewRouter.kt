package com.example.chat.infra.file

import android.content.Context
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.example.chat.R
import com.seapeak.docviewer.DocViewerActivity
import com.seapeak.docviewer.config.DocConfig
import com.seapeak.docviewer.config.DocPageConfig
import java.io.File

/**
 * 统一文件预览路由
 *
 * 所有非 PDF/HTML 的本地文件预览统一走这里，底层调用 AndroidDocViewer 库
 * （基于 docxjs/PDF.js/SheetJS/pptx-preview/markdown-it 的 JS 渲染引擎）。
 *
 * 支持的格式（与 AndroidDocViewer 一致）：
 * - Office: doc/docx/xls/xlsx/ppt/pptx
 * - Markdown: md/markdown
 * - 文本/代码: txt/json/xml/csv/yaml/yml/properties/ini/conf/java/kt/js/ts/css/html/sql/sh/py 等
 *
 * 使用示例：
 * ```
 * // 有磁盘文件
 * FilePreviewRouter.previewFile(context, "/sdcard/doc.docx", "文档.docx")
 *
 * // 有内存内容（先写到缓存文件）
 * val tmpFile = FilePreviewRouter.writeTempFile(context, "SKILL.md", mdContent)
 * FilePreviewRouter.previewFile(context, tmpFile.absolutePath, "SKILL.md")
 * ```
 */
object FilePreviewRouter {

    /**
     * 启动文件预览。如果文件路径能被 DocConfig.fromFile 解析，则走 AndroidDocViewer；
     * 否则弹 Toast 提示不支持。
     *
     * @param context 任意 Context
     * @param filePath 文件绝对路径
     * @param title 顶部栏标题，传 null 时使用文件名
     * @return true 表示已启动；false 表示格式不支持
     */
    fun previewFile(context: Context, filePath: String, title: String? = null): Boolean {
        val docConfig = DocConfig.fromFile(filePath)
        if (docConfig == null) {
            Toast.makeText(context, "不支持的文件格式", Toast.LENGTH_SHORT).show()
            return false
        }
        val pageConfig = createMorandiPageConfig(context, docConfig, title ?: File(filePath).name)
        DocViewerActivity.start(context, pageConfig)
        return true
    }

    /**
     * 把内存内容写到缓存目录的临时文件，返回临时文件。
     * 调用方应在合适时机清理（见 [cleanupTempPreviewFiles]）。
     */
    fun writeTempFile(context: Context, fileName: String, content: String): File {
        val dir = File(context.cacheDir, "file_preview_tmp").apply { mkdirs() }
        // 同名文件加随机后缀避免冲突
        val safeName = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val tmp = File(dir, "${System.currentTimeMillis()}_$safeName")
        tmp.writeText(content)
        return tmp
    }

    /**
     * 清理所有缓存的预览临时文件（建议在应用退出或定期调用）
     */
    fun cleanupTempPreviewFiles(context: Context) {
        val dir = File(context.cacheDir, "file_preview_tmp")
        if (dir.exists()) {
            dir.listFiles()?.forEach { it.delete() }
        }
    }

    /**
     * 创建莫兰迪浅色主题的 DocPageConfig：米色顶部栏 + 深灰文字
     */
    private fun createMorandiPageConfig(context: Context, docConfig: DocConfig, title: String): DocPageConfig {
        val morandiBg = ContextCompat.getColor(context, R.color.morandi_bg)
        val morandiText = ContextCompat.getColor(context, R.color.morandi_text_primary)
        return DocPageConfig(
            docConfig = docConfig,
            title = title,
            statusBarColor = morandiBg,
            toolbarColor = morandiBg,
            titleTextColor = morandiText,
            iconTintColor = morandiText,
            showBackButton = true,
            showMoreMenu = true,
            enableThirdPartyOpen = false,
            enableDownload = false
        )
    }
}