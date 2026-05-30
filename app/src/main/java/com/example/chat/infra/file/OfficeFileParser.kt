package com.example.chat.infra.file

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.poi.xslf.usermodel.XMLSlideShow
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.apache.poi.xwpf.extractor.XWPFWordExtractor
import org.apache.poi.xwpf.usermodel.XWPFDocument

/**
 * Office 文档解析：docx/xlsx/pptx（OOXML），使用 Apache POI。
 */
object OfficeFileParser {
    suspend fun parse(context: Context, uri: Uri, fileType: String): ParsedFileContent =
        withContext(Dispatchers.IO) {
            val text = context.contentResolver.openInputStream(uri)?.use { input ->
                when (fileType.lowercase()) {
                    "docx" -> XWPFDocument(input).use { doc ->
                        XWPFWordExtractor(doc).use { it.text }
                    }
                    "xlsx" -> XSSFWorkbook(input).use { wb -> extractXlsx(wb) }
                    "pptx" -> XMLSlideShow(input).use { ppt -> extractPptx(ppt) }
                    else -> throw IllegalArgumentException("不支持的 Office 类型: $fileType")
                }
            } ?: throw IllegalStateException("无法读取 Office 文件")
            FileParser.truncate(text)
        }

    private fun extractXlsx(wb: XSSFWorkbook): String {
        val sb = StringBuilder()
        for (sheet in wb) {
            sb.append("# Sheet: ").append(sheet.sheetName).append('\n')
            for (row in sheet) {
                val cells = row.map { cell -> cell.toString() }
                sb.append(cells.joinToString("\t")).append('\n')
            }
            sb.append('\n')
        }
        return sb.toString()
    }

    private fun extractPptx(ppt: XMLSlideShow): String {
        val sb = StringBuilder()
        ppt.slides.forEachIndexed { idx, slide ->
            sb.append("# Slide ").append(idx + 1).append('\n')
            slide.shapes.forEach { shape ->
                if (shape is org.apache.poi.xslf.usermodel.XSLFTextShape) {
                    sb.append(shape.text).append('\n')
                }
            }
            sb.append('\n')
        }
        return sb.toString()
    }
}
