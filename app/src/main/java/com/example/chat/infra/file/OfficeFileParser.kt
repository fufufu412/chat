package com.example.chat.infra.file

import android.content.Context
import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.math.BigInteger

// OOXML (new format) - from poi-ooxml
import org.apache.poi.xwpf.usermodel.XWPFDocument
import org.apache.poi.xwpf.usermodel.XWPFParagraph
import org.apache.poi.xwpf.usermodel.XWPFRun
import org.apache.poi.xwpf.usermodel.XWPFTable
import org.apache.poi.xwpf.usermodel.XWPFTableCell
import org.apache.poi.xwpf.usermodel.XWPFHyperlinkRun
import org.apache.poi.xwpf.usermodel.IRunElement
import org.apache.poi.xwpf.usermodel.ParagraphAlignment
import org.apache.poi.xwpf.usermodel.UnderlinePatterns
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.apache.poi.xslf.usermodel.XMLSlideShow
import org.apache.poi.xslf.usermodel.XSLFTextShape

// OOXML schema enums（通过字符串匹配使用，无需显式 import）

// OLE2 (old format) - from poi-scratchpad
import org.apache.poi.hwpf.HWPFDocument
import org.apache.poi.hwpf.extractor.WordExtractor
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.hslf.usermodel.HSLFSlideShow
import org.apache.poi.hslf.usermodel.HSLFTextShape

/**
 * Office 文档解析：docx/doc/xlsx/xls/pptx/ppt，使用 Apache POI。
 *
 * HTML 转换路径（UI 预览）：保留字符级格式（字号/颜色/删除线/下划线/上标下标/高亮）、
 * 段落级格式（对齐/缩进/行距）、列表编号、表格合并单元格、超链接、图片 base64 内联。
 * Markdown 提取路径（LLM 发送）：保留粗体/斜体/标题/表格，供 AI 阅读。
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

    suspend fun parseToHtml(context: Context, uri: Uri, fileType: String): String? =
        withContext(Dispatchers.IO) {
            try {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    when (fileType.lowercase()) {
                        "docx" -> convertDocxToHtml(input)
                        "doc"  -> convertDocToHtml(context, uri)
                        "xlsx" -> convertXlsxToHtml(input)
                        "xls"  -> convertXlsToHtml(input)
                        else   -> null
                    }
                }
            } catch (e: Exception) {
                null
            }
        }

    // ===== DOCX → HTML =====

    private val MAX_IMAGE_BYTES = 500 * 1024
    private val MAX_TOTAL_IMAGE_BYTES = 5L * 1024 * 1024

    /** DOCX/DOC 转 HTML 的公共 CSS + 分页 JS */
    private val DOC_HTML_HEADER = """<!DOCTYPE html>
<html><head><meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=3.0">
<style>
body { font-family: -apple-system, 'Noto Sans SC', sans-serif; color: #4A4A4A; background: #FAFAFA; padding: 16px; line-height: 1.7; font-size: 14px; word-wrap: break-word; margin: 0; padding-bottom: 56px; }
h1 { color: #3A3A3A; font-size: 22px; border-bottom: 1px solid #E0DCD8; padding-bottom: 8px; margin: 16px 0 8px; }
h2 { color: #3A3A3A; font-size: 18px; margin: 16px 0 8px; }
h3 { color: #3A3A3A; font-size: 16px; margin: 12px 0 6px; }
h4 { color: #3A3A3A; font-size: 15px; margin: 12px 0 6px; }
p { margin: 8px 0; }
ul, ol { padding-left: 24px; margin: 8px 0; }
li { margin: 4px 0; }
table { border-collapse: collapse; width: 100%; margin: 12px 0; }
th, td { border: 1px solid #DDD8D3; padding: 8px 12px; text-align: left; font-size: 13px; vertical-align: top; }
th { background: #F2EDE8; font-weight: 500; }
img { max-width: 100%; border-radius: 8px; margin: 8px 0; display: block; }
a { color: #5B7DB1; text-decoration: none; }
.page { display: none; }
.page.active { display: block; }
.page-nav { position: fixed; bottom: 0; left: 0; right: 0; background: #FAFAFA; border-top: 1px solid #E0DCD8; padding: 8px 16px; display: flex; justify-content: center; align-items: center; gap: 16px; z-index: 100; }
.page-nav button { background: none; border: 1px solid #DDD8D3; border-radius: 6px; padding: 6px 16px; color: #4A4A4A; font-size: 14px; cursor: pointer; }
.page-nav button:disabled { opacity: 0.3; }
.page-nav .page-info { font-size: 13px; color: #9E9E9E; min-width: 60px; text-align: center; }
</style>
<script>
(function(){
  function initPagination(){
    var body=document.body;
    var children=Array.prototype.slice.call(body.children);
    var contentElements=children.filter(function(el){return !el.classList.contains('page-nav')});
    if(contentElements.length===0) return;

    // 按分页符切分
    var pages=[];
    var currentPage=[];
    contentElements.forEach(function(el){
      if(el.tagName==='DIV' && el.style.pageBreakBefore==='always'){
        if(currentPage.length>0) pages.push(currentPage);
        currentPage=[];
      } else {
        currentPage.push(el);
      }
    });
    if(currentPage.length>0) pages.push(currentPage);

    // 单页且内容长：按高度自动分页
    if(pages.length===1){
      var pageHeight=3000;
      var autoPages=[];
      var autoCurrent=[];
      var autoHeight=0;
      contentElements.forEach(function(el){
        autoHeight+=el.offsetHeight;
        autoCurrent.push(el);
        if(autoHeight>=pageHeight){
          autoPages.push(autoCurrent);
          autoCurrent=[];
          autoHeight=0;
        }
      });
      if(autoCurrent.length>0) autoPages.push(autoCurrent);
      if(autoPages.length>1) pages=autoPages;
    }

    if(pages.length<=1) return;

    // 包裹到 page div
    var fragment=document.createDocumentFragment();
    pages.forEach(function(pageEls,idx){
      var pageDiv=document.createElement('div');
      pageDiv.className='page'+(idx===0?' active':'');
      pageDiv.setAttribute('data-page',idx+1);
      pageEls.forEach(function(el){pageDiv.appendChild(el)});
      fragment.appendChild(pageDiv);
    });
    // 清空 body 并插入分页内容
    while(body.firstChild) body.removeChild(body.firstChild);
    body.appendChild(fragment);

    // 导航栏
    var nav=document.createElement('div');
    nav.className='page-nav';
    nav.innerHTML='<button id="prevBtn" disabled>上一页</button><span class="page-info" id="pageInfo">1 / '+pages.length+'</span><button id="nextBtn">下一页</button>';
    body.appendChild(nav);

    var current=1;
    var total=pages.length;
    var allPages=document.querySelectorAll('.page');
    function showPage(n){
      for(var i=0;i<allPages.length;i++) allPages[i].classList.remove('active');
      allPages[n-1].classList.add('active');
      document.getElementById('pageInfo').textContent=n+' / '+total;
      document.getElementById('prevBtn').disabled=n===1;
      document.getElementById('nextBtn').disabled=n===total;
      window.scrollTo(0,0);
      current=n;
    }
    document.getElementById('prevBtn').addEventListener('click',function(){showPage(current-1)});
    document.getElementById('nextBtn').addEventListener('click',function(){showPage(current+1)});
  }
  if(document.readyState==='loading'){document.addEventListener('DOMContentLoaded',initPagination)}
  else{initPagination()}
})();
</script></head><body>
"""

    private fun convertDocxToHtml(input: InputStream): String {
        XWPFDocument(input).use { doc ->
            val sb = StringBuilder()
            val totalImageBytesRef = LongArray(1)
            sb.append(DOC_HTML_HEADER)

            var inList = false
            var listTag = ""
            var currentNumId: BigInteger? = null

            // 段落 + 列表
            for (para in doc.paragraphs) {
                val numId = para.numID
                if (numId != null) {
                    // 列表段落
                    if (numId != currentNumId) {
                        if (inList) sb.append("</$listTag>\n")
                        listTag = if (para.numFmt == "bullet") "ul" else "ol"
                        sb.append("<$listTag>\n")
                        inList = true
                        currentNumId = numId
                    }
                    val content = buildRunHtml(para, doc, totalImageBytesRef)
                    if (content.isNotBlank()) {
                        sb.append("<li>").append(content).append("</li>\n")
                    }
                } else {
                    // 非列表段落：先关闭列表
                    if (inList) {
                        sb.append("</$listTag>\n")
                        inList = false
                        currentNumId = null
                    }
                    // 分页符
                    if (para.isPageBreak) {
                        sb.append("<div style=\"page-break-before:always\"></div>\n")
                    }
                    val style = para.style ?: ""
                    val tag = when {
                        style.startsWith("heading1") || style == "1" -> "h1"
                        style.startsWith("heading2") || style == "2" -> "h2"
                        style.startsWith("heading3") || style == "3" -> "h3"
                        style.startsWith("heading4") || style == "4" -> "h4"
                        else -> "p"
                    }
                    val content = buildRunHtml(para, doc, totalImageBytesRef)
                    if (content.isBlank() && !para.runs.any { it.embeddedPictures.isNotEmpty() }) continue
                    val paraStyle = buildParagraphStyle(para)
                    val styleAttr = if (paraStyle.isNotEmpty()) " style=\"$paraStyle\"" else ""
                    sb.append("<$tag$styleAttr>").append(content).append("</$tag>\n")
                }
            }
            if (inList) sb.append("</$listTag>\n")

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
     * 遍历段落中的 iRuns（包含普通 Run 和 HyperlinkRun），构建 HTML。
     * 字符级格式通过 inline style 保留，图片提取为 base64 内联。
     */
    private fun buildRunHtml(
        para: XWPFParagraph,
        doc: XWPFDocument,
        totalImageBytesRef: LongArray
    ): String {
        if (para.iRuns.isEmpty()) return escapeHtml(para.text ?: "")

        val content = StringBuilder()
        for (irun in para.iRuns) {
            when (irun) {
                is XWPFHyperlinkRun -> {
                    val url = irun.getHyperlink(doc)?.url ?: irun.anchor
                    val text = irun.text() ?: continue
                    if (text.isBlank()) continue
                    // 处理图片
                    val pictures = irun.embeddedPictures
                    if (pictures.isNotEmpty()) {
                        appendPicturesHtml(content, pictures, totalImageBytesRef)
                        continue
                    }
                    val escaped = escapeHtml(text)
                    val style = buildRunStyle(irun)
                    val styleAttr = if (style.isNotEmpty()) " style=\"$style\"" else ""
                    if (url != null) {
                        content.append("<a href=\"${escapeHtml(url)}\"$styleAttr>$escaped</a>")
                    } else {
                        content.append("<span$styleAttr>$escaped</span>")
                    }
                }
                is XWPFRun -> {
                    // 图片处理
                    val pictures = irun.embeddedPictures
                    if (pictures.isNotEmpty()) {
                        appendPicturesHtml(content, pictures, totalImageBytesRef)
                        continue
                    }
                    // 文本处理
                    val t = irun.getText(0) ?: continue
                    if (t.isBlank()) continue
                    val escaped = escapeHtml(t)
                    val style = buildRunStyle(irun)
                    if (style.isNotEmpty()) {
                        content.append("<span style=\"$style\">$escaped</span>")
                    } else {
                        content.append(escaped)
                    }
                }
            }
        }
        return content.toString()
    }

    /** 将图片列表转为 base64 内联 HTML */
    private fun appendPicturesHtml(
        sb: StringBuilder,
        pictures: List<org.apache.poi.xwpf.usermodel.XWPFPicture>,
        totalImageBytesRef: LongArray
    ) {
        for (pic in pictures) {
            val picData = pic.pictureData
            if (picData.data.size > MAX_IMAGE_BYTES) {
                sb.append("<em style=\"color:#9E9E9E;\">[图片过大，无法预览]</em>")
                continue
            }
            if (totalImageBytesRef[0] + picData.data.size > MAX_TOTAL_IMAGE_BYTES) {
                sb.append("<em style=\"color:#9E9E9E;\">[预览图片数量已达上限]</em>")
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
            sb.append("<img src=\"data:$mimeType;base64,$base64\" />")
            totalImageBytesRef[0] += picData.data.size
        }
    }

    /** 构建 XWPFRun 的 inline style，覆盖字号/颜色/删除线/下划线/上标下标/高亮/字体族 */
    private fun buildRunStyle(run: XWPFRun): String {
        val styles = mutableListOf<String>()
        if (run.isBold) styles.add("font-weight:bold")
        if (run.isItalic) styles.add("font-style:italic")
        // 字号
        run.fontSizeAsDouble?.let { sz ->
            if (sz > 0 && sz != 11.0) styles.add("font-size:${sz}pt")  // 11pt 是默认值，不输出
        }
        // 颜色
        run.color?.let { c ->
            if (c != "auto" && c.isNotBlank()) styles.add("color:#$c")
        }
        // 删除线 / 双删除线
        if (run.isStrikeThrough || run.isDoubleStrikeThrough) {
            styles.add("text-decoration:line-through")
        }
        // 下划线
        if (run.underline != null && run.underline != UnderlinePatterns.NONE) {
            // 如果已有 text-decoration:line-through，需合并
            val lineThroughIdx = styles.indexOfFirst { it.startsWith("text-decoration") }
            if (lineThroughIdx >= 0) {
                styles[lineThroughIdx] = "text-decoration:underline line-through"
            } else {
                styles.add("text-decoration:underline")
            }
        }
        // 上标/下标（verticalAlignment 返回枚举值，用字符串比较避免依赖具体 schema 类）
        run.verticalAlignment?.let { va ->
            val vaStr = va.toString()
            when {
                vaStr.contains("superscript", ignoreCase = true) -> {
                    styles.add("vertical-align:super")
                    styles.add("font-size:smaller")
                }
                vaStr.contains("subscript", ignoreCase = true) -> {
                    styles.add("vertical-align:sub")
                    styles.add("font-size:smaller")
                }
            }
        }
        // 高亮
        try {
            run.textHighlightColor?.let { hc ->
                val cssColor = highlightColorToCss(hc)
                if (cssColor != null) styles.add("background-color:$cssColor")
            }
        } catch (_: Exception) {
            // 某些 POI 版本 getTextHighlightColor 可能抛异常
        }
        // 字体族
        run.fontFamily?.let { ff ->
            if (ff.isNotBlank()) styles.add("font-family:'$ff'")
        }
        return styles.joinToString(";")
    }

    /** 高亮颜色枚举 → CSS 颜色映射（用字符串匹配避免依赖具体枚举常量） */
    private fun highlightColorToCss(hc: Any): String? {
        val name = hc.toString().lowercase()
        return when {
            name.contains("yellow") && !name.contains("dark") -> "#FFFF00"
            name.contains("green") && !name.contains("dark") -> "#00FF00"
            name.contains("cyan") && !name.contains("dark") -> "#00FFFF"
            name.contains("magenta") && !name.contains("dark") -> "#FF00FF"
            name.contains("blue") && !name.contains("dark") -> "#0000FF"
            name.contains("red") && !name.contains("dark") -> "#FF0000"
            name.contains("dark") && name.contains("blue") -> "#000080"
            name.contains("dark") && name.contains("cyan") -> "#008080"
            name.contains("dark") && name.contains("green") -> "#008000"
            name.contains("dark") && name.contains("magenta") -> "#800080"
            name.contains("dark") && name.contains("red") -> "#800000"
            name.contains("dark") && name.contains("yellow") -> "#808000"
            name.contains("dark") && name.contains("gray") -> "#808080"
            name.contains("light") && name.contains("gray") -> "#C0C0C0"
            name == "black" -> "#000000"
            else -> null
        }
    }

    /** 构建段落级 inline style：对齐/缩进/行距/间距 */
    private fun buildParagraphStyle(para: XWPFParagraph): String {
        val styles = mutableListOf<String>()
        // 对齐
        para.alignment?.let { align ->
            when (align) {
                ParagraphAlignment.CENTER -> styles.add("text-align:center")
                ParagraphAlignment.RIGHT -> styles.add("text-align:right")
                ParagraphAlignment.BOTH -> styles.add("text-align:justify")
                else -> {}
            }
        }
        // 左缩进（twips → pt: 1 twip = 1/20 pt）
        val indentLeft = para.indentationLeft
        if (indentLeft > 0) styles.add("margin-left:${indentLeft / 20}pt")
        // 右缩进
        val indentRight = para.indentationRight
        if (indentRight > 0) styles.add("margin-right:${indentRight / 20}pt")
        // 首行缩进
        val firstLine = para.indentationFirstLine
        if (firstLine > 0) styles.add("text-indent:${firstLine / 20}pt")
        // 行距
        try {
            val spacingBetween = para.spacingBetween
            if (spacingBetween > 0 && spacingBetween != 1.0) {
                styles.add("line-height:${String.format("%.1f", spacingBetween)}")
            }
        } catch (_: Exception) {}
        // 段前间距
        val spacingBefore = para.spacingBefore
        if (spacingBefore > 0) styles.add("margin-top:${spacingBefore / 20}pt")
        // 段后间距
        val spacingAfter = para.spacingAfter
        if (spacingAfter > 0) styles.add("margin-bottom:${spacingAfter / 20}pt")
        return styles.joinToString(";")
    }

    /** 构建表格 HTML，支持合并单元格（colspan/rowspan）和单元格样式 */
    private fun appendTableHtml(sb: StringBuilder, table: XWPFTable) {
        sb.append("<table>")
        val rows = table.rows
        for ((rowIdx, row) in rows.withIndex()) {
            sb.append("<tr>")
            for (cell in row.tableCells) {
                val tag = if (rowIdx == 0) "th" else "td"
                // 合并单元格属性
                val tcPr = cell.ctTc?.tcPr
                val gridSpan = tcPr?.gridSpan?.getVal()?.toInt() ?: 1
                val vMerge = tcPr?.vMerge
                val colSpanAttr = if (gridSpan > 1) " colspan=\"$gridSpan\"" else ""
                // vMerge: val="restart" 表示合并起始行，无 val 表示被合并的继续行
                val isVMergeContinue = vMerge != null && vMerge.getVal() == null
                if (isVMergeContinue) {
                    // 被合并的单元格，跳过输出
                    continue
                }
                // 计算 rowspan：从当前行向下统计连续的 vMerge continue 单元格
                val colIdx = row.tableCells.indexOf(cell)
                val rowSpan = calculateRowSpan(rows, rowIdx, colIdx)
                val rowSpanAttr = if (rowSpan > 1) " rowspan=\"$rowSpan\"" else ""
                // 单元格背景色
                val cellColor = cell.color
                val bgColorAttr = if (cellColor != null && cellColor != "auto" && cellColor.isNotBlank()) {
                    " style=\"background-color:#$cellColor\""
                } else ""
                // 单元格内容：保留段落格式
                val cellText = cell.paragraphs.joinToString("<br/>") { p ->
                    buildRunHtml(p, table.body.xwpfDocument, LongArray(1))
                }.ifBlank { escapeHtml(cell.text.trim()) }
                sb.append("<$tag$colSpanAttr$rowSpanAttr$bgColorAttr>$cellText</$tag>")
            }
            sb.append("</tr>")
        }
        sb.append("</table>")
    }

    /** 计算垂直合并的 rowspan 值 */
    private fun calculateRowSpan(rows: List<org.apache.poi.xwpf.usermodel.XWPFTableRow>, startRowIdx: Int, colIdx: Int): Int {
        var span = 1
        for (r in (startRowIdx + 1) until rows.size) {
            val cells = rows[r].tableCells
            if (colIdx >= cells.size) break
            val tcPr = cells[colIdx].ctTc?.tcPr
            val vMerge = tcPr?.vMerge
            // continue: vMerge 存在且 val 为 null
            if (vMerge != null && vMerge.getVal() == null) {
                span++
            } else {
                break
            }
        }
        return span
    }

    // ===== DOC → HTML（增强格式） =====

    private fun convertDocToHtml(context: Context, uri: Uri): String? {
        return try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                HWPFDocument(input).use { doc ->
                    val sb = StringBuilder()
                    sb.append(DOC_HTML_HEADER)

                    val range = doc.range
                    val numParagraphs = range.numParagraphs()
                    val processedTableParagraphs = mutableSetOf<Int>()

                    var i = 0
                    while (i < numParagraphs) {
                        if (i in processedTableParagraphs) {
                            i++
                            continue
                        }

                        val para = range.getParagraph(i)

                        // 表格段落
                        if (para.isInTable) {
                            try {
                                val table = range.getTable(para)
                                if (table != null) {
                                    sb.append("<table>\n")
                                    for (rowIdx in 0 until table.numRows()) {
                                        val row = table.getRow(rowIdx)
                                        sb.append("<tr>")
                                        for (c in 0 until row.numCells()) {
                                            val cell = row.getCell(c)
                                            val tag = if (rowIdx == 0) "th" else "td"
                                            val text = cleanHwpfText(cell.text()).trim()
                                            sb.append("<$tag>").append(escapeHtml(text)).append("</$tag>")
                                        }
                                        sb.append("</tr>\n")
                                    }
                                    sb.append("</table>\n")
                                    for (pIdx in i until minOf(i + table.numParagraphs(), numParagraphs)) {
                                        processedTableParagraphs.add(pIdx)
                                    }
                                    i++
                                    continue
                                }
                            } catch (_: Exception) {}
                        }

                        // 普通段落
                        val text = buildDocParagraphHtml(para)
                        if (text.isNotBlank()) {
                            val tag = detectDocHeadingTag(para)
                            val paraStyle = buildDocParagraphStyle(para)
                            val styleAttr = if (paraStyle.isNotEmpty()) " style=\"$paraStyle\"" else ""
                            sb.append("<$tag$styleAttr>").append(text).append("</$tag>\n")
                        }

                        i++
                    }

                    sb.append("</body></html>")
                    sb.toString()
                }
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun detectDocHeadingTag(para: org.apache.poi.hwpf.usermodel.Paragraph): String {
        val styleIdx = para.styleIndex.toInt()
        when (styleIdx) {
            1 -> return "h1"
            2 -> return "h2"
            3 -> return "h3"
        }
        if (para.numCharacterRuns() > 0) {
            val run = para.getCharacterRun(0)
            val fontSize = run.fontSize / 2
            when {
                fontSize >= 24 -> return "h1"
                fontSize >= 18 -> return "h2"
                fontSize >= 15 -> return "h3"
            }
        }
        return "p"
    }

    /** 清理 HWPF 文本中的 C0 控制字符 */
    private fun cleanHwpfText(text: String): String {
        var cleaned = text.replace('\u000B', '\n')
        cleaned = cleaned.replace(Regex("[\\u0000-\\u0009\\u000C-\\u001F]"), "")
        return cleaned.trim()
    }

    /** 构建 .doc 段落的 HTML 内容，保留字符级格式（粗体/斜体/字号/颜色/删除线/下划线/上标下标） */
    private fun buildDocParagraphHtml(para: org.apache.poi.hwpf.usermodel.Paragraph): String {
        val sb = StringBuilder()
        for (j in 0 until para.numCharacterRuns()) {
            val run = para.getCharacterRun(j)
            val t = cleanHwpfText(run.text() ?: continue)
            if (t.isBlank()) continue
            val escaped = escapeHtml(t)
            val style = buildDocRunStyle(run)
            if (style.isNotEmpty()) {
                sb.append("<span style=\"$style\">$escaped</span>")
            } else {
                sb.append(escaped)
            }
        }
        return sb.toString()
    }

    /** 构建 HWPF CharacterRun 的 inline style */
    private fun buildDocRunStyle(run: org.apache.poi.hwpf.usermodel.CharacterRun): String {
        val styles = mutableListOf<String>()
        if (run.isBold) styles.add("font-weight:bold")
        if (run.isItalic) styles.add("font-style:italic")
        // 字号（HWPF fontSize 是半磅单位，需 /2 得到磅）
        val fontSize = run.fontSize / 2
        if (fontSize > 0 && fontSize != 10 && fontSize != 11) {  // 10/11pt 是常见默认值
            styles.add("font-size:${fontSize}pt")
        }
        // 颜色（HWPF 返回颜色索引 int，需要通过 palette 转换）
        try {
            val colorIdx = run.color
            // 简单映射：常见颜色索引
            val cssColor = hwpfColorToCss(colorIdx)
            if (cssColor != null) styles.add("color:$cssColor")
        } catch (_: Exception) {}
        // 删除线
        if (run.isStrikeThrough || run.isDoubleStrikeThrough) {
            styles.add("text-decoration:line-through")
        }
        // 下划线（HWPF CharacterRun 用 underlineCode 判断，0=none）
        if (run.underlineCode != 0) {
            val lineThroughIdx = styles.indexOfFirst { it.startsWith("text-decoration") }
            if (lineThroughIdx >= 0) {
                styles[lineThroughIdx] = "text-decoration:underline line-through"
            } else {
                styles.add("text-decoration:underline")
            }
        }
        // 上标/下标（HWPF: subSuperScriptIndex 1=superscript, 2=subscript，返回 Short）
        val ssIdx = run.subSuperScriptIndex.toInt()
        if (ssIdx == 1) {
            styles.add("vertical-align:super")
            styles.add("font-size:smaller")
        } else if (ssIdx == 2) {
            styles.add("vertical-align:sub")
            styles.add("font-size:smaller")
        }
        // 字体族
        val fontName = run.fontName
        if (fontName.isNotBlank() && fontName != "Times New Roman") {  // Times New Roman 是常见默认
            styles.add("font-family:'$fontName'")
        }
        return styles.joinToString(";")
    }

    /** HWPF 颜色索引 → CSS 颜色简单映射（覆盖常见颜色） */
    private fun hwpfColorToCss(colorIdx: Int): String? {
        // 0 = auto/black, 1 = black
        if (colorIdx <= 1) return null
        // HWPF 标准颜色索引映射
        return when (colorIdx) {
            2 -> "#0000FF"   // blue
            3 -> "#00FFFF"   // cyan
            4 -> "#00FF00"   // green
            5 -> "#FF00FF"   // magenta
            6 -> "#FF0000"   // red
            7 -> "#FFFF00"   // yellow
            8 -> "#FFFFFF"   // white
            9 -> "#000080"   // dark blue
            10 -> "#008080"  // dark cyan
            11 -> "#008000"  // dark green
            12 -> "#800080"  // dark magenta
            13 -> "#800000"  // dark red
            14 -> "#808000"  // dark yellow
            15 -> "#808080"  // dark gray
            16 -> "#C0C0C0"  // light gray
            else -> null
        }
    }

    /** 构建 .doc 段落的 inline style：对齐/缩进 */
    private fun buildDocParagraphStyle(para: org.apache.poi.hwpf.usermodel.Paragraph): String {
        val styles = mutableListOf<String>()
        // 对齐：0=LEFT, 1=CENTER, 2=RIGHT, 3=BOTH
        when (para.justification) {
            1 -> styles.add("text-align:center")
            2 -> styles.add("text-align:right")
            3 -> styles.add("text-align:justify")
        }
        // 左缩进（twips → pt）
        val indentLeft = para.indentFromLeft
        if (indentLeft > 0) styles.add("margin-left:${indentLeft / 20}pt")
        // 首行缩进
        val firstLine = para.firstLineIndent
        if (firstLine > 0) styles.add("text-indent:${firstLine / 20}pt")
        return styles.joinToString(";")
    }

    // ===== XLSX → HTML =====

    private fun convertXlsxToHtml(input: InputStream): String {
        XSSFWorkbook(input).use { wb ->
            val sb = StringBuilder()
            sb.appendSpreadsheetHtmlHeader()

            for (sheetIdx in 0 until wb.numberOfSheets) {
                val sheet = wb.getSheetAt(sheetIdx)
                if (sheet.physicalNumberOfRows == 0) continue

                if (sheetIdx > 0) sb.append("\n<hr/>\n")
                sb.append("<h2>").append(escapeHtml(sheet.sheetName)).append("</h2>\n")
                sb.append("<div class=\"sheet-container\"><table>\n")

                for ((rowIdx, row) in sheet.withIndex()) {
                    sb.append("<tr>")
                    for (cell in row) {
                        val tag = if (rowIdx == 0) "th" else "td"
                        val style = buildCellStyleXlsx(cell)
                        val text = formatCellText(cell)
                        sb.append("<$tag$style>").append(text).append("</$tag>")
                    }
                    sb.append("</tr>\n")
                }
                sb.append("</table></div>\n")
            }

            sb.append("</body></html>")
            return sb.toString()
        }
    }

    private fun buildCellStyleXlsx(cell: org.apache.poi.ss.usermodel.Cell): String {
        val styles = mutableListOf<String>()
        val cellStyle = cell.cellStyle ?: return ""

        when (cellStyle.alignment) {
            org.apache.poi.ss.usermodel.HorizontalAlignment.CENTER -> styles.add("text-align:center")
            org.apache.poi.ss.usermodel.HorizontalAlignment.RIGHT -> styles.add("text-align:right")
            else -> {}
        }
        val font = cell.row.sheet.workbook.getFontAt(cellStyle.fontIndex)
        if (font.bold) styles.add("font-weight:bold")
        val bgColor = cellStyle.fillForegroundColorColor
        if (bgColor != null && cellStyle.fillPattern != org.apache.poi.ss.usermodel.FillPatternType.NO_FILL) {
            if (bgColor is org.apache.poi.xssf.usermodel.XSSFColor) {
                val hex = bgColor.argbHex
                if (hex != null && hex.length >= 7) {
                    styles.add("background-color:#${hex.substring(2)}")
                }
            }
        }
        return if (styles.isEmpty()) "" else " style=\"${styles.joinToString(";")}\""
    }

    // ===== XLS → HTML =====

    private fun convertXlsToHtml(input: InputStream): String {
        HSSFWorkbook(input).use { wb ->
            val sb = StringBuilder()
            sb.appendSpreadsheetHtmlHeader()

            for (sheetIdx in 0 until wb.numberOfSheets) {
                val sheet = wb.getSheetAt(sheetIdx)
                if (sheet.physicalNumberOfRows == 0) continue

                if (sheetIdx > 0) sb.append("\n<hr/>\n")
                sb.append("<h2>").append(escapeHtml(sheet.sheetName)).append("</h2>\n")
                sb.append("<div class=\"sheet-container\"><table>\n")

                for ((rowIdx, row) in sheet.withIndex()) {
                    sb.append("<tr>")
                    for (cell in row) {
                        val tag = if (rowIdx == 0) "th" else "td"
                        val style = buildCellStyleXls(cell)
                        val text = formatCellText(cell)
                        sb.append("<$tag$style>").append(text).append("</$tag>")
                    }
                    sb.append("</tr>\n")
                }
                sb.append("</table></div>\n")
            }

            sb.append("</body></html>")
            return sb.toString()
        }
    }

    private fun buildCellStyleXls(cell: org.apache.poi.ss.usermodel.Cell): String {
        val styles = mutableListOf<String>()
        val cellStyle = cell.cellStyle ?: return ""

        when (cellStyle.alignment) {
            org.apache.poi.ss.usermodel.HorizontalAlignment.CENTER -> styles.add("text-align:center")
            org.apache.poi.ss.usermodel.HorizontalAlignment.RIGHT -> styles.add("text-align:right")
            else -> {}
        }
        val font = cell.row.sheet.workbook.getFontAt(cellStyle.fontIndex)
        if (font.bold) styles.add("font-weight:bold")
        val fillFg = cellStyle.fillForegroundColor
        if (cellStyle.fillPattern != org.apache.poi.ss.usermodel.FillPatternType.NO_FILL && fillFg.toInt() != 64) {
            val wb = cell.row.sheet.workbook
            if (wb is HSSFWorkbook) {
                val color = wb.getCustomPalette().getColor(fillFg)
                if (color != null) {
                    val triplet = color.triplet
                    if (triplet != null) {
                        val r = triplet[0].toInt() and 0xFF
                        val g = triplet[1].toInt() and 0xFF
                        val b = triplet[2].toInt() and 0xFF
                        styles.add("background-color:#${r.toString(16).padStart(2, '0')}${g.toString(16).padStart(2, '0')}${b.toString(16).padStart(2, '0')}")
                    }
                }
            }
        }
        return if (styles.isEmpty()) "" else " style=\"${styles.joinToString(";")}\""
    }

    private fun formatCellText(cell: org.apache.poi.ss.usermodel.Cell): String {
        val raw = when (cell.cellType) {
            org.apache.poi.ss.usermodel.CellType.NUMERIC -> {
                if (org.apache.poi.ss.usermodel.DateUtil.isCellDateFormatted(cell)) {
                    cell.dateCellValue?.toString() ?: cell.toString()
                } else {
                    val d = cell.numericCellValue
                    if (d == d.toLong().toDouble()) d.toLong().toString() else d.toString()
                }
            }
            org.apache.poi.ss.usermodel.CellType.BOOLEAN -> cell.booleanCellValue.toString()
            org.apache.poi.ss.usermodel.CellType.FORMULA -> {
                try {
                    when (cell.cachedFormulaResultType) {
                        org.apache.poi.ss.usermodel.CellType.NUMERIC -> {
                            val d = cell.numericCellValue
                            if (d == d.toLong().toDouble()) d.toLong().toString() else d.toString()
                        }
                        org.apache.poi.ss.usermodel.CellType.BOOLEAN -> cell.booleanCellValue.toString()
                        else -> cell.stringCellValue ?: ""
                    }
                } catch (_: Exception) {
                    cell.cellFormula ?: ""
                }
            }
            org.apache.poi.ss.usermodel.CellType.BLANK -> ""
            else -> cell.toString()
        }
        return escapeHtml(raw.trim())
    }

    private fun StringBuilder.appendSpreadsheetHtmlHeader() {
        append("""<!DOCTYPE html>
<html><head><meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=3.0">
<style>
body { font-family: -apple-system, 'Noto Sans SC', sans-serif; color: #4A4A4A; background: #FAFAFA; padding: 16px; line-height: 1.5; font-size: 14px; word-wrap: break-word; margin: 0; padding-bottom: 56px; }
h2 { color: #3A3A3A; font-size: 18px; margin: 16px 0 8px; }
hr { border: none; border-top: 1px solid #E0DCD8; margin: 24px 0; }
.sheet-container { overflow-x: auto; -webkit-overflow-scrolling: touch; margin: 8px 0 16px; }
table { border-collapse: collapse; width: 100%; min-width: 600px; margin: 0; }
th, td { border: 1px solid #DDD8D3; padding: 6px 10px; text-align: left; font-size: 13px; white-space: nowrap; }
th { background: #F2EDE8; font-weight: 500; position: sticky; top: 0; }
.page { display: none; }
.page.active { display: block; }
.page-nav { position: fixed; bottom: 0; left: 0; right: 0; background: #FAFAFA; border-top: 1px solid #E0DCD8; padding: 8px 16px; display: flex; justify-content: center; align-items: center; gap: 16px; z-index: 100; }
.page-nav button { background: none; border: 1px solid #DDD8D3; border-radius: 6px; padding: 6px 16px; color: #4A4A4A; font-size: 14px; cursor: pointer; }
.page-nav button:disabled { opacity: 0.3; }
.page-nav .page-info { font-size: 13px; color: #9E9E9E; min-width: 60px; text-align: center; }
</style>
<script>
(function(){
  function initPagination(){
    var body=document.body;
    var children=Array.prototype.slice.call(body.children);
    var contentElements=children.filter(function(el){return !el.classList.contains('page-nav')});
    if(contentElements.length===0) return;

    // 按 h2（sheet 标题）+ 对应内容切分
    var pages=[];
    var currentPage=[];
    contentElements.forEach(function(el){
      if(el.tagName==='H2' && currentPage.length>0){
        pages.push(currentPage);
        currentPage=[];
      }
      currentPage.push(el);
    });
    if(currentPage.length>0) pages.push(currentPage);

    // 单页但内容很长：按高度自动分页
    if(pages.length===1){
      var pageHeight=3000;
      var autoPages=[];
      var autoCurrent=[];
      var autoHeight=0;
      contentElements.forEach(function(el){
        autoHeight+=el.offsetHeight;
        autoCurrent.push(el);
        if(autoHeight>=pageHeight){
          autoPages.push(autoCurrent);
          autoCurrent=[];
          autoHeight=0;
        }
      });
      if(autoCurrent.length>0) autoPages.push(autoCurrent);
      if(autoPages.length>1) pages=autoPages;
    }

    if(pages.length<=1) return;

    var fragment=document.createDocumentFragment();
    pages.forEach(function(pageEls,idx){
      var pageDiv=document.createElement('div');
      pageDiv.className='page'+(idx===0?' active':'');
      pageDiv.setAttribute('data-page',idx+1);
      pageEls.forEach(function(el){pageDiv.appendChild(el)});
      fragment.appendChild(pageDiv);
    });
    while(body.firstChild) body.removeChild(body.firstChild);
    body.appendChild(fragment);

    var nav=document.createElement('div');
    nav.className='page-nav';
    nav.innerHTML='<button id="prevBtn" disabled>上一页</button><span class="page-info" id="pageInfo">1 / '+pages.length+'</span><button id="nextBtn">下一页</button>';
    body.appendChild(nav);

    var current=1;
    var total=pages.length;
    var allPages=document.querySelectorAll('.page');
    function showPage(n){
      for(var i=0;i<allPages.length;i++) allPages[i].classList.remove('active');
      allPages[n-1].classList.add('active');
      document.getElementById('pageInfo').textContent=n+' / '+total;
      document.getElementById('prevBtn').disabled=n===1;
      document.getElementById('nextBtn').disabled=n===total;
      window.scrollTo(0,0);
      current=n;
    }
    document.getElementById('prevBtn').addEventListener('click',function(){showPage(current-1)});
    document.getElementById('nextBtn').addEventListener('click',function(){showPage(current+1)});
  }
  if(document.readyState==='loading'){document.addEventListener('DOMContentLoaded',initPagination)}
  else{initPagination()}
})();
</script></head><body>
""")
    }

    // ===== Markdown 提取路径（LLM 阅读） =====

    private fun extractDocx(input: InputStream): String {
        XWPFDocument(input).use { doc ->
            val sb = StringBuilder()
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
            for (table in doc.tables) {
                appendTableMarkdown(sb, table)
                sb.append("\n")
            }
            return sb.toString().trimEnd()
        }
    }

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

    private fun extractDoc(input: InputStream): String {
        HWPFDocument(input).use { doc ->
            WordExtractor(doc).use { extractor ->
                return extractor.paragraphText
                    .joinToString("\n\n")
                    .trimEnd()
            }
        }
    }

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

    // ===== 通用工具 =====

    private fun escapeHtml(text: String): String {
        return text
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&#39;")
    }
}
