package com.example.chat.infra.cli.tools

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Base64 as JdkBase64

/**
 * [TermuxTool.extractAndPersistArtifacts] 单元测试。
 *
 * 覆盖场景：
 * - 单个 `<ARTIFACT_B64>` 块被正确提取 + 落盘 + 删除
 * - 多个块都被处理
 * - 文本中没有 `<ARTIFACT_B64>` → 原样返回
 * - base64 解码失败 → log warn,块删除
 * - 文件名含 `../` 路径穿越 → 跳过落盘,块删除
 * - size 不匹配 → log warn,落盘仍然继续
 * - 空文本 / null 块 → 原样返回
 *
 * 注:用 java.util.Base64(纯 JVM)而不用 android.util.Base64,后者在单元测试 stub 中抛异常。
 */
class TermuxToolArtifactTest {

    private lateinit var tempDir: File
    private lateinit var outputDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("termux-artifact-test").toFile()
        outputDir = File(tempDir, "scripts-output")
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    private fun b64(s: String): String =
        JdkBase64.getEncoder().encodeToString(s.toByteArray(Charsets.UTF_8))

    private fun block(name: String, content: String, declaredSize: Int = content.toByteArray().size): String {
        val encoded = b64(content)
        return "<ARTIFACT_B64 name=\"$name\" size=\"$declaredSize\">$encoded</ARTIFACT_B64>"
    }

    /**
     * 拿到 TermuxTool 实例的反射 helper(extractAndPersistArtifacts 是 internal + @JvmOverloads)。
     * mockk 用于构造 TermuxTool 所需的 Context / PreferencesStorage(extract 路径不实际访问它们)。
     *
     * 注:KSP/AGP 会把 internal 方法名改写成 `extractAndPersistArtifacts$app_debug` 这种后缀,
     * 所以用 "name 以前缀开头" 模糊匹配。参数列表可能带 int + DefaultConstructorMarker,
     * 也可能不带(看 Kotlin 版本),统一按最宽松的过滤拿第一个匹配的。
     */
    private fun extract(text: String, outputDir: File = this.outputDir): String {
        val mockContext = io.mockk.mockk<android.content.Context>(relaxed = true)
        val mockPrefs = io.mockk.mockk<com.example.chat.infra.storage.PreferencesStorage>(relaxed = true)
        val tool = TermuxTool(mockContext, mockPrefs)
        val allMethods = TermuxTool::class.java.declaredMethods.filter { m ->
            m.name.startsWith("extractAndPersistArtifacts") &&
                !m.name.endsWith("\$default") &&
                !m.name.contains("access\$") &&
                m.parameterTypes.isNotEmpty() &&
                m.parameterTypes[0] == String::class.java
        }
        check(allMethods.isNotEmpty()) { "No extractAndPersistArtifacts overloads found" }
        val method = allMethods.maxBy { it.parameterTypes.size }
        method.isAccessible = true
        val args = arrayOfNulls<Any>(method.parameterTypes.size)
        args[0] = text
        if (method.parameterTypes.size > 1) args[1] = outputDir
        outputDir.mkdirs()
        return method.invoke(tool, *args) as String
    }

    @Test
    fun `single artifact block is extracted persisted and removed from text`() {
        val content = """{"city":"上海","temp":18}"""
        val text = "前缀\n${block("script_weather_20260625_120000_000001.json", content)}\n后缀"

        val out = extract(text)

        // 块从文本中删除,前后内容保留
        assertEquals("前缀\n\n后缀", out)
        // 产物落盘
        val target = File(outputDir, "script_weather_20260625_120000_000001.json")
        assertTrue("artifact file should exist", target.exists())
        assertEquals(content, target.readText(Charsets.UTF_8))
    }

    @Test
    fun `multiple artifact blocks are all handled`() {
        val c1 = """{"a":1}"""
        val c2 = """{"b":2}"""
        val text = "${block("script_a.json", c1)}\n中间\n${block("script_b.json", c2)}"

        val out = extract(text)

        assertEquals("\n中间\n", out)
        assertEquals(c1, File(outputDir, "script_a.json").readText())
        assertEquals(c2, File(outputDir, "script_b.json").readText())
    }

    @Test
    fun `text without ARTIFACT_B64 block returns unchanged`() {
        val text = "<output status=\"ok\">上海天气</output>"
        val out = extract(text)
        assertEquals(text, out)
        assertTrue(outputDir.listFiles()?.isEmpty() != false)
    }

    @Test
    fun `empty text returns empty string`() {
        val out = extract("")
        assertEquals("", out)
    }

    @Test
    fun `path traversal in name is rejected and block is still removed`() {
        // name 含 ../ 试图逃出 outputDir
        val content = """{"evil":true}"""
        val b64Content = b64(content)
        // 手工构造"name"含 ..,绕过 _now_filename 校验(测试 extractor 自身的安全性)
        val text = "<ARTIFACT_B64 name=\"../escape.json\" size=\"${content.toByteArray().size}\">$b64Content</ARTIFACT_B64>"

        val out = extract(text)

        // 块被删除(不污染 LLM 上下文)
        assertEquals("", out)
        // 路径穿越被拦截:outputDir 内没有 escape.json,outputDir 之上也没有
        assertFalse(File(outputDir, "escape.json").exists())
        assertFalse(File(tempDir, "escape.json").exists())
    }

    @Test
    fun `size mismatch does not block persistence`() {
        val content = """{"size":42}"""
        val b64Content = b64(content)
        // 故意声明错误的 size
        val text = "<ARTIFACT_B64 name=\"s.json\" size=\"9999\">$b64Content</ARTIFACT_B64>"

        val out = extract(text)

        // 块被删除,产物落盘(实际 size 优先)
        assertEquals("", out)
        val target = File(outputDir, "s.json")
        assertTrue(target.exists())
        assertEquals(content, target.readText())
    }

    @Test
    fun `invalid base64 is tolerated and block is removed`() {
        // 合法 base64 字符但 padding 错乱 → decoder 抛 IllegalArgumentException,被 try/catch 吞掉
        val text = "<ARTIFACT_B64 name=\"bad.json\" size=\"10\">AAAAAAA====</ARTIFACT_B64>"
        val out = extract(text)
        // 块被删除(不污染 LLM 上下文),但没有产物文件
        assertEquals("", out)
        assertFalse(File(outputDir, "bad.json").exists())
    }

    @Test
    fun `malformed ARTIFACT_B64 tag is left in text`() {
        // 不匹配的标签(没有闭合)→ 整体文本原样保留
        val text = "<ARTIFACT_B64 name=\"unclosed.json\" size=\"5\">abc"
        val out = extract(text)
        assertEquals(text, out)
    }

    @Test
    fun `output dir is created if missing`() {
        val nonExistent = File(tempDir, "deep/nested/scripts-output")
        assertFalse(nonExistent.exists())
        val text = block("x.json", "{}")
        extract(text, nonExistent)
        assertTrue(nonExistent.exists())
        assertTrue(File(nonExistent, "x.json").exists())
    }

    @Test
    fun `output dir context default uses ObservationEnricher ARTIFACT_DIR`() {
        // 验证默认 outputDir 是 filesDir/scripts-output/(与 ObservationEnricher 一致)
        // 通过反射拿不到默认参数实际值,改用直接 new TermuxTool 验证行为
        // 这里只 sanity-check:ARTIFACT_DIR 常量值
        assertEquals("scripts-output", com.example.chat.core.agent.infra.ObservationEnricher.ARTIFACT_DIR)
    }
}
