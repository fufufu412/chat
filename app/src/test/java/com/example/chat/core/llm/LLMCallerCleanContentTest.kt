package com.example.chat.core.llm

import org.junit.Assert.assertEquals
import org.junit.Test

class LLMCallerCleanContentTest {

    // ── 基础场景：纯文本不受影响 ──

    @Test
    fun `plain text passes through unchanged`() {
        val input = "你好，这是一条普通回复。"
        assertEquals(input, LLMCaller.cleanRawContent(input))
    }

    // ── think 标签清理 ──

    @Test
    fun `think tag is stripped`() {
        val input = "<think>让我想想...</think> 这是最终回复。"
        assertEquals("这是最终回复。", LLMCaller.cleanRawContent(input))
    }

    // ── MiniMax 分隔符清理 ──

    @Test
    fun `minimax separator stripped`() {
        val input = "文件已成功创建并保存。]<]minimax[>[<invoke name=\"finish\">"
        // separator 被清除，invoke 开标签被清除
        assertEquals("文件已成功创建并保存。", LLMCaller.cleanRawContent(input))
    }

    @Test
    fun `minimax separator multiple occurrences`() {
        val input = "aaa]<]minimax[>[bbb]<]minimax[>[ccc"
        assertEquals("aaabbbccc", LLMCaller.cleanRawContent(input))
    }

    // ── MiniMax invoke 标签：剥标签，保留内容 ──

    @Test
    fun `minimax invoke tags stripped but content preserved`() {
        val input = "文件已保存。<invoke name=\"finish\">完成</invoke>这是可见内容。"
        assertEquals("文件已保存。完成这是可见内容。", LLMCaller.cleanRawContent(input))
    }

    @Test
    fun `minimax invoke open tag alone stripped`() {
        val input = "结果。<invoke name=\"finish\">后续"
        assertEquals("结果。后续", LLMCaller.cleanRawContent(input))
    }

    @Test
    fun `minimax invoke close tag alone stripped`() {
        val input = "结果。</invoke>后续"
        assertEquals("结果。后续", LLMCaller.cleanRawContent(input))
    }

    // ── MiniMax answer 标签：剥标签，保留内容 ──

    @Test
    fun `minimax answer tags stripped but content preserved`() {
        val input = "<answer>新文件已保存。</answer>"
        assertEquals("新文件已保存。", LLMCaller.cleanRawContent(input))
    }

    @Test
    fun `minimax answer with surrounding text`() {
        val input = "前缀<answer>核心内容</answer>后缀"
        assertEquals("前缀核心内容后缀", LLMCaller.cleanRawContent(input))
    }

    // ── 综合场景：用户反馈的实际输出 ──

    @Test
    fun `full minimax output cleaned - real world case`() {
        val input = "文件已成功创建并保存。]<]minimax[>[<invoke name=\"finish\">]<]minimax[>[<answer>新文件已保存。\n\n**保存路径**：`/data/user/0/com.example.chatapp/cache/files/heart_v2.html`\n\n**文件名**：heart_v2.html</answer>]<]minimax[>[</invoke>"

        val expected = "文件已成功创建并保存。新文件已保存。\n\n**保存路径**：`/data/user/0/com.example.chatapp/cache/files/heart_v2.html`\n\n**文件名**：heart_v2.html"
        assertEquals(expected, LLMCaller.cleanRawContent(input))
    }

    @Test
    fun `minimax full protocol with separator invoke and answer`() {
        val input = "结果文本]<]minimax[>[<invoke name=\"finish\">]<]minimax[>[<answer>真正的回复内容</answer>]<]minimax[>[</invoke>"
        assertEquals("结果文本真正的回复内容", LLMCaller.cleanRawContent(input))
    }

    // ── 空输入 ──

    @Test
    fun `empty input returns empty`() {
        assertEquals("", LLMCaller.cleanRawContent(""))
    }

    @Test
    fun `whitespace only returns empty`() {
        assertEquals("", LLMCaller.cleanRawContent("   \n\t  "))
    }

    // ── 不影响正常 XML/HTML 内容 ──

    @Test
    fun `normal xml not affected`() {
        val input = "请使用 <div> 标签和 <span> 元素"
        assertEquals(input, LLMCaller.cleanRawContent(input))
    }

    @Test
    fun `markdown code block not affected`() {
        val input = "```html\n<div>hello</div>\n```"
        assertEquals(input, LLMCaller.cleanRawContent(input))
    }
}
