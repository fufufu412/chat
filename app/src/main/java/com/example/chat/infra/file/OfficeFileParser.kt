package com.example.chat.infra.file

import android.content.Context
import android.net.Uri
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
