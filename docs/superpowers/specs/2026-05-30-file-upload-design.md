# 本地文件发送功能设计文档

**日期**: 2026-05-30
**作者**: Claude
**状态**: 已实现

> 实现说明：PDF 解析库由设计稿的 `org.apache.pdfbox:pdfbox:2.0.30` 改为 Android 兼容分支 `com.tom-roush:pdfbox-android:2.0.27.0`（原库依赖 java.awt，在 Android 运行时会崩溃）。用户侧文件气泡未新增独立布局，发送后气泡通过 `bubbleTextOverride` 显示 "[附件] 文件名"摘要，文件全文进入 LLM 上下文。

---

## 1. 功能概述

在聊天界面的展开菜单栏中添加"文件"按钮，允许用户选择本地文件、预览解析内容，并与用户消息一起发送给 LLM。

### 1.1 核心能力

- **文件选择**: 支持多文件选择（最多 3 个）
- **文件预览**: 显示文件名、大小、类型、解析状态和内容摘要
- **文件解析**: 支持纯文本文件和文档文件（PDF、Office）
- **内容发送**: 将文件信息和解析内容发送给 LLM

### 1.2 用户场景

1. 用户点击"+"按钮展开菜单
2. 点击"文件"按钮打开文件选择器
3. 选择文件后自动解析并显示预览
4. 确认无误后点击发送
5. 文件内容作为上下文发送给 LLM

---

## 2. 限制规则

### 2.1 文件大小限制

| 限制项 | 值 | 说明 |
|-------|-----|------|
| 单文件大小 | 5 MB | 选择时校验，超限直接拒绝 |
| 总文件大小 | 15 MB | 所有待发送文件总和 |
| 内容截断阈值 | 1 MB | 超过此大小的文本内容会被截断 |

### 2.2 文件数量限制

- 最多同时预览 **3 个文件**
- 超出数量限制时显示提示，拒绝添加

### 2.3 解析超时

- 单文件解析超时时间: **30 秒**
- 超时视为解析失败，显示错误信息

---

## 3. 文件类型支持

### 3.1 纯文本文件

| 类型 | 扩展名 | 解析方式 |
|-----|--------|---------|
| 文本 | txt | 直接读取 UTF-8 |
| Markdown | md, markdown | 直接读取 |
| JSON | json | 直接读取 |
| CSV | csv | 直接读取 |
| XML | xml | 直接读取 |
| HTML | html, htm | 直接读取 |

### 3.2 代码文件

| 语言 | 扩展名 |
|-----|--------|
| Kotlin | kt, kts |
| Java | java |
| Python | py |
| JavaScript | js, mjs |
| TypeScript | ts, tsx |
| C/C++ | c, cpp, h, hpp |
| Go | go |
| Rust | rs |
| Swift | swift |

解析方式: 直接读取文本内容

### 3.3 文档文件

| 类型 | 扩展名 | 解析库 |
|-----|--------|--------|
| PDF | pdf | Apache PDFBox |
| Word | docx | Apache POI (XWPF) |
| Excel | xlsx | Apache POI (XSSF) |
| PowerPoint | pptx | Apache POI (XSLF) |

**Why**: 这些格式无法直接读取文本，需要专用库提取内容。

**How to apply**: 使用 Apache PDFBox 和 Apache POI 库，在 IO 线程异步解析。

### 3.4 不支持的类型

以下类型选择后显示"不支持解析"错误:
- 二进制文件 (exe, dll, so)
- 压缩文件 (zip, rar, 7z)
- 图片文件 (jpg, png, gif) - 应使用图片功能
- 音视频文件 (mp3, mp4, wav)

---

## 4. 数据模型

### 4.1 PendingFile - 待发送文件

```kotlin
data class PendingFile(
    val uri: Uri,                    // 本地文件 URI (file://)
    val fileName: String,            // 文件名（含扩展名）
    val fileType: String,            // 文件类型（扩展名，小写）
    val fileSize: Long,              // 文件大小（字节）
    val parseState: ParseState,      // 解析状态
    val parsedContent: String?,      // 解析后的完整文本内容
    val contentPreview: String?,     // 内容预览（前 500 字符）
    val isTruncated: Boolean,        // 是否因大小限制被截断
    val error: String?,              // 错误信息（解析失败时）
    val copyTimestamp: Long          // 复制到本地的时间戳
)
```

### 4.2 ParseState - 解析状态枚举

```kotlin
enum class ParseState {
    PENDING,      // 待解析（刚选择）
    PARSING,      // 正在解析
    SUCCESS,      // 解析成功
    FAILED        // 解析失败
}
```

### 4.3 ChatUiMessage 扩展

现有 `ChatUiMessage` 已包含文件字段:
```kotlin
val filePath: String?,
val fileName: String?,
val fileType: String?,
val fileSize: Long
```

新增用户文件消息需要:
- `userFiles: List<PendingFile>` - 用户发送的文件列表
- 或复用现有字段，在发送时转换格式

### 4.4 ChatUiEvent 扩展

```kotlin
data class SendMessage(
    val text: String,
    val imageUris: List<String> = emptyList(),
    val fileUris: List<String> = emptyList(),  // 新增：文件 URI 列表
    val fileContents: List<FileContentForLLM> = emptyList(),  // 新增：解析后的内容
    val hideTextInBubble: Boolean = false
)
```

---

## 5. 组件架构

### 5.1 整体架构图

```
┌─────────────────────────────────────────────────────────────┐
│                       ChatActivity                           │
│  ┌─────────────┐  ┌──────────────┐  ┌──────────────────┐    │
│  │ expandMenu  │  │ filePreview  │  │ inputContainer   │    │
│  │ Container   │  │ Container    │  │                  │    │
│  │ [图片][拍摄] │  │ [文件卡片]   │  │ [发送按钮]       │    │
│  │ [表情][通话] │  │ [解析状态]   │  │                  │    │
│  │ [文件] ←新增│  │ [内容摘要]   │  │                  │    │
│  └─────────────┘  └──────────────┘  └──────────────────┘    │
│         │                  │                │               │
│         ▼                  ▼                ▼               │
│  filePickerLauncher   pendingFiles      sendMessage()       │
└─────────────────────────────────────────────────────────────┘
                              │
                              ▼
┌─────────────────────────────────────────────────────────────┐
│                    FilePreviewManager                        │
│  - pendingFiles: MutableList<PendingFile>                   │
│  - addFile(uri): ValidationResult                           │
│  - removeFile(uri)                                          │
│  - parseAllFiles(): Flow<PendingFile>                       │
│  - validateBeforeSend(): Boolean                            │
│  - clearAll()                                               │
└─────────────────────────────────────────────────────────────┘
                              │
                              ▼
┌─────────────────────────────────────────────────────────────┐
│                      FileParser                              │
│  ┌──────────────┐  ┌──────────────┐  ┌──────────────┐      │
│  │ TextParser   │  │ PdfParser    │  │ OfficeParser │      │
│  │ 直接读取     │  │ PDFBox       │  │ Apache POI   │      │
│  └──────────────┘  └──────────────┘  └──────────────┘      │
│                                                              │
│  parse(uri, fileType): Result<ParsedContent>                 │
└─────────────────────────────────────────────────────────────┘
```

### 5.2 FilePickerLauncher

使用 Android `ActivityResultContracts.OpenMultipleDocuments`:

```kotlin
private val filePickerLauncher = registerForActivityResult(
    ActivityResultContracts.OpenMultipleDocuments()
) { uris: List<Uri> ->
    uris.forEach { uri ->
        handleSelectedFile(uri)
    }
}
```

**Why**: 多文件选择器，支持任意 MIME 类型。

**How to apply**: 设置 MIME 类型过滤 `*/*`，在回调中逐个处理选中的文件。

### 5.3 FilePreviewManager

职责:
1. 管理 `pendingFiles` 列表
2. 验证文件合法性（大小、数量）
3. 复制文件到内部存储
4. 协调异步解析
5. 提供发送前验证

### 5.4 FileParser

职责:
1. 根据文件类型选择解析器
2. 异步解析文件内容
3. 处理大文件截断
4. 返回解析结果

---

## 6. UI 设计

### 6.1 菜单栏按钮

在 `expandMenuContainer` 中添加第五个按钮:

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
        android:src="@drawable/ic_file"
        app:tint="#000000" />

    <TextView
        android:layout_width="wrap_content"
        android:layout_height="wrap_content"
        android:layout_marginTop="4dp"
        android:text="文件"
        android:textSize="11sp" />
</LinearLayout>
```

### 6.2 文件预览容器

复用现有 `imagePreviewContainer` 布局模式，新增 `filePreviewContainer`:

```xml
<androidx.constraintlayout.widget.ConstraintLayout
    android:id="@+id/filePreviewContainer"
    android:layout_width="match_parent"
    android:layout_height="wrap_content"
    android:background="@color/miku_bg"
    android:padding="10dp"
    android:visibility="gone">

    <androidx.recyclerview.widget.RecyclerView
        android:id="@+id/recyclerFilePreview"
        android:layout_width="match_parent"
        android:layout_height="wrap_content"
        android:orientation="horizontal" />

</androidx.constraintlayout.widget.ConstraintLayout>
```

### 6.3 文件预览卡片 (item_file_preview.xml)

```
┌─────────────────────────────────────┐
│ ┌────┐                               │
│ │ 📄 │  filename.txt                 │
│ │icon │  128 KB · TXT                │
│ └────┘                               │
│                                      │
│ 内容预览:                             │
│ "这是文件内容的前500字符..."          │
│                                      │
│ 状态: [解析成功 ✓]                    │
│                              [删除]  │
└─────────────────────────────────────┘
```

XML 布局:
```xml
<androidx.cardview.widget.CardView
    android:layout_width="200dp"
    android:layout_height="wrap_content"
    android:layout_marginEnd="8dp">

    <LinearLayout orientation="vertical">

        <!-- 文件图标 + 名称 -->
        <ImageView android:id="@+id/imageFileIcon" />
        <TextView android:id="@+id/textFileName" />
        <TextView android:id="@+id/textFileInfo" />

        <!-- 内容预览 -->
        <TextView android:id="@+id/textContentPreview"
            android:maxLines="3"
            android:ellipsize="end" />

        <!-- 解析状态 -->
        <TextView android:id="@+id/textParseState" />

        <!-- 删除按钮 -->
        <ImageButton android:id="@+id/btnRemoveFile" />
    </LinearLayout>

</androidx.cardview.widget.CardView>
```

### 6.4 解析状态显示

| 状态 | 显示 | 颜色 |
|-----|------|------|
| PENDING | "等待解析" | 灰色 |
| PARSING | "正在解析..." (带进度动画) | 蓝色 |
| SUCCESS | "解析成功 ✓" | 绿色 |
| FAILED | "解析失败 ✗" + 错误信息 | 红色 |

---

## 7. 文件处理流程

### 7.1 选择与验证流程

```
用户点击"文件"按钮
    │
    ▼
filePickerLauncher.launch()
    │
    ▼
用户选择文件 (onActivityResult)
    │
    ▼
验证文件数量 (已选 + 新选 <= 3?)
    │ ├── 超限 → Snackbar: "最多只能选择3个文件"
    │ └── 通过 → 继续
    ▼
验证单文件大小 (<= 5MB?)
    │ ├── 超限 → Snackbar: "文件过大，最大支持5MB"
    │ └── 通过 → 继续
    ▼
验证总文件大小 (已选大小 + 新文件 <= 15MB?)
    │ ├── 超限 → Snackbar: "文件总大小超过15MB限制"
    │ └── 通过 → 继续
    ▼
复制文件到 cacheDir/files/
    │
    ▼
创建 PendingFile (state=PENDING)
    │
    ▼
添加到 pendingFiles 列表
    │
    ▼
触发异步解析
```

### 7.2 解析流程

```
parseFile(uri, fileType)
    │
    ▼
判断文件类型
    │
    ├── 纯文本/代码 → TextParser
    │       │
    │       ▼
    │       读取文本 (Charsets.UTF_8)
    │       │
    │       ▼
    │       检查大小 (> 1MB?)
    │       ├── 是 → 截取前 N 字符，标记 isTruncated=true
    │       └否 → 保留完整内容
    │
    ├── PDF → PdfParser
    │       │
    │       ▼
    │       PDFBox.extractText()
    │       │
    │       ▼
    │       处理结果
    │
    ├── Office → OfficeParser
    │       │
    │       ▼
    │       Apache POI 提取文本
    │
    └── 不支持 → 返回错误
    │
    ▼
更新 PendingFile 状态
    │
    ├── 成功 → state=SUCCESS, parsedContent, contentPreview
    │
    └── 失败 → state=FAILED, error message
```

### 7.3 发送流程

```
用户点击发送按钮
    │
    ▼
检查 pendingFiles 中是否有 FAILED 状态
    │
    ├── 有失败 → Snackbar: "文件解析失败，请移除或重新选择"
    │             return (阻止发送)
    │
    └── 全部成功 → 继续
    ▼
构建 FileContentForLLM 列表
    │
    ▼
构建发送给 LLM 的消息格式:
    """
    用户输入的文本

    ---附件文件---
    [文件: filename.txt]
    类型: txt
    大小: 128 KB
    内容:
    文件的完整解析内容...

    [文件: report.pdf]
    类型: pdf
    大小: 2.5 MB
    内容:
    PDF 提取的文本内容...
    ---附件结束---
    """
    │
    ▼
调用 ChatViewModel.onEvent(SendMessage)
    │
    ▼
清空 pendingFiles
    │
    ▼
隐藏 filePreviewContainer
```

---

## 8. 发送给 LLM 的格式

### 8.1 单文件格式

```kotlin
fun formatFileForLLM(file: PendingFile): String {
    val sizeStr = FileMessageViewHolder.formatFileSize(file.fileSize)
    val truncatedNote = if (file.isTruncated) "\n(内容过长，已截断)" else ""

    return """
[文件: ${file.fileName}]
类型: ${file.fileType.uppercase()}
大小: $sizeStr$truncatedNote
内容:
${file.parsedContent ?: "无法解析"}
""".trimIndent()
}
```

### 8.2 多文件组合格式

```kotlin
fun formatFilesForLLM(files: List<PendingFile>, userText: String): String {
    val fileSection = if (files.isNotEmpty()) {
        "\n\n---附件文件---\n" +
        files.joinToString("\n\n") { formatFileForLLM(it) } +
        "\n---附件结束---"
    } else ""

    return "$userText$fileSection"
}
```

---

## 9. 依赖库

### 9.1 新增依赖

在 `libs.versions.toml` 中添加:

```toml
[versions]
pdfbox = "2.0.30"
poi = "5.2.5"

[libraries]
pdfbox = { group = "org.apache.pdfbox", name = "pdfbox", version.ref = "pdfbox" }
poi-ooxml = { group = "org.apache.poi", name = "poi-ooxml", version.ref = "poi" }
```

在 `app/build.gradle.kts` 中添加:

```kotlin
implementation(libs.pdfbox)
implementation(libs.poi.ooxml)
```

### 9.2 依赖大小估算

| 库 | 大小 | 说明 |
|---|------|------|
| Apache PDFBox | ~5 MB | PDF 解析 |
| Apache POI (OOXML) | ~2 MB | Office 文档解析 |

**Why**: 这些格式无法用纯文本方式读取，必须使用专用解析库。

**How to apply**: 仅在需要解析 PDF/Office 文件时加载，不影响 APK 基础体积。

---

## 10. 错误处理

### 10.1 错误类型

| 错误 | 触发条件 | 处理方式 |
|-----|---------|---------|
| 文件数量超限 | 选择超过 3 个文件 | Snackbar 提示，拒绝添加 |
| 文件过大 | 单文件 > 5MB | Snackbar 提示，拒绝添加 |
| 总大小超限 | 文件总和 > 15MB | Snackbar 提示，拒绝添加 |
| 文件类型不支持 | 选择二进制/压缩/媒体文件 | 解析失败，显示错误 |
| 解析失败 | PDF/Office 解析异常 | 显示错误，阻止发送 |
| 解析超时 | 解析耗时 > 30秒 | 视为失败，显示超时错误 |
| 文件复制失败 | 无法读取文件内容 | 显示错误，拒绝添加 |

### 10.2 错误恢复

- 所有错误状态允许用户删除文件重新选择
- 解析失败不阻止其他文件的解析
- 发送时如有任何失败文件，整体阻止发送

---

## 11. 实现文件清单

### 11.1 新增文件

| 文件 | 职责 |
|-----|------|
| `ui/chat/model/PendingFile.kt` | 待发送文件数据模型 |
| `ui/chat/manager/FilePreviewManager.kt` | 文件预览管理 |
| `infra/file/FileParser.kt` | 文件解析器入口 |
| `infra/file/TextFileParser.kt` | 纯文本解析 |
| `infra/file/PdfFileParser.kt` | PDF 解析 (PDFBox) |
| `infra/file/OfficeFileParser.kt` | Office 文档解析 (POI) |
| `ui/chat/adapter/FilePreviewAdapter.kt` | 文件预览列表适配器 |
| `res/layout/item_file_preview.xml` | 文件预览卡片布局 |

### 11.2 修改文件

| 文件 | 修改内容 |
|-----|---------|
| `ChatActivity.kt` | 添加文件选择按钮、预览容器、发送逻辑 |
| `ChatViewModel.kt` | 扩展 SendMessage 事件支持文件 |
| `ChatUiState.kt` | 添加 pendingFiles 状态 |
| `ChatUiEvent.kt` | 扩展 SendMessage 事件参数 |
| `activity_chat.xml` | 添加文件按钮、文件预览容器 |
| `libs.versions.toml` | 添加 PDFBox、POI 依赖版本 |
| `app/build.gradle.kts` | 添加依赖声明 |

---

## 12. 测试要点

### 12.1 功能测试

- [ ] 选择单个纯文本文件并发送
- [ ] 选择多个文件（<=3）并发送
- [ ] 选择超过 3 个文件被拒绝
- [ ] 选择超大文件（>5MB）被拒绝
- [ ] PDF 文件解析成功并发送
- [ ] Word/Excel 文件解析成功并发送
- [ ] 解析失败的文件阻止发送
- [ ] 删除预览中的文件后可继续发送

### 12.2 边界测试

- [ ] 选择正好 5MB 的文件（临界值）
- [ ] 选择正好 3 个文件（临界值）
- [ ] 总文件大小正好 15MB（临界值）
- [ ] 空文件解析
- [ ] 特殊编码文件（GBK、UTF-16）
- [ ] 超大文本文件截断逻辑

---

## 13. 后续优化方向

以下为可选优化，不在本次实现范围内:

1. **文件内容智能截断**: 根据 LLM token 限制动态计算截断长度
2. **流式解析**: 大文件分块解析，避免阻塞
3. **解析缓存**: 已解析文件缓存结果，避免重复解析
4. **更多格式支持**: ePub、RTF、ODF 等格式

---

**文档结束**
