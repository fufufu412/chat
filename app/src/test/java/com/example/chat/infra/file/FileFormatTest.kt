package com.example.chat.infra.file

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileFormatTest {

    @Test
    fun textTypeIsSupported() {
        assertTrue(FileParser.isSupported("txt"))
        assertTrue(FileParser.isSupported("KT"))   // 大小写无关
        assertTrue(FileParser.isSupported("pdf"))
        assertTrue(FileParser.isSupported("docx"))
    }

    @Test
    fun binaryTypeIsNotSupported() {
        assertFalse(FileParser.isSupported("exe"))
        assertFalse(FileParser.isSupported("zip"))
        assertFalse(FileParser.isSupported("png"))
        assertFalse(FileParser.isSupported("mp4"))
    }

    @Test
    fun shortTextIsNotTruncated() {
        val result = FileParser.truncate("hello")
        assertEquals("hello", result.content)
        assertFalse(result.isTruncated)
    }

    @Test
    fun longTextIsTruncatedToThreshold() {
        val big = "a".repeat(FileParser.CONTENT_TRUNCATE_CHARS + 1000)
        val result = FileParser.truncate(big)
        assertEquals(FileParser.CONTENT_TRUNCATE_CHARS, result.content.length)
        assertTrue(result.isTruncated)
    }

    @Test
    fun formatSingleFileContainsNameTypeAndContent() {
        val out = FileParser.formatFileForLLM(
            fileName = "note.txt",
            fileType = "txt",
            fileSizeBytes = 1024L,
            parsedContent = "hello world",
            isTruncated = false
        )
        assertTrue(out.contains("note.txt"))
        assertTrue(out.contains("TXT"))
        assertTrue(out.contains("hello world"))
        assertFalse(out.contains("已截断"))
    }

    @Test
    fun formatTruncatedFileHasTruncationNote() {
        val out = FileParser.formatFileForLLM(
            fileName = "big.txt", fileType = "txt",
            fileSizeBytes = 2_000_000L, parsedContent = "x", isTruncated = true
        )
        assertTrue(out.contains("已截断"))
    }

    @Test
    fun formatFilesForLLMWrapsWithMarkers() {
        val files = listOf(
            FileParser.LLMFile("a.txt", "txt", 10L, "AAA", false),
            FileParser.LLMFile("b.md", "md", 20L, "BBB", false)
        )
        val out = FileParser.formatFilesForLLM(files, "用户问题")
        assertTrue(out.startsWith("用户问题"))
        assertTrue(out.contains("---附件文件---"))
        assertTrue(out.contains("---附件结束---"))
        assertTrue(out.contains("a.txt"))
        assertTrue(out.contains("b.md"))
    }

    @Test
    fun formatFilesForLLMEmptyReturnsUserTextOnly() {
        val out = FileParser.formatFilesForLLM(emptyList(), "只有文本")
        assertEquals("只有文本", out)
    }
}
