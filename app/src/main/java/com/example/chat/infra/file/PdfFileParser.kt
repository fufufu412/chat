package com.example.chat.infra.file

import android.content.Context
import android.net.Uri
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * PDF 解析：使用 PdfBox-Android（Tom Roush 分支，Android 兼容）。
 * 首次使用前需初始化 PDFBoxResourceLoader。
 */
object PdfFileParser {
    private val initialized = AtomicBoolean(false)

    suspend fun parse(context: Context, uri: Uri): ParsedFileContent = withContext(Dispatchers.IO) {
        if (initialized.compareAndSet(false, true)) {
            PDFBoxResourceLoader.init(context.applicationContext)
        }
        val text = context.contentResolver.openInputStream(uri)?.use { input ->
            PDDocument.load(input).use { doc ->
                PDFTextStripper().getText(doc)
            }
        } ?: throw IllegalStateException("无法读取 PDF 文件")
        FileParser.truncate(text)
    }
}
