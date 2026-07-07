package com.example.chat.infra.cli.tools

import android.content.Context
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * 仅测试 FileTool 的纯逻辑边界用例。
 *
 * 不构造完整 Hilt 环境：sanitizeFileName / resolveLocalFile 都不触发 roleManager
 * 的 lazy 初始化,Context 用 mockk 桩即可。resolveLocalFile 需要 context.filesDir,
 * 这里桩一个临时目录。
 */
class FileToolSanitizeTest {

    private lateinit var tool: FileTool
    private val fakeFilesDir: File = File(System.getProperty("java.io.tmpdir"), "filetool-test-${System.nanoTime()}").apply { mkdirs() }

    @Before
    fun setUp() {
        val context = mockk<Context>(relaxed = true)
        every { context.filesDir } returns fakeFilesDir
        tool = FileTool(context)
    }

    // ===== 路径穿越 =====

    @Test
    fun `take basename when input contains forward slashes`() {
        assertEquals("passwd", tool.sanitizeFileName("../../etc/passwd"))
    }

    @Test
    fun `take basename when input contains backslashes`() {
        assertEquals("evil.txt", tool.sanitizeFileName("C:\\Windows\\System32\\evil.txt"))
    }

    @Test
    fun `mixed separators are normalized`() {
        assertEquals("note.md", tool.sanitizeFileName("a/b\\c/note.md"))
    }

    @Test
    fun `pure dot segments are rejected`() {
        assertEquals("", tool.sanitizeFileName(".."))
        assertEquals("", tool.sanitizeFileName("..."))
        assertEquals("", tool.sanitizeFileName("./."))
    }

    @Test
    fun `leading dot is stripped to avoid hidden file`() {
        assertEquals("secret.md", tool.sanitizeFileName(".secret.md"))
    }

    @Test
    fun `trailing dot is stripped`() {
        assertEquals("note", tool.sanitizeFileName("note."))
        assertEquals("note.md", tool.sanitizeFileName("note.md..."))
    }

    // ===== 白名单 / 非法字符 =====

    @Test
    fun `colon star question mark are stripped`() {
        // Windows 上 File("a:b*c?.txt").name 会把 "a:" 当成驱动器盘符剥离，basename = "b*c?.txt"
        // → 白名单过滤后 = "bc.txt"。这是正确的安全行为：盘符注入被 basename 一并打掉。
        assertEquals("bc.txt", tool.sanitizeFileName("a:b*c?.txt"))
        // 不带盘符语义的 ? * 单独出现：直接被白名单剔除
        assertEquals("abc.txt", tool.sanitizeFileName("a*b?c.txt"))
    }

    @Test
    fun `angle brackets are stripped`() {
        assertEquals("ab.txt", tool.sanitizeFileName("a<b>.txt"))
    }

    @Test
    fun `pipe is stripped but inner space preserved`() {
        // 输入: a|b .txt → 去掉 | → "ab .txt"（中间空格属于白名单内字符）
        val input = "a" + "|" + "b .txt"
        assertEquals("ab .txt", tool.sanitizeFileName(input))
    }

    @Test
    fun `quotes are stripped`() {
        assertEquals("ab.txt", tool.sanitizeFileName("a\"b\".txt"))
    }

    @Test
    fun `whitespace is preserved but trimmed at edges`() {
        assertEquals("my note.md", tool.sanitizeFileName("  my note.md  "))
    }

    // ===== UTF-8 / 中文 =====

    @Test
    fun `chinese filename is preserved`() {
        assertEquals("会议纪要.md", tool.sanitizeFileName("会议纪要.md"))
    }

    @Test
    fun `chinese mixed with latin and digits is preserved`() {
        assertEquals("2026年Q2规划-v1.docx", tool.sanitizeFileName("2026年Q2规划-v1.docx"))
    }

    @Test
    fun `non-CJK unicode emoji is filtered out`() {
        // 表情符号不在白名单内，剔除后剩中文与扩展名
        assertEquals("笔记.md", tool.sanitizeFileName("笔记😀.md"))
    }

    // ===== 长度截断 =====

    @Test
    fun `short name within limit is unchanged`() {
        assertEquals("hello.txt", tool.sanitizeFileName("hello.txt"))
    }

    @Test
    fun `oversize name is truncated while extension is preserved`() {
        val stem = "a".repeat(500)
        val input = "$stem.md"
        val result = tool.sanitizeFileName(input)

        assertTrue("结果应不超过 200 字符", result.length <= 200)
        assertTrue("应保留 .md 扩展名", result.endsWith(".md"))
    }

    @Test
    fun `oversize name without extension is hard-truncated`() {
        val input = "a".repeat(500)
        val result = tool.sanitizeFileName(input)
        assertEquals(200, result.length)
        assertFalse("无扩展名时不应凭空生成", result.contains("."))
    }

    @Test
    fun `oversize name with very long pseudo-extension treats it as no extension`() {
        // ".thisIsAVeryLongExtension" 长度过长（>10），按无扩展名处理 → 直接硬截
        val input = "a".repeat(300) + ".thisIsAVeryLongExtension"
        val result = tool.sanitizeFileName(input)
        assertEquals(200, result.length)
    }

    // ===== 空与 blank =====

    @Test
    fun `empty input returns empty`() {
        assertEquals("", tool.sanitizeFileName(""))
    }

    @Test
    fun `blank input returns empty`() {
        assertEquals("", tool.sanitizeFileName("   "))
        assertEquals("", tool.sanitizeFileName("\t\n"))
    }

    @Test
    fun `only forbidden chars returns empty`() {
        assertEquals("", tool.sanitizeFileName("***"))
        val onlyForbidden = "<>" + "|" + "?:"
        assertEquals("", tool.sanitizeFileName(onlyForbidden))
    }

    // ===== resolveLocalFile(files:// 协议解析) =====

    @Test
    fun `resolveLocalFile passes through absolute path`() {
        // 非 files:// 协议:作为绝对/相对路径直接交给 File(),不解析
        // 跨平台:Windows JVM 会把 "/" 规范化成 "\",所以用 File(...) 再 path 比较
        val rawPath = File("dummy", "foo.txt").absolutePath
        val result = tool.resolveLocalFile(rawPath)
        assertNotNull(result)
        assertEquals(File(rawPath).path, result!!.path)
    }

    @Test
    fun `resolveLocalFile parses files protocol to filesDir-relative`() {
        val result = tool.resolveLocalFile("files://scripts-output/script_xxx.json")
        assertNotNull(result)
        // 解析后是 filesDir/scripts-output/script_xxx.json
        assertEquals(
            File(fakeFilesDir, "scripts-output/script_xxx.json").path,
            result!!.path
        )
    }

    @Test
    fun `resolveLocalFile is case-insensitive on scheme prefix`() {
        val result = tool.resolveLocalFile("FILES://scripts-output/x.json")
        assertNotNull(result)
        assertEquals(
            File(fakeFilesDir, "scripts-output/x.json").path,
            result!!.path
        )
    }

    @Test
    fun `resolveLocalFile rejects empty relative path`() {
        assertNull(tool.resolveLocalFile("files://"))
        assertNull(tool.resolveLocalFile("files://   "))
    }

    @Test
    fun `resolveLocalFile rejects absolute-path-after-scheme (path traversal via leading slash)`() {
        // 防止 files:///etc/passwd 这类越界
        assertNull(tool.resolveLocalFile("files:///etc/passwd"))
    }

    @Test
    fun `resolveLocalFile rejects dotdot segments`() {
        // 防止 files://scripts-output/../../etc/passwd 这类穿越
        // 下游 filesRoot 白名单会兜底,但这里多一道防御
        assertNull(tool.resolveLocalFile("files://scripts-output/../etc/passwd"))
    }

    // ===== READABLE_TEXT_EXTS 覆盖性 =====

    @Test
    fun `readable text exts include all user-listed extensions`() {
        val expected = setOf(
            // 通用文本 / 文档
            "txt", "md", "log",
            // 标记 / 样式
            "html", "css", "xml",
            // 数据 / 配置
            "json", "csv", "tsv", "yaml", "yml", "properties", "ini", "conf",
            // 代码 / 脚本 / 查询
            "kt", "java", "py", "js", "ts", "sh", "sql"
        )
        val missing = expected - FileTool.READABLE_TEXT_EXTS
        assertTrue("应支持用户列出的全部扩展名，缺失: $missing", missing.isEmpty())
    }

    @Test
    fun `readable text exts exclude binary formats`() {
        val binary = setOf("pdf", "docx", "xlsx", "pptx", "doc", "xls", "ppt")
        val unexpected = binary intersect FileTool.READABLE_TEXT_EXTS
        assertTrue("二进制格式不应在文本白名单内，意外命中: $unexpected", unexpected.isEmpty())
    }

    @Test
    fun `readable text exts is lowercase only`() {
        // 防御：上层 ext.lowercase() 已处理大小写，但常量本身应保持一致风格
        FileTool.READABLE_TEXT_EXTS.forEach {
            assertEquals("白名单条目必须小写: $it", it, it.lowercase())
        }
    }
}
