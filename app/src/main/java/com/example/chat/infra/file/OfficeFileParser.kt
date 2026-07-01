package com.example.chat.infra.file

import android.content.Context
import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream

// OOXML (new format) - from poi-ooxml
import org.apache.poi.xwpf.usermodel.XWPFDocument
import org.apache.poi.xwpf.usermodel.XWPFParagraph
import org.apache.poi.xwpf.usermodel.XWPFTable
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.apache.poi.xslf.usermodel.XMLSlideShow
import org.apache.poi.xslf.usermodel.XSLFTextShape

// OLE2 (old format) - from poi-scratchpad
import org.apache.poi.hwpf.HWPFDocument
import org.apache.poi.hwpf.extractor.WordExtractor
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.hslf.usermodel.HSLFSlideShow
import org.apache.poi.hslf.usermodel.HSLFTextShape

/**
 * Office 文档解析：docx/doc/xlsx/xls/pptx/ppt，使用 Apache POI。
 *
 * 所有格式统一输出为 Markdown，在 UI 层通过 renderFileType="md" 走 marked.parse() 渲染，
 * 从而保留粗体、斜体、标题、表格等格式，而非纯文本。
 */
object OfficeFileParser {

    suspend fun parse(context: Context, uri: Uri, fileType: String): ParsedFileContent =
        withContext(Dispatchers.IO) {
            val text = context.contentResolver.openInputStream(uri)?.use { input ->
                when (fileType.lowercase()) {
                    "docx" -> extractDocx(input)
                    "doc"  -> extractDoc(input)
                    "xlsx" -> extractXlsx(input)
                    "xls"  -> extractXls(input)
                    "pptx" -> extractPptx(input)
                    "ppt"  -> extractPpt(input)
                    else   -> throw IllegalArgumentException("不支持的 Office 类型: $fileType")
                }
            } ?: throw IllegalStateException("无法读取 Office 文件")
            FileParser.truncate(text)
        }

    /**
     * 将 DOCX/DOC 转换为 HTML，用于 WebView 预览渲染。
     * 保留格式（粗体/斜体/标题/表格）和嵌入图片（base64 内联）。
     * 转换失败时返回 null，调用方应 fallback 到 Markdown 渲染。
     */
    suspend fun parseToHtml(context: Context, uri: Uri, fileType: String): String? =
        withContext(Dispatchers.IO) {
            try {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    when (fileType.lowercase()) {
                        "docx" -> convertDocxToHtml(input)
                        "doc"  -> convertDocToHtml(context, uri)
                        else   -> null
                    }
                }
            } catch (e: Exception) {
                null
            }
        }

    // ===== DOCX → HTML（保留格式 + 图片 base64 内联） =====

    /** 单张图片最大字节数，超过则跳过（避免 base64 过大导致 WebView 卡顿） */
    private val MAX_IMAGE_BYTES = 500 * 1024
    /** 总 base64 图片内容上限 */
    private val MAX_TOTAL_IMAGE_BYTES = 5L * 1024 * 1024

    private fun convertDocxToHtml(input: InputStream): String {
        XWPFDocument(input).use { doc ->
            val sb = StringBuilder()
            val totalImageBytesRef = LongArray(1)  // [0] = 累计图片字节数

            sb.append("""<!DOCTYPE html>
<html><head><meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=3.0">
<style>
body { font-family: -apple-system, 'Noto Sans SC', sans-serif; color: #4A4A4A; background: #FAFAFA; padding: 16px; line-height: 1.7; font-size: 14px; word-wrap: break-word; margin: 0; }
h1 { color: #3A3A3A; font-size: 22px; border-bottom: 1px solid #E0DCD8; padding-bottom: 8px; margin: 16px 0 8px; }
h2 { color: #3A3A3A; font-size: 18px; margin: 16px 0 8px; }
h3 { color: #3A3A3A; font-size: 16px; margin: 12px 0 6px; }
h4 { color: #3A3A3A; font-size: 15px; margin: 12px 0 6px; }
p { margin: 8px 0; }
table { border-collapse: collapse; width: 100%; margin: 12px 0; }
th, td { border: 1px solid #DDD8D3; padding: 8px 12px; text-align: left; font-size: 13px; }
th { background: #F2EDE8; font-weight: 500; }
img { max-width: 100%; border-radius: 8px; margin: 8px 0; display: block; }
</style></head><body>
""")

            // 段落
            for (para in doc.paragraphs) {
                val style = para.style ?: ""
                val tag = when {
                    style.startsWith("heading1") || style == "1" -> "h1"
                    style.startsWith("heading2") || style == "2" -> "h2"
                    style.startsWith("heading3") || style == "3" -> "h3"
                    style.startsWith("heading4") || style == "4" -> "h4"
                    else -> "p"
                }

                val content = buildRunHtml(para, totalImageBytesRef)
                if (content.isBlank() && !para.runs.any { it.embeddedPictures.isNotEmpty() }) continue

                sb.append("<$tag>").append(content).append("</$tag>\n")
            }

            // 表格
            for (table in doc.tables) {
                appendTableHtml(sb, table)
                sb.append("\n")
            }

            sb.append("</body></html>")
            return sb.toString()
        }
    }

    /**
     * 遍历段落中的 runs，构建 HTML 内容。
     * 文本 run 按格式标记粗体/斜体；图片 run 提取为 base64 内联。
     * [totalImageBytes] 为可变引用，用于累计已使用的图片字节数。
     */
    private fun buildRunHtml(
        para: XWPFParagraph,
        totalImageBytesRef: LongArray  // [0] = 当前累计值
    ): String {
        if (para.runs.isEmpty()) return escapeHtml(para.text ?: "")

        val content = StringBuilder()
        for (run in para.runs) {
            // 图片处理
            val pictures = run.embeddedPictures
            if (pictures.isNotEmpty()) {
                for (pic in pictures) {
                    val picData = pic.pictureData
                    if (picData.data.size > MAX_IMAGE_BYTES) {
                        content.append("<em style=\"color:#9E9E9E;\">[图片过大，无法预览]</em>")
                        continue
                    }
                    if (totalImageBytesRef[0] + picData.data.size > MAX_TOTAL_IMAGE_BYTES) {
                        content.append("<em style=\"color:#9E9E9E;\">[预览图片数量已达上限]</em>")
                        continue
                    }
                    val ext = picData.suggestFileExtension() ?: "png"
                    val mimeType = when (ext.lowercase()) {
                        "jpeg", "jpg" -> "image/jpeg"
                        "gif" -> "image/gif"
                        "bmp" -> "image/bmp"
                        else -> "image/png"
                    }
                    val base64 = Base64.encodeToString(picData.data, Base64.NO_WRAP)
                    content.append("<img src=\"data:$mimeType;base64,$base64\" />")
                    totalImageBytesRef[0] += picData.data.size
                }
                continue
            }

            // 文本处理
            val t = run.getText(0) ?: continue
            if (t.isBlank()) continue
            val escaped = escapeHtml(t)
            when {
                run.isBold && run.isItalic -> content.append("<strong><em>$escaped</em></strong>")
                run.isBold -> content.append("<strong>$escaped</strong>")
                run.isItalic -> content.append("<em>$escaped</em>")
                else -> content.append(escaped)
            }
        }
        return content.toString()
    }

    private fun appendTableHtml(sb: StringBuilder, table: XWPFTable) {
        sb.append("<table>")
        for ((rowIdx, row) in table.rows.withIndex()) {
            sb.append("<tr>")
            for (cell in row.tableCells) {
                val tag = if (rowIdx == 0) "th" else "td"
                val text = escapeHtml(cell.text.trim().replace("\n", " "))
                sb.append("<$tag>$text</$tag>")
            }
            sb.append("</tr>")
        }
        sb.append("</table>")
    }

    private fun escapeHtml(text: String): String {
        return text
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&#39;")
    }

    // ===== DOC → HTML（简单文本包裹，图片提取有限） =====

    private fun convertDocToHtml(context: Context, uri: Uri): String? {
        // 旧格式 .doc 图片提取复杂，先做文本 HTML 包裹
        return try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                HWPFDocument(input).use { doc ->
                    WordExtractor(doc).use { extractor ->
                        val paragraphs = extractor.paragraphText
                        val body = paragraphs.joinToString("</p>\n<p>") { escapeHtml(it) }
                        """<!DOCTYPE html>
<html><head><meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=3.0">
<style>
body { font-family: -apple-system, 'Noto Sans SC', sans-serif; color: #4A4A4A; background: #FAFAFA; padding: 16px; line-height: 1.7; font-size: 14px; word-wrap: break-word; margin: 0; }
p { margin: 8px 0; }
</style></head><body><p>$body</p></body></html>"""
                    }
                }
            }
        } catch (e: Exception) {
            null
        }
    }

    // ===== docx: 富 Markdown（粗体、斜体、标题、表格） =====

    private fun extractDocx(input: InputStream): String {
        XWPFDocument(input).use { doc ->
            val sb = StringBuilder()

            // 段落
            for (para in doc.paragraphs) {
                val runText = buildRunText(para)
                if (runText.isBlank()) continue

                val style = para.style ?: ""
                when {
                    style.startsWith("heading1") || style == "1" -> sb.append("# ")
                    style.startsWith("heading2") || style == "2" -> sb.append("## ")
                    style.startsWith("heading3") || style == "3" -> sb.append("### ")
                    style.startsWith("heading4") || style == "4" -> sb.append("#### ")
                }
                sb.append(runText).append("\n\n")
            }

            // 表格
            for (table in doc.tables) {
                appendTableMarkdown(sb, table)
                sb.append("\n")
            }

            return sb.toString().trimEnd()
        }
    }

    /**
     * 遍历段落中的 runs，按格式标记粗体/斜体为 Markdown 符号。
     * 如果 runs 为空（如仅含图片等），回退到 para.text。
     */
    private fun buildRunText(para: XWPFParagraph): String {
        if (para.runs.isEmpty()) return para.text ?: ""
        return para.runs.joinToString("") { run ->
            val t = run.getText(0) ?: return@joinToString ""
            when {
                run.isBold && run.isItalic -> "***$t***"
                run.isBold -> "**$t**"
                run.isItalic -> "*$t*"
                else -> t
            }
        }
    }

    private fun appendTableMarkdown(sb: StringBuilder, table: XWPFTable) {
        for ((rowIdx, row) in table.rows.withIndex()) {
            val cells = row.tableCells.map { cell ->
                cell.text.trim().replace("\n", " ").replace("|", "\\|")
            }
            sb.append("|").append(cells.joinToString("|") { " $it " }).append("|\n")
            if (rowIdx == 0) {
                sb.append("|").append(cells.joinToString("|") { " --- " }).append("|\n")
            }
        }
    }

    // ===== doc: 纯文本段落提取（修复乱码） =====

    private fun extractDoc(input: InputStream): String {
        HWPFDocument(input).use { doc ->
            WordExtractor(doc).use { extractor ->
                return extractor.paragraphText
                    .joinToString("\n\n")
                    .trimEnd()
            }
        }
    }

    // ===== xlsx/xls: Markdown 表格 =====

    private fun extractXlsx(input: InputStream): String {
        XSSFWorkbook(input).use { wb ->
            val sb = StringBuilder()
            for (sheet in wb) {
                if (sheet.physicalNumberOfRows == 0) continue
                sb.append("## ").append(sheet.sheetName).append("\n\n")
                var headerRow = true
                for (row in sheet) {
                    val cells = row.map { cell ->
                        cell.toString().replace("\n", " ").replace("|", "\\|")
                    }
                    sb.append("|").append(cells.joinToString("|") { " $it " }).append("|\n")
                    if (headerRow) {
                        sb.append("|").append(cells.joinToString("|") { " --- " }).append("|\n")
                        headerRow = false
                    }
                }
                sb.append("\n")
            }
            return sb.toString().trimEnd()
        }
    }

    private fun extractXls(input: InputStream): String {
        HSSFWorkbook(input).use { wb ->
            val sb = StringBuilder()
            for (sheet in wb) {
                if (sheet.physicalNumberOfRows == 0) continue
                sb.append("## ").append(sheet.sheetName).append("\n\n")
                var headerRow = true
                for (row in sheet) {
                    val cells = row.map { cell ->
                        cell.toString().replace("\n", " ").replace("|", "\\|")
                    }
                    sb.append("|").append(cells.joinToString("|") { " $it " }).append("|\n")
                    if (headerRow) {
                        sb.append("|").append(cells.joinToString("|") { " --- " }).append("|\n")
                        headerRow = false
                    }
                }
                sb.append("\n")
            }
            return sb.toString().trimEnd()
        }
    }

    // ===== pptx/ppt: Markdown 幻灯片 =====

    private fun extractPptx(input: InputStream): String {
        XMLSlideShow(input).use { ppt ->
            val sb = StringBuilder()
            ppt.slides.forEachIndexed { idx, slide ->
                sb.append("## Slide ").append(idx + 1).append("\n\n")
                slide.shapes.forEach { shape ->
                    if (shape is XSLFTextShape) {
                        val t = shape.text
                        if (t.isNotBlank()) {
                            sb.append(t).append("\n\n")
                        }
                    }
                }
                sb.append("---\n\n")
            }
            return sb.toString().trimEnd()
        }
    }

    private fun extractPpt(input: InputStream): String {
        HSLFSlideShow(input).use { ppt ->
            val sb = StringBuilder()
            ppt.slides.forEachIndexed { idx, slide ->
                sb.append("## Slide ").append(idx + 1).append("\n\n")
                for (shape in slide.shapes) {
                    if (shape is HSLFTextShape) {
                        val t = shape.text
                        if (t.isNotBlank()) {
                            sb.append(t).append("\n\n")
                        }
                    }
                }
                sb.append("---\n\n")
            }
            return sb.toString().trimEnd()
        }
    }
}
