# 本地文件发送功能 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在聊天界面菜单栏新增"文件"按钮，允许用户选择本地文件、解析内容、预览后随消息一起把文件内容作为上下文发送给 LLM。

**Architecture:** 镜像现有图片上传流程（`pendingImageUris` + `ImagePreviewAdapter` + `copyUriToLocal`）。新增 `FilePreviewManager` 管理待发送文件与校验、`FileParser` 体系解析文本/PDF/Office、`FilePreviewAdapter` 渲染预览卡片。发送时把解析内容格式化拼进发给 LLM 的 `text`，UI 气泡只显示用户输入文本。

**Tech Stack:** Kotlin、Android View 体系（ViewBinding）、Hilt、Coroutines、PdfBox-Android（PDF）、Apache POI ooxml（Office）。

---

## 关键假设与对设计文档的偏差（必读）

1. **PDF 解析库偏差（修正错误）**：设计文档第 9 节指定 `org.apache.pdfbox:pdfbox:2.0.30`。该库依赖 `java.awt`，在 Android 运行时会崩溃，无法解析 PDF。**本计划改用 Android 兼容分支 `com.tom-roush:pdfbox-android:2.0.27.0`**，API 基本一致但需在使用前调用 `PDFBoxResourceLoader.init(context)`。这是为了达成文档"PDF 解析成功"的真实目标。
2. **Office 解析**：使用 `org.apache.poi:poi-ooxml:5.2.5`，仅支持 docx/xlsx/pptx（OOXML），不支持老式 doc/xls/ppt（与文档一致）。POI 在 Android 上需要 `coreLibraryDesugaring`（Java 8+ time/stream API）。本计划包含开启 desugaring 的步骤。
3. **用户文件气泡显示**：设计文档第 4.3 节对"用户已发送文件在聊天记录中的展示"留为开放项。为遵循最小修改，本计划**不新增用户侧文件气泡布局**，发送后聊天气泡仅显示用户输入文本，文件内容进入 LLM 上下文。若后续需要展示用户文件卡片，作为独立任务处理。
4. **单元测试范围**：本项目当前无 `app/src/test` 目录，文件选择/解析强依赖 Android `Context`/`Uri`，无法在 JVM 上纯单元测试。本计划仅对**纯逻辑**（LLM 格式化、大小/数量校验、文本截断）编写 JUnit 测试；解析器与 UI 集成通过编译 + 手动测试清单验证。

---

## File Structure（文件职责划分）

**新增文件：**

| 文件 | 职责 |
|-----|------|
| `app/src/main/java/com/example/chat/ui/chat/model/PendingFile.kt` | 待发送文件数据模型 + `ParseState` 枚举 |
| `app/src/main/java/com/example/chat/infra/file/ParsedFileContent.kt` | 解析结果数据模型 |
| `app/src/main/java/com/example/chat/infra/file/FileParser.kt` | 解析入口：按类型分发到各解析器；含文本截断与 LLM 格式化纯函数 |
| `app/src/main/java/com/example/chat/infra/file/TextFileParser.kt` | 纯文本/代码解析（UTF-8 读取） |
| `app/src/main/java/com/example/chat/infra/file/PdfFileParser.kt` | PDF 解析（PdfBox-Android） |
| `app/src/main/java/com/example/chat/infra/file/OfficeFileParser.kt` | docx/xlsx/pptx 解析（Apache POI） |
| `app/src/main/java/com/example/chat/ui/chat/manager/FilePreviewManager.kt` | 管理 `pendingFiles` 列表、校验、协调异步解析、发送前校验 |
| `app/src/main/java/com/example/chat/ui/chat/adapter/FilePreviewAdapter.kt` | 文件预览横向列表适配器 |
| `app/src/main/res/layout/item_file_preview.xml` | 文件预览卡片布局 |
| `app/src/test/java/com/example/chat/infra/file/FileFormatTest.kt` | LLM 格式化 + 截断纯逻辑测试 |
| `app/src/test/java/com/example/chat/ui/chat/manager/FileValidationTest.kt` | 大小/数量校验纯逻辑测试 |

**修改文件：**

| 文件 | 修改内容 |
|-----|---------|
| `gradle/libs.versions.toml` | 新增 pdfbox-android、poi-ooxml、desugar 版本与库声明 |
| `app/build.gradle.kts` | 开启 coreLibraryDesugaring，添加依赖；packaging 排除 POI 冲突资源 |
| `app/src/main/res/layout/activity_chat.xml` | 菜单栏新增"文件"按钮、新增 filePreviewContainer |
| `app/src/main/java/com/example/chat/ui/chat/ChatActivity.kt` | 文件选择 launcher、预览管理、发送时拼接文件内容 |

> 说明：`ChatUiEvent.SendMessage` 不新增参数——解析后的文件内容在 `ChatActivity.sendMessage()` 内拼接进 `text` 字段，复用现有 LLM 通路（`text` 即发给模型的内容）。`hideTextInBubble` 不适用（用户输入文本仍需在气泡显示）。

---

## Task 1: 添加依赖（PdfBox-Android + POI + desugaring）

**Files:**
- Modify: `gradle/libs.versions.toml`
- Modify: `app/build.gradle.kts`

- [ ] **Step 1: 在 `gradle/libs.versions.toml` 的 `[versions]` 末尾追加版本**

在 `markwon = "4.6.2"` 这一行之后追加：

```toml
pdfboxAndroid = "2.0.27.0"
poi = "5.2.5"
desugarJdkLibs = "2.0.4"
```

- [ ] **Step 2: 在 `[libraries]` 末尾（`play-services-location` 那一行之后）追加库声明**

```toml
# 文件解析
pdfbox-android = { group = "com.tom-roush", name = "pdfbox-android", version.ref = "pdfboxAndroid" }
poi-ooxml = { group = "org.apache.poi", name = "poi-ooxml", version.ref = "poi" }
desugar-jdk-libs = { group = "com.android.tools", name = "desugar_jdk_libs", version.ref = "desugarJdkLibs" }
```

- [ ] **Step 3: 在 `app/build.gradle.kts` 的 `android { compileOptions { ... } }` 中开启 desugaring**

找到 `compileOptions { ... }` 块（POI 用到 Java 8+ time/stream API，Android minSdk 较低时必须 desugar）。在 `sourceCompatibility`/`targetCompatibility` 同级新增一行：

```kotlin
    compileOptions {
        // ... 现有 sourceCompatibility / targetCompatibility 保持不变 ...
        isCoreLibraryDesugaringEnabled = true
    }
```

- [ ] **Step 4: 在 `app/build.gradle.kts` 的 `android { }` 块内新增 packaging 排除（避免 POI 重复资源冲突）**

```kotlin
    packaging {
        resources {
            excludes += setOf(
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt",
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
            )
        }
    }
```

> 若已存在 `packaging { }` 块，则把 excludes 合并进去，不要重复声明块。

- [ ] **Step 5: 在 `app/build.gradle.kts` 的 `dependencies { }` 块中添加依赖**

```kotlin
    implementation(libs.pdfbox.android)
    implementation(libs.poi.ooxml)
    coreLibraryDesugaring(libs.desugar.jdk.libs)
```

- [ ] **Step 6: 验证依赖可解析（Gradle 同步/编译）**

Run: `./gradlew :app:dependencies --configuration debugRuntimeClasspath -q | grep -E "pdfbox-android|poi-ooxml"`
Expected: 输出包含 `com.tom-roush:pdfbox-android:2.0.27.0` 与 `org.apache.poi:poi-ooxml:5.2.5`

- [ ] **Step 7: Commit**

```bash
git add gradle/libs.versions.toml app/build.gradle.kts
git commit -m "build: add pdfbox-android, poi-ooxml deps and desugaring for file parsing"
```

---

## Task 2: 数据模型 PendingFile / ParseState / ParsedFileContent

**Files:**
- Create: `app/src/main/java/com/example/chat/ui/chat/model/PendingFile.kt`
- Create: `app/src/main/java/com/example/chat/infra/file/ParsedFileContent.kt`

- [ ] **Step 1: 创建 `ParsedFileContent.kt`**

```kotlin
package com.example.chat.infra.file

/**
 * 文件解析结果
 * @param content 解析出的文本内容（可能已被截断）
 * @param isTruncated 是否因大小限制被截断
 */
data class ParsedFileContent(
    val content: String,
    val isTruncated: Boolean
)
```

- [ ] **Step 2: 创建 `PendingFile.kt`**

```kotlin
package com.example.chat.ui.chat.model

import android.net.Uri

/**
 * 待发送的本地文件
 */
data class PendingFile(
    val uri: Uri,                    // 复制到本地后的 file:// URI
    val fileName: String,            // 文件名（含扩展名）
    val fileType: String,            // 扩展名（小写，无点）
    val fileSize: Long,              // 文件大小（字节）
    val parseState: ParseState = ParseState.PENDING,
    val parsedContent: String? = null,   // 解析后的完整（或截断后）文本
    val contentPreview: String? = null,  // 内容预览（前 500 字符）
    val isTruncated: Boolean = false,    // 是否因大小限制被截断
    val error: String? = null            // 解析失败时的错误信息
)

/**
 * 文件解析状态
 */
enum class ParseState {
    PENDING,   // 待解析（刚选择）
    PARSING,   // 正在解析
    SUCCESS,   // 解析成功
    FAILED     // 解析失败
}
```

- [ ] **Step 3: 验证编译**

Run: `./gradlew :app:compileDebugKotlin -q`
Expected: BUILD SUCCESSFUL（无新报错）

- [ ] **Step 4: Commit**

```bash
git add app/src/main/java/com/example/chat/ui/chat/model/PendingFile.kt app/src/main/java/com/example/chat/infra/file/ParsedFileContent.kt
git commit -m "feat: add PendingFile and ParsedFileContent models for file upload"
```

## Task 3: FileParser 常量、支持类型判断、截断与 LLM 格式化（TDD）

本任务实现可在 JVM 上纯测试的核心逻辑：类型支持判断、文本截断、LLM 格式化。解析器的真正 IO 部分在后续任务。

**Files:**
- Create: `app/src/main/java/com/example/chat/infra/file/FileParser.kt`
- Test: `app/src/test/java/com/example/chat/infra/file/FileFormatTest.kt`

- [ ] **Step 1: 先写失败测试 `FileFormatTest.kt`**

```kotlin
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
```

- [ ] **Step 2: 运行测试，确认因 FileParser 不存在而失败**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.chat.infra.file.FileFormatTest" -q`
Expected: FAIL，编译错误 "unresolved reference: FileParser"

- [ ] **Step 3: 创建 `FileParser.kt`（先实现纯逻辑 + 占位 parse）**

```kotlin
package com.example.chat.infra.file

import android.content.Context
import android.net.Uri

/**
 * 文件解析入口：按扩展名分发到具体解析器。
 * 同时承载可在 JVM 单测的纯逻辑：类型判断、截断、LLM 格式化。
 */
object FileParser {

    // 内容截断阈值（字符数）。设计文档第 2.1 节为 1MB，这里以字符近似。
    const val CONTENT_TRUNCATE_CHARS = 200_000
    const val PREVIEW_CHARS = 500

    private val TEXT_TYPES = setOf(
        "txt", "text", "md", "markdown", "json", "csv", "xml", "html", "htm",
        "kt", "kts", "java", "py", "js", "mjs", "ts", "tsx",
        "c", "cpp", "h", "hpp", "go", "rs", "swift"
    )
    private val PDF_TYPES = setOf("pdf")
    private val OFFICE_TYPES = setOf("docx", "xlsx", "pptx")

    fun isSupported(fileType: String): Boolean {
        val t = fileType.lowercase()
        return t in TEXT_TYPES || t in PDF_TYPES || t in OFFICE_TYPES
    }

    /** 截断到阈值字符数 */
    fun truncate(content: String): ParsedFileContent {
        return if (content.length > CONTENT_TRUNCATE_CHARS) {
            ParsedFileContent(content.substring(0, CONTENT_TRUNCATE_CHARS), isTruncated = true)
        } else {
            ParsedFileContent(content, isTruncated = false)
        }
    }

    /** 用于 LLM 格式化的轻量结构（避免依赖 Android Uri，便于测试） */
    data class LLMFile(
        val fileName: String,
        val fileType: String,
        val fileSizeBytes: Long,
        val parsedContent: String,
        val isTruncated: Boolean
    )

    fun formatFileSize(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${bytes / 1024} KB"
        else -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
    }

    fun formatFileForLLM(
        fileName: String,
        fileType: String,
        fileSizeBytes: Long,
        parsedContent: String,
        isTruncated: Boolean
    ): String {
        val sizeStr = formatFileSize(fileSizeBytes)
        val truncatedNote = if (isTruncated) "\n(内容过长，已截断)" else ""
        return """
[文件: $fileName]
类型: ${fileType.uppercase()}
大小: $sizeStr$truncatedNote
内容:
$parsedContent
""".trimIndent()
    }

    fun formatFilesForLLM(files: List<LLMFile>, userText: String): String {
        if (files.isEmpty()) return userText
        val section = "\n\n---附件文件---\n" +
            files.joinToString("\n\n") {
                formatFileForLLM(it.fileName, it.fileType, it.fileSizeBytes, it.parsedContent, it.isTruncated)
            } +
            "\n---附件结束---"
        return "$userText$section"
    }

    /**
     * 解析文件内容。在 IO 线程调用。
     * @return 成功返回 ParsedFileContent；失败抛异常（由调用方捕获）
     */
    suspend fun parse(context: Context, uri: Uri, fileType: String): ParsedFileContent {
        val t = fileType.lowercase()
        return when {
            t in TEXT_TYPES -> TextFileParser.parse(context, uri)
            t in PDF_TYPES -> PdfFileParser.parse(context, uri)
            t in OFFICE_TYPES -> OfficeFileParser.parse(context, uri, t)
            else -> throw IllegalArgumentException("不支持解析的文件类型: $fileType")
        }
    }
}
```

> 注意：此时 `TextFileParser`/`PdfFileParser`/`OfficeFileParser` 尚未创建，`parse()` 会编译失败。**纯逻辑测试用 `:app:testDebugUnitTest` 只编译被引用到的符号？不——Kotlin 整体编译。** 因此本步骤先把 `parse()` 内三个分支临时改为 `TODO("see Task 4-6")`，待 Task 4-6 创建解析器后再恢复。为避免反复改动，下面 Step 3b 给出临时实现。

- [ ] **Step 3b: 临时占位 `parse()`，保证本任务可独立编译测试**

将上面的 `parse(...)` 函数体临时替换为：

```kotlin
    suspend fun parse(context: Context, uri: Uri, fileType: String): ParsedFileContent {
        // 占位：解析器在 Task 4-6 实现后恢复真实分发逻辑
        throw NotImplementedError("parsers wired in Task 4-6")
    }
```

- [ ] **Step 4: 运行测试，确认通过**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.chat.infra.file.FileFormatTest" -q`
Expected: PASS（8 个测试全部通过）

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/example/chat/infra/file/FileParser.kt app/src/test/java/com/example/chat/infra/file/FileFormatTest.kt
git commit -m "feat: add FileParser pure logic (type check, truncate, LLM formatting) with tests"
```

## Task 4: TextFileParser（纯文本/代码解析）

**Files:**
- Create: `app/src/main/java/com/example/chat/infra/file/TextFileParser.kt`

- [ ] **Step 1: 创建 `TextFileParser.kt`**

```kotlin
package com.example.chat.infra.file

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 纯文本/代码文件解析：直接按 UTF-8 读取，超阈值截断。
 */
object TextFileParser {
    suspend fun parse(context: Context, uri: Uri): ParsedFileContent = withContext(Dispatchers.IO) {
        val text = context.contentResolver.openInputStream(uri)?.use { input ->
            input.readBytes().toString(Charsets.UTF_8)
        } ?: throw IllegalStateException("无法读取文件内容")
        FileParser.truncate(text)
    }
}
```

- [ ] **Step 2: 验证编译**

Run: `./gradlew :app:compileDebugKotlin -q`
Expected: BUILD SUCCESSFUL

- [ ] **Step 3: Commit**

```bash
git add app/src/main/java/com/example/chat/infra/file/TextFileParser.kt
git commit -m "feat: add TextFileParser for plain text and code files"
```

---

## Task 5: PdfFileParser（PdfBox-Android）

**Files:**
- Create: `app/src/main/java/com/example/chat/infra/file/PdfFileParser.kt`

- [ ] **Step 1: 创建 `PdfFileParser.kt`**

```kotlin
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
```

- [ ] **Step 2: 验证编译**

Run: `./gradlew :app:compileDebugKotlin -q`
Expected: BUILD SUCCESSFUL（import `com.tom_roush.pdfbox.*` 解析成功）

- [ ] **Step 3: Commit**

```bash
git add app/src/main/java/com/example/chat/infra/file/PdfFileParser.kt
git commit -m "feat: add PdfFileParser using pdfbox-android"
```

---

## Task 6: OfficeFileParser（Apache POI）+ 恢复 FileParser.parse 分发

**Files:**
- Create: `app/src/main/java/com/example/chat/infra/file/OfficeFileParser.kt`
- Modify: `app/src/main/java/com/example/chat/infra/file/FileParser.kt`（恢复 Task 3 的占位）

- [ ] **Step 1: 创建 `OfficeFileParser.kt`**

```kotlin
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
```

- [ ] **Step 2: 恢复 `FileParser.parse()` 真实分发逻辑**

将 Task 3 Step 3b 的占位 `parse()` 替换回真实实现：

```kotlin
    suspend fun parse(context: Context, uri: Uri, fileType: String): ParsedFileContent {
        val t = fileType.lowercase()
        return when {
            t in TEXT_TYPES -> TextFileParser.parse(context, uri)
            t in PDF_TYPES -> PdfFileParser.parse(context, uri)
            t in OFFICE_TYPES -> OfficeFileParser.parse(context, uri, t)
            else -> throw IllegalArgumentException("不支持解析的文件类型: $fileType")
        }
    }
```

> `TEXT_TYPES` / `PDF_TYPES` / `OFFICE_TYPES` 为 FileParser 私有集合，分发用 `t in XXX_TYPES`，与 `isSupported` 一致。

- [ ] **Step 3: 验证编译 + 运行 FileFormatTest 仍通过**

Run: `./gradlew :app:compileDebugKotlin :app:testDebugUnitTest --tests "com.example.chat.infra.file.FileFormatTest" -q`
Expected: BUILD SUCCESSFUL；测试 PASS

- [ ] **Step 4: Commit**

```bash
git add app/src/main/java/com/example/chat/infra/file/OfficeFileParser.kt app/src/main/java/com/example/chat/infra/file/FileParser.kt
git commit -m "feat: add OfficeFileParser and wire FileParser dispatch"
```

## Task 7: FilePreviewManager（校验逻辑 TDD + 列表管理）

校验逻辑（数量/大小）做成可纯测试的静态函数；列表与解析协调用实例方法。

**Files:**
- Create: `app/src/main/java/com/example/chat/ui/chat/manager/FilePreviewManager.kt`
- Test: `app/src/test/java/com/example/chat/ui/chat/manager/FileValidationTest.kt`

- [ ] **Step 1: 先写失败测试 `FileValidationTest.kt`**

```kotlin
package com.example.chat.ui.chat.manager

import com.example.chat.ui.chat.manager.FilePreviewManager.ValidationResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FileValidationTest {

    @Test
    fun acceptsFileWithinLimits() {
        val r = FilePreviewManager.validateNewFile(
            currentCount = 0, currentTotalBytes = 0L, newFileBytes = 1_000_000L
        )
        assertEquals(ValidationResult.Ok, r)
    }

    @Test
    fun rejectsWhenCountExceeded() {
        val r = FilePreviewManager.validateNewFile(
            currentCount = 3, currentTotalBytes = 0L, newFileBytes = 100L
        )
        assertTrue(r is ValidationResult.TooMany)
    }

    @Test
    fun rejectsWhenSingleFileTooLarge() {
        val r = FilePreviewManager.validateNewFile(
            currentCount = 0, currentTotalBytes = 0L,
            newFileBytes = FilePreviewManager.MAX_SINGLE_FILE_BYTES + 1
        )
        assertTrue(r is ValidationResult.FileTooLarge)
    }

    @Test
    fun rejectsWhenTotalExceeded() {
        val r = FilePreviewManager.validateNewFile(
            currentCount = 1,
            currentTotalBytes = FilePreviewManager.MAX_TOTAL_BYTES - 100L,
            newFileBytes = 1_000L
        )
        assertTrue(r is ValidationResult.TotalTooLarge)
    }

    @Test
    fun acceptsExactlyAtSingleLimit() {
        val r = FilePreviewManager.validateNewFile(
            currentCount = 0, currentTotalBytes = 0L,
            newFileBytes = FilePreviewManager.MAX_SINGLE_FILE_BYTES
        )
        assertEquals(ValidationResult.Ok, r)
    }
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.chat.ui.chat.manager.FileValidationTest" -q`
Expected: FAIL，"unresolved reference: FilePreviewManager"

- [ ] **Step 3: 创建 `FilePreviewManager.kt`（第 1 段：常量、校验、数据访问）**

```kotlin
package com.example.chat.ui.chat.manager

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.example.chat.infra.file.FileParser
import com.example.chat.ui.chat.model.ParseState
import com.example.chat.ui.chat.model.PendingFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * 管理待发送文件：校验、复制到本地、异步解析、发送前校验。
 * 仅在主线程被 ChatActivity 调用；解析切换到 IO。
 */
class FilePreviewManager(private val context: Context) {

    companion object {
        const val MAX_FILES = 3
        const val MAX_SINGLE_FILE_BYTES = 5L * 1024 * 1024   // 5MB
        const val MAX_TOTAL_BYTES = 15L * 1024 * 1024        // 15MB
        const val PARSE_TIMEOUT_MS = 30_000L

        /** 纯校验逻辑（可单测）：新文件能否加入 */
        fun validateNewFile(
            currentCount: Int,
            currentTotalBytes: Long,
            newFileBytes: Long
        ): ValidationResult = when {
            currentCount >= MAX_FILES -> ValidationResult.TooMany
            newFileBytes > MAX_SINGLE_FILE_BYTES -> ValidationResult.FileTooLarge
            currentTotalBytes + newFileBytes > MAX_TOTAL_BYTES -> ValidationResult.TotalTooLarge
            else -> ValidationResult.Ok
        }
    }

    sealed class ValidationResult {
        data object Ok : ValidationResult()
        data object TooMany : ValidationResult()
        data object FileTooLarge : ValidationResult()
        data object TotalTooLarge : ValidationResult()
    }

    private val _files = mutableListOf<PendingFile>()
    val files: List<PendingFile> get() = _files.toList()

    fun count(): Int = _files.size
    fun totalBytes(): Long = _files.sumOf { it.fileSize }
    fun isEmpty(): Boolean = _files.isEmpty()
    fun hasFailed(): Boolean = _files.any { it.parseState == ParseState.FAILED }

    fun removeAt(uri: Uri) {
        _files.removeAll { it.uri == uri }
    }

    fun clear() {
        _files.clear()
    }
    // 第 2 段在 Step 4 追加
}
```

- [ ] **Step 4: 运行 FileValidationTest 确认通过**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.chat.ui.chat.manager.FileValidationTest" -q`
Expected: PASS（5 个测试通过）

- [ ] **Step 5: 在 `FilePreviewManager` 类末尾（`clear()` 之后、类右括号之前）追加添加/复制/解析逻辑**

```kotlin

    /**
     * 查询 URI 的文件名与大小（content resolver）。
     */
    private fun queryNameAndSize(uri: Uri): Pair<String, Long> {
        var name = "file"
        var size = 0L
        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
            if (c.moveToFirst()) {
                if (nameIdx >= 0) name = c.getString(nameIdx) ?: name
                if (sizeIdx >= 0) size = c.getLong(sizeIdx)
            }
        }
        return name to size
    }

    private fun extOf(fileName: String): String =
        fileName.substringAfterLast('.', "").lowercase()

    /**
     * 校验并把 URI 复制到 cacheDir/files/，创建 PENDING 的 PendingFile。
     * @return 成功返回 PendingFile；失败返回 ValidationResult（非 Ok）或 null（复制失败）
     */
    suspend fun addFile(uri: Uri): AddResult = withContext(Dispatchers.IO) {
        val (name, size) = queryNameAndSize(uri)
        val validation = validateNewFile(count(), totalBytes(), size)
        if (validation != ValidationResult.Ok) {
            return@withContext AddResult.Rejected(validation)
        }
        val ext = extOf(name)
        if (!FileParser.isSupported(ext)) {
            return@withContext AddResult.Rejected(ValidationResult.Ok, unsupported = true)
        }
        val localUri = copyToLocal(uri, name) ?: return@withContext AddResult.CopyFailed
        val pending = PendingFile(
            uri = localUri,
            fileName = name,
            fileType = ext,
            fileSize = size,
            parseState = ParseState.PENDING
        )
        _files.add(pending)
        AddResult.Added(pending)
    }

    private fun copyToLocal(uri: Uri, name: String): Uri? = try {
        val input = context.contentResolver.openInputStream(uri) ?: return null
        val dir = File(context.cacheDir, "files").apply { mkdirs() }
        val out = File(dir, "${System.currentTimeMillis()}_$name")
        out.outputStream().use { input.copyTo(it) }
        Uri.fromFile(out)
    } catch (e: Exception) {
        null
    }

    /**
     * 解析单个文件，返回更新后的 PendingFile，并写回内部列表。
     * 超时 / 异常都标记为 FAILED。
     */
    suspend fun parse(target: PendingFile): PendingFile {
        markState(target.uri, ParseState.PARSING)
        val updated = try {
            val result = withTimeoutOrNull(PARSE_TIMEOUT_MS) {
                FileParser.parse(context, target.uri, target.fileType)
            } ?: throw IllegalStateException("解析超时")
            target.copy(
                parseState = ParseState.SUCCESS,
                parsedContent = result.content,
                contentPreview = result.content.take(FileParser.PREVIEW_CHARS),
                isTruncated = result.isTruncated,
                error = null
            )
        } catch (e: Exception) {
            target.copy(parseState = ParseState.FAILED, error = e.message ?: "解析失败")
        }
        replace(updated)
        return updated
    }

    private fun markState(uri: Uri, state: ParseState) {
        val idx = _files.indexOfFirst { it.uri == uri }
        if (idx >= 0) _files[idx] = _files[idx].copy(parseState = state)
    }

    private fun replace(file: PendingFile) {
        val idx = _files.indexOfFirst { it.uri == file.uri }
        if (idx >= 0) _files[idx] = file
    }

    /** 构建发送给 LLM 的完整文本（用户文本 + 附件） */
    fun buildLLMText(userText: String): String {
        val llmFiles = _files
            .filter { it.parseState == ParseState.SUCCESS }
            .map {
                FileParser.LLMFile(
                    fileName = it.fileName,
                    fileType = it.fileType,
                    fileSizeBytes = it.fileSize,
                    parsedContent = it.parsedContent ?: "",
                    isTruncated = it.isTruncated
                )
            }
        return FileParser.formatFilesForLLM(llmFiles, userText)
    }

    sealed class AddResult {
        data class Added(val file: PendingFile) : AddResult()
        data class Rejected(val reason: ValidationResult, val unsupported: Boolean = false) : AddResult()
        data object CopyFailed : AddResult()
    }
```

- [ ] **Step 6: 验证编译 + 全部单测通过**

Run: `./gradlew :app:compileDebugKotlin :app:testDebugUnitTest --tests "com.example.chat.*" -q`
Expected: BUILD SUCCESSFUL；FileFormatTest + FileValidationTest 全部 PASS

- [ ] **Step 7: Commit**

```bash
git add app/src/main/java/com/example/chat/ui/chat/manager/FilePreviewManager.kt app/src/test/java/com/example/chat/ui/chat/manager/FileValidationTest.kt
git commit -m "feat: add FilePreviewManager with validation, copy, async parse"
```

## Task 8: 文件预览卡片布局 + FilePreviewAdapter

复用现有 `ic_file*` 图标与 `FileMessageViewHolder.getFileTypeVisuals()` 选图标逻辑。

**Files:**
- Create: `app/src/main/res/layout/item_file_preview.xml`
- Create: `app/src/main/java/com/example/chat/ui/chat/adapter/FilePreviewAdapter.kt`

- [ ] **Step 1: 创建 `item_file_preview.xml`**

```xml
<?xml version="1.0" encoding="utf-8"?>
<androidx.cardview.widget.CardView xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:app="http://schemas.android.com/apk/res-auto"
    xmlns:tools="http://schemas.android.com/tools"
    android:layout_width="200dp"
    android:layout_height="wrap_content"
    android:layout_marginEnd="8dp"
    app:cardCornerRadius="10dp"
    app:cardElevation="1dp">

    <LinearLayout
        android:layout_width="match_parent"
        android:layout_height="wrap_content"
        android:orientation="vertical"
        android:padding="10dp">

        <!-- 图标 + 文件名 -->
        <LinearLayout
            android:layout_width="match_parent"
            android:layout_height="wrap_content"
            android:gravity="center_vertical"
            android:orientation="horizontal">

            <ImageView
                android:id="@+id/imageFileIcon"
                android:layout_width="32dp"
                android:layout_height="32dp"
                android:src="@drawable/ic_file"
                tools:ignore="ContentDescription" />

            <LinearLayout
                android:layout_width="0dp"
                android:layout_height="wrap_content"
                android:layout_marginStart="8dp"
                android:layout_weight="1"
                android:orientation="vertical">

                <TextView
                    android:id="@+id/textFileName"
                    android:layout_width="match_parent"
                    android:layout_height="wrap_content"
                    android:ellipsize="middle"
                    android:fontFamily="sans-serif-medium"
                    android:maxLines="1"
                    android:textColor="#4A4A4A"
                    android:textSize="13sp"
                    tools:text="report.pdf" />

                <TextView
                    android:id="@+id/textFileInfo"
                    android:layout_width="match_parent"
                    android:layout_height="wrap_content"
                    android:textColor="#8A8A8A"
                    android:textSize="11sp"
                    tools:text="128 KB · PDF" />
            </LinearLayout>

            <ImageButton
                android:id="@+id/btnRemoveFile"
                android:layout_width="22dp"
                android:layout_height="22dp"
                android:background="?attr/selectableItemBackgroundBorderless"
                android:contentDescription="移除"
                android:src="@drawable/ic_clear"
                app:tint="#999999" />
        </LinearLayout>

        <!-- 内容预览 -->
        <TextView
            android:id="@+id/textContentPreview"
            android:layout_width="match_parent"
            android:layout_height="wrap_content"
            android:layout_marginTop="8dp"
            android:ellipsize="end"
            android:maxLines="3"
            android:textColor="#666666"
            android:textSize="11sp"
            android:visibility="gone"
            tools:text="这是文件内容的前 500 字符预览..."
            tools:visibility="visible" />

        <!-- 解析状态 -->
        <TextView
            android:id="@+id/textParseState"
            android:layout_width="wrap_content"
            android:layout_height="wrap_content"
            android:layout_marginTop="6dp"
            android:textSize="11sp"
            tools:text="解析成功 ✓" />
    </LinearLayout>

</androidx.cardview.widget.CardView>
```

- [ ] **Step 2: 创建 `FilePreviewAdapter.kt`**

```kotlin
package com.example.chat.ui.chat.adapter

import android.graphics.Color
import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.databinding.ItemFilePreviewBinding
import com.example.chat.infra.file.FileParser
import com.example.chat.ui.chat.model.ParseState
import com.example.chat.ui.chat.model.PendingFile

class FilePreviewAdapter(
    private val onRemove: (Uri) -> Unit
) : ListAdapter<PendingFile, FilePreviewAdapter.VH>(Diff()) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemFilePreviewBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return VH(binding, onRemove)
    }

    override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(getItem(position))

    class VH(
        private val binding: ItemFilePreviewBinding,
        private val onRemove: (Uri) -> Unit
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(file: PendingFile) {
            binding.textFileName.text = file.fileName
            binding.textFileInfo.text =
                "${FileParser.formatFileSize(file.fileSize)} · ${file.fileType.uppercase()}"

            val (iconRes, _) = FileMessageViewHolder.getFileTypeVisuals(file.fileType)
            binding.imageFileIcon.setImageResource(iconRes)

            // 内容预览
            if (!file.contentPreview.isNullOrBlank()) {
                binding.textContentPreview.visibility = View.VISIBLE
                binding.textContentPreview.text = file.contentPreview
            } else {
                binding.textContentPreview.visibility = View.GONE
            }

            // 解析状态
            when (file.parseState) {
                ParseState.PENDING -> {
                    binding.textParseState.text = "等待解析"
                    binding.textParseState.setTextColor(Color.GRAY)
                }
                ParseState.PARSING -> {
                    binding.textParseState.text = "正在解析..."
                    binding.textParseState.setTextColor(Color.parseColor("#2196F3"))
                }
                ParseState.SUCCESS -> {
                    binding.textParseState.text = "解析成功 ✓"
                    binding.textParseState.setTextColor(Color.parseColor("#4CAF50"))
                }
                ParseState.FAILED -> {
                    binding.textParseState.text = "解析失败 ✗ ${file.error ?: ""}"
                    binding.textParseState.setTextColor(Color.parseColor("#F44336"))
                }
            }

            binding.btnRemoveFile.setOnClickListener { onRemove(file.uri) }
        }
    }

    class Diff : DiffUtil.ItemCallback<PendingFile>() {
        override fun areItemsTheSame(o: PendingFile, n: PendingFile) = o.uri == n.uri
        override fun areContentsTheSame(o: PendingFile, n: PendingFile) = o == n
    }
}
```

- [ ] **Step 3: 验证编译**

Run: `./gradlew :app:compileDebugKotlin -q`
Expected: BUILD SUCCESSFUL（`ItemFilePreviewBinding` 由 ViewBinding 自动生成）

- [ ] **Step 4: Commit**

```bash
git add app/src/main/res/layout/item_file_preview.xml app/src/main/java/com/example/chat/ui/chat/adapter/FilePreviewAdapter.kt
git commit -m "feat: add file preview card layout and FilePreviewAdapter"
```

## Task 9: 修改 activity_chat.xml（新增"文件"按钮 + 文件预览容器）

**Files:**
- Modify: `app/src/main/res/layout/activity_chat.xml`

- [ ] **Step 1: 在 `expandMenuContainer` 的最后一个子项 `btnSelectVoiceCall`（通话）的 `</LinearLayout>` 之后、`expandMenuContainer` 的结束 `</LinearLayout>` 之前，新增"文件"按钮**

参考探查到的结构：`btnSelectVoiceCall` 是菜单内最后一个子 `LinearLayout`（图标 `ic_phone` + 文本"通话"）。在它闭合标签之后插入：

```xml
                <LinearLayout
                    android:id="@+id/btnSelectFile"
                    android:layout_width="0dp"
                    android:layout_height="wrap_content"
                    android:layout_weight="1"
                    android:gravity="center"
                    android:orientation="vertical"
                    android:padding="6dp">

                    <ImageView
                        android:layout_width="40dp"
                        android:layout_height="40dp"
                        android:background="@null"
                        android:padding="8dp"
                        android:src="@drawable/ic_file"
                        app:tint="#000000" />

                    <TextView
                        android:layout_width="wrap_content"
                        android:layout_height="wrap_content"
                        android:layout_marginTop="4dp"
                        android:fontFamily="sans-serif-medium"
                        android:text="文件"
                        android:textColor="@color/text_primary"
                        android:textSize="11sp" />
                </LinearLayout>
```

> 5 个子项都用 `layout_weight="1"`，新增后自动五等分。

- [ ] **Step 2: 在 `imagePreviewContainer` 的结束 `</androidx.constraintlayout.widget.ConstraintLayout>` 之后，新增文件预览容器**

`imagePreviewContainer` 位于 `inputAreaContainer` 内、`inputContainer` 之前（探查报告 activity_chat.xml 第 283–303 行）。在其闭合标签后插入：

```xml
            <!-- File Preview Container -->
            <androidx.constraintlayout.widget.ConstraintLayout
                android:id="@+id/filePreviewContainer"
                android:layout_width="match_parent"
                android:layout_height="wrap_content"
                android:background="@color/miku_bg"
                android:padding="10dp"
                android:visibility="gone"
                tools:visibility="visible">

                <androidx.recyclerview.widget.RecyclerView
                    android:id="@+id/recyclerFilePreview"
                    android:layout_width="match_parent"
                    android:layout_height="wrap_content"
                    android:orientation="horizontal"
                    app:layout_constraintBottom_toBottomOf="parent"
                    app:layout_constraintEnd_toEndOf="parent"
                    app:layout_constraintStart_toStartOf="parent"
                    app:layout_constraintTop_toTopOf="parent" />

            </androidx.constraintlayout.widget.ConstraintLayout>
```

- [ ] **Step 3: 验证布局可编译（资源链接）**

Run: `./gradlew :app:processDebugResources -q`
Expected: BUILD SUCCESSFUL（无重复 id / 无未定义资源）

- [ ] **Step 4: Commit**

```bash
git add app/src/main/res/layout/activity_chat.xml
git commit -m "feat: add file button and file preview container to chat layout"
```

## Task 10: ChatActivity 接线（选择 / 预览 / 解析 / 发送）

镜像图片流程。`ChatActivity` 关键锚点（来自探查，行号为近似定位）：
- 待发送图片字段 `pendingImageUris` + `imagePreviewAdapter`（~90-92）
- `imagePickerLauncher`（~110-145）与 `copyUriToLocal`（~134-145）
- onCreate 中适配器装配（~216-224）
- 菜单按钮监听 `btnSelectImage`/`btnSelectVoiceCall`（~495-521）
- `updateImagePreview()`（~603-609）
- `updateSendButtonState()`（~706-732，`hasImages` 判断）
- `sendMessage()`（~734-745）

**Files:**
- Modify: `app/src/main/java/com/example/chat/ui/chat/ChatActivity.kt`

- [ ] **Step 1: 新增 import**

在文件 import 区追加：

```kotlin
import com.example.chat.ui.chat.adapter.FilePreviewAdapter
import com.example.chat.ui.chat.manager.FilePreviewManager
import com.example.chat.ui.chat.model.PendingFile
```

- [ ] **Step 2: 在 `pendingImageUris` / `imagePreviewAdapter` 字段附近新增文件相关字段**

在 `private lateinit var imagePreviewAdapter: ImagePreviewAdapter` 之后追加：

```kotlin
    // 文件上传
    private val filePreviewManager by lazy { FilePreviewManager(applicationContext) }
    private lateinit var filePreviewAdapter: FilePreviewAdapter
```

- [ ] **Step 3: 在 `imagePickerLauncher` 声明之后新增文件选择 launcher**

文件选择用 SAF 的 `OpenMultipleDocuments`（无需存储权限，支持多选）。在 `imagePickerLauncher = registerForActivityResult(...) { ... }` 整个声明块之后追加：

```kotlin
    // 文件选择 launcher（SAF，多选，任意 MIME）
    private val filePickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        uris.forEach { uri -> handleSelectedFile(uri) }
    }
```

- [ ] **Step 4: 新增 import（ActivityResultContracts 已存在，无需重复）。在 onCreate 中图片适配器装配之后，装配文件预览适配器**

在 `binding.recyclerImagePreview.apply { ... adapter = imagePreviewAdapter }` 之后追加：

```kotlin
        // 文件预览适配器
        filePreviewAdapter = FilePreviewAdapter { uri ->
            filePreviewManager.removeAt(uri)
            updateFilePreview()
        }
        binding.recyclerFilePreview.apply {
            layoutManager = LinearLayoutManager(this@ChatActivity, LinearLayoutManager.HORIZONTAL, false)
            adapter = filePreviewAdapter
        }
```

- [ ] **Step 5: 在 `btnSelectVoiceCall` 监听块之后新增"文件"按钮监听**

```kotlin
        // Expand menu - select file
        binding.btnSelectFile.setOnClickListener {
            hideExpandMenu()
            // OpenMultipleDocuments 接受 MIME 数组；用 */* 放开，由解析阶段判定是否支持
            filePickerLauncher.launch(arrayOf("*/*"))
        }
```

- [ ] **Step 6: 新增 `handleSelectedFile` / `updateFilePreview` 方法（放在 `updateImagePreview()` 附近）**

`handleSelectedFile` 在主线程被回调，内部用 `lifecycleScope` 调用挂起的 `addFile` 与 `parse`。需要的 import：`androidx.lifecycle.lifecycleScope`、`kotlinx.coroutines.launch` 已存在。

```kotlin
    private fun handleSelectedFile(uri: Uri) {
        lifecycleScope.launch {
            when (val result = filePreviewManager.addFile(uri)) {
                is FilePreviewManager.AddResult.Rejected -> {
                    val msg = when {
                        result.unsupported -> "不支持解析该文件类型"
                        result.reason is FilePreviewManager.ValidationResult.TooMany -> "最多只能选择3个文件"
                        result.reason is FilePreviewManager.ValidationResult.FileTooLarge -> "文件过大，最大支持5MB"
                        result.reason is FilePreviewManager.ValidationResult.TotalTooLarge -> "文件总大小超过15MB限制"
                        else -> "无法添加该文件"
                    }
                    Snackbar.make(binding.root, msg, Snackbar.LENGTH_SHORT).show()
                }
                FilePreviewManager.AddResult.CopyFailed -> {
                    Snackbar.make(binding.root, "文件读取失败", Snackbar.LENGTH_SHORT).show()
                }
                is FilePreviewManager.AddResult.Added -> {
                    updateFilePreview()
                    // 异步解析，完成后刷新该卡片
                    filePreviewManager.parse(result.file)
                    updateFilePreview()
                }
            }
        }
    }

    private fun updateFilePreview() {
        val list = filePreviewManager.files
        filePreviewAdapter.submitList(list)
        binding.filePreviewContainer.isVisible = list.isNotEmpty()
        updateSendButtonState()
    }
```

- [ ] **Step 7: 修改 `updateSendButtonState()`，把"有文件"纳入可发送判断**

找到 `val hasImages = pendingImageUris.isNotEmpty()` 这一行，在其后新增并修改 `shouldShow`：

```kotlin
        val hasImages = pendingImageUris.isNotEmpty()
        val hasFiles = !filePreviewManager.isEmpty()
        val shouldShow = hasText || hasImages || hasFiles
```

（其余逻辑不变。）

- [ ] **Step 8: 扩展 `ChatUiEvent.SendMessage` 增加 `bubbleTextOverride`（分离气泡文本与 LLM 文本）**

`SendMessage` 当前只有单一 `text`，既做气泡内容又做 LLM 输入。带文件时，气泡应显示"用户原文 + 附件名"，而 LLM 应收到完整附件全文。最小扩展：新增可选参数 `bubbleTextOverride`，默认 `null` 时行为与现状完全一致（向后兼容，`retry()`/`sendImageMessage()` 无需改动）。

修改 `app/src/main/java/com/example/chat/ui/chat/ChatUiState.kt` 的 `SendMessage`：

```kotlin
    data class SendMessage(
        val text: String,
        val imageUris: List<String> = emptyList(),
        val hideTextInBubble: Boolean = false,
        val bubbleTextOverride: String? = null   // 非空时气泡显示它，text 仍发给 LLM
    ) : ChatUiEvent()
```

- [ ] **Step 9: 修改 `ChatViewModel`，用 `bubbleTextOverride` 建 UI 消息、用 `text` 发 LLM**

`onEvent` 分发（找到 `is ChatUiEvent.SendMessage ->` 一行）改为：

```kotlin
            is ChatUiEvent.SendMessage ->
                sendMessage(event.text, event.imageUris, event.hideTextInBubble, event.bubbleTextOverride)
```

`sendMessage` 签名新增参数；`createUserUiMessage` 用 override 文本，`processMessageInBackground` 仍用完整 `text`：

```kotlin
    private fun sendMessage(
        text: String,
        imageUris: List<String> = emptyList(),
        hideTextInBubble: Boolean = false,
        bubbleTextOverride: String? = null
    ) {
        // ... 前面 sessionId 校验、_uiState 更新、quotedMessage 获取均不变 ...

        val userMessage = orchestrator.createUserUiMessage(
            text = bubbleTextOverride ?: text,   // 气泡显示：有 override 用 override
            imageUris = imageUris,
            quotedMessage = quotedMessage,
            hideTextInBubble = hideTextInBubble
        )

        // ... _uiState.update { messages + userMessage } 不变 ...

        currentGenerationJob = backgroundTaskExecutor.processMessageInBackground(
            chatOrchestrator = orchestrator,
            text = text,                          // LLM 收到完整文本（含附件）
            imageUris = imageUris,
            quotedMessage = quotedMessage,
            sessionId = sessionId,
            toolCallback = toolCallback,
            // ... onSuccess / onFailure 回调不变 ...
        )

        backgroundTaskExecutor.saveMessageInBackground(orchestrator, userMessage, sessionId)
    }
```

> 仅改 `createUserUiMessage` 的 `text` 入参为 `bubbleTextOverride ?: text`，其余方法体保持不变。

- [ ] **Step 10: 修改 `ChatActivity.sendMessage()`，带文件时拼接 LLM 文本、气泡显示摘要**

将现有 `sendMessage()`（探查 ~734-745）替换为：

```kotlin
    private fun sendMessage() {
        val text = binding.editTextInput.text?.toString() ?: ""
        val imageUris = pendingImageUris.map { it.toString() }
        val hasFiles = !filePreviewManager.isEmpty()

        if (text.isBlank() && imageUris.isEmpty() && !hasFiles) return
        if (hasFiles && filePreviewManager.hasFailed()) {
            Snackbar.make(binding.root, "文件解析失败，请移除或重新选择", Snackbar.LENGTH_SHORT).show()
            return
        }

        if (hasFiles) {
            val llmText = filePreviewManager.buildLLMText(text)   // 用户文字 + 附件全文 → LLM
            val fileNames = filePreviewManager.files.joinToString("、") { it.fileName }
            val bubble = if (text.isBlank()) "[附件] $fileNames" else "$text\n[附件] $fileNames"
            viewModel.onEvent(
                ChatUiEvent.SendMessage(
                    text = llmText,
                    imageUris = imageUris,
                    bubbleTextOverride = bubble
                )
            )
        } else {
            viewModel.onEvent(ChatUiEvent.SendMessage(text, imageUris))
        }

        binding.editTextInput.text?.clear()
        pendingImageUris.clear()
        updateImagePreview()
        filePreviewManager.clear()
        updateFilePreview()
    }
```


- [ ] **Step 11: 验证编译**

Run: `./gradlew :app:compileDebugKotlin -q`
Expected: BUILD SUCCESSFUL

- [ ] **Step 12: Commit**

```bash
git add app/src/main/java/com/example/chat/ui/chat/ChatActivity.kt app/src/main/java/com/example/chat/ui/chat/ChatUiState.kt app/src/main/java/com/example/chat/ui/chat/ChatViewModel.kt
git commit -m "feat: wire file selection, preview, parse and send in ChatActivity"
```

## Task 11: 完整构建 + 手动测试清单

**Files:** 无（验证任务）

- [ ] **Step 1: 全量单元测试**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.chat.*" -q`
Expected: FileFormatTest + FileValidationTest 全部 PASS

- [ ] **Step 2: 构建 Debug APK**

Run: `./gradlew :app:assembleDebug -q`
Expected: BUILD SUCCESSFUL（POI/PdfBox 与 desugaring 正常打包，无 dex/资源冲突）

- [ ] **Step 3: 手动功能测试（在真机/模拟器，对照设计文档第 12 节）**

功能：
- [ ] 点击"+"→"文件"，选择单个 .txt，预览显示文件名/大小/类型/内容预览/"解析成功 ✓"，发送后 LLM 能引用其内容
- [ ] 选择多个文件（≤3）并发送
- [ ] 选择第 4 个文件 → Snackbar "最多只能选择3个文件"
- [ ] 选择 >5MB 文件 → Snackbar "文件过大，最大支持5MB"
- [ ] 选择 .pdf，解析成功并发送（验证 PdfBox-Android 初始化正常）
- [ ] 选择 .docx / .xlsx / .pptx，解析成功并发送
- [ ] 选择 .zip / .exe → 卡片显示"解析失败"或被拒"不支持解析该文件类型"
- [ ] 解析失败的文件存在时点发送 → Snackbar "文件解析失败，请移除或重新选择"，阻止发送
- [ ] 删除预览中的文件后可继续发送
- [ ] 纯发文件（无输入文字）气泡显示 "[附件] 文件名"；带文字时显示 "文字\n[附件] 文件名"

边界：
- [ ] 总大小接近 15MB（多文件累加）超限被拒
- [ ] 空文件解析不崩溃
- [ ] 超大文本文件被截断（卡片仍显示成功，发送内容带"已截断"标记）

- [ ] **Step 4: 更新设计文档状态（可选）**

将 `docs/superpowers/specs/2026-05-30-file-upload-design.md` 顶部 `状态: 待实现` 改为 `状态: 已实现`，并补一句 PDF 库改用 pdfbox-android 的说明。

- [ ] **Step 5: 最终提交**

```bash
git add -A
git commit -m "test: verify file upload build and add manual test checklist results"
```

---

## Self-Review（对照 spec 的覆盖检查）

- **文件选择/多选/数量限制** → Task 7（validateNewFile）+ Task 10（launcher/handleSelectedFile）✓
- **大小限制（单 5MB / 总 15MB）** → Task 7（validateNewFile + 单测）✓
- **内容截断阈值** → Task 3（truncate + 单测）✓
- **文本/代码类型** → Task 3 TEXT_TYPES + Task 4 TextFileParser ✓
- **PDF（PDFBox）** → Task 5（偏差为 pdfbox-android，已记录）✓
- **Office（POI docx/xlsx/pptx）** → Task 6 ✓
- **不支持类型报错** → Task 3 isSupported + Task 7 addFile（unsupported 分支）✓
- **解析超时 30s** → Task 7（withTimeoutOrNull PARSE_TIMEOUT_MS）✓
- **PendingFile / ParseState 模型** → Task 2 ✓
- **预览卡片 UI + 状态颜色** → Task 8（item_file_preview + Adapter 状态着色）✓
- **菜单"文件"按钮 + 预览容器** → Task 9 ✓
- **LLM 格式化（单/多文件，附件标记）** → Task 3 formatFileForLLM/formatFilesForLLM + 单测 ✓
- **发送流程：失败阻止、清空预览** → Task 10 ✓
- **依赖声明** → Task 1 ✓

**已知偏差（已在文档顶部记录）：** ①PDF 库改用 pdfbox-android；②不新增用户侧文件气泡布局，改用 `bubbleTextOverride` 显示附件名摘要；③单测仅覆盖纯逻辑。

---

**计划结束**
