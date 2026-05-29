# 文件创建工具设计文档

## 概述

实现一个文件创建工具（FileTool），允许 Agent 根据用户对话创建特定格式的文件（txt, md, json, csv 等），保存到应用私有目录，并在聊天界面以美观的莫兰迪色系卡片展示，支持点击 WebView 预览和长按分享。

## 架构总览

```
用户对话 → Orchestrator → file_manage_agent (Skill)
                                    ↓
                              FileTool.createFile()
                                    ↓
                         context.filesDir/created_files/{timestamp}_{fileName}
                                    ↓
                         返回文件元信息 JSON → 聊天消息 (type=FILE)
                                    ↓
                         FileMessageViewHolder (莫兰迪卡片)
                                    ↓
                    点击 → WebView 预览弹窗 | 长按 → FileProvider 分享
```

## 1. FileTool（CLI 工具层）

### 位置
`app/src/main/java/com/example/chat/infra/cli/tools/FileTool.kt`

### 定义

```kotlin
@Tool(name = "FileTool", category = "文件管理")
class FileTool(private val context: Context) {

    @ToolMethod(
        name = "createFile",
        title = "创建文件",
        description = "创建指定格式的文件并保存到设备本地。返回文件路径和元信息。"
    )
    suspend fun createFile(
        @ToolParam("fileName", description = "文件名，含扩展名") fileName: String,
        @ToolParam("content", description = "文件内容") content: String,
        @ToolParam("fileType", description = "文件类型：txt/md/json/csv/xml/html/kt/java/py等", defaultValue = "txt") fileType: String
    ): String
}
```

### 安全策略

- **不标记 `@DangerousOp`**：写入应用私有目录 `context.filesDir`，无安全风险
- **文件名 sanitize**：移除 `..`、`/`、`\`、`\0` 等路径分隔符和特殊字符
- **内容大小限制**：单文件最大 5MB
- **无需运行时权限**：`context.filesDir` 是应用私有目录

### 存储路径

```
context.filesDir/created_files/{timestamp}_{sanitizedFileName}
```

### 返回值

JSON 格式：
```json
{
  "filePath": "/data/data/com.example.chat/files/created_files/1717000000_note.md",
  "fileName": "note.md",
  "fileType": "md",
  "size": 1234
}
```

### 注册

在 `LocalToolRegistry.registerDefaultTools()` 中添加：
```kotlin
register("FileTool", FileTool(context))
```

## 2. Skill 声明

### 位置
`app/src/main/assets/skills/file_manage_agent.md`

### 内容

```yaml
---
id: file_manage_agent
name: 文件管理
domain: local
priority: 5
appendable: true
triggerKeywords: [创建文件, 写文件, 生成文件, 保存文件, 文件, 写入, 导出, 笔记, 备忘录]
capabilitySummary: 文件管理：创建文本文件（txt/md/json/csv/xml/html/代码文件等），保存到设备本地。
toolNames: [createFile]
---
# 文件管理 Agent 工作指南

## 角色定位
你负责根据用户需求创建文件并保存到设备本地。

### 使用规范
- 根据用户描述的内容和格式创建对应文件
- 文件名应简洁有意义，使用用户指定的名称或根据内容自动命名
- fileType 根据文件扩展名自动推断

### 错误处理
- 文件名非法时，返回明确提示
- 内容超过 5MB 时，提示用户精简内容
```

## 3. 聊天 UI

### 3.1 ChatUiMessage 扩展

`type` 新增值：`"FILE"`

新增字段：
```kotlin
val filePath: String? = null,      // 文件本地路径
val fileName: String? = null,      // 文件名
val fileType: String? = null,      // 文件类型 (md, json, txt...)
val fileSize: Long = 0L            // 文件大小（字节）
```

### 3.2 FileMessageViewHolder

**布局文件**：`res/layout/item_message_file.xml`

卡片结构：
```
┌─────────────────────────────┐
│  [icon]   filename.md       │
│           1.2 KB · MD       │
└─────────────────────────────┘
```

**样式规范**：
- 圆角 12dp
- 无阴影，使用莫兰迪背景色区分
- 内边距 12dp
- 文件名：14sp，深灰 `#4A4A4A`，单行省略
- 副标题（大小 + 类型）：12sp，`#8A8A8A`

### 3.3 文件类型视觉映射（莫兰迪色系）

| 文件类型 | 卡片背景色 | 图标色 | 图标描述 |
|---------|-----------|--------|---------|
| md | #F2E8E4（暖粉灰） | #C4A69A | 文档图标 |
| txt | #E8EDE4（灰绿） | #9AB09A | 文本图标 |
| json | #E4E8F2（灰蓝） | #9AA4C4 | 花括号图标 |
| csv | #F2F0E4（暖黄灰） | #B8B09A | 表格图标 |
| xml/html | #E8E4F2（灰紫） | #A49AC4 | 标签图标 |
| kt/java | #E4F0F2（灰青） | #9AB4B8 | 代码图标 |
| py | #EDE8E4（米灰） | #B0A49A | 代码图标 |
| 其他 | #EBEBEB（中性灰） | #A0A0A0 | 通用图标 |

### 3.4 交互

- **点击** → 打开 WebView 全屏预览弹窗
- **长按** → 弹出分享选项，通过 FileProvider 分享文件

### 3.5 ChatMessageAdapter 集成

在 `ChatMessageAdapter` 中：
- 新增 `VIEW_TYPE_FILE` 常量
- `getItemViewType()` 中识别 `type == "FILE"`
- `onCreateViewHolder()` 中创建 `FileMessageViewHolder`
- `onBindViewHolder()` 中绑定文件数据

## 4. WebView 预览弹窗

### 布局
`res/layout/dialog_file_preview.xml`

结构：
- 顶部栏：文件名 TextView + 关闭按钮 ImageButton
- 中间：WebView（match_parent）
- 背景蒙版 dimAmount=0.85f

### 渲染模板
`assets/file_preview.html`

内嵌 JS 库（打包在 assets 中，离线可用）：
- `marked.min.js` — Markdown 渲染
- `highlight.min.js` + 一个莫兰迪风格主题 CSS — 代码高亮

渲染逻辑（根据 fileType）：
- **md** → `marked.parse(content)` 渲染为 HTML
- **json** → `JSON.stringify(JSON.parse(content), null, 2)` + highlight.js
- **txt/csv** → 等宽字体原样显示（`<pre>` 标签）
- **代码文件**（kt, java, py, xml, html） → highlight.js 语法高亮

内容注入方式：`webView.loadDataWithBaseURL("file:///android_asset/", html, "text/html", "UTF-8", null)`

### 弹窗实现

在 ChatActivity 中新增 `showFilePreviewDialog(filePath, fileName, fileType)` 方法，模式与现有 `showImagePreviewDialog` 一致。

## 5. 文件分享（FileProvider）

### AndroidManifest.xml

如果尚未声明 FileProvider，需添加：
```xml
<provider
    android:name="androidx.core.content.FileProvider"
    android:authorities="${applicationId}.fileprovider"
    android:exported="false"
    android:grantUriPermissions="true">
    <meta-data
        android:name="android.support.FILE_PROVIDER_PATHS"
        android:resource="@xml/file_paths" />
</provider>
```

### res/xml/file_paths.xml

```xml
<paths>
    <files-path name="created_files" path="created_files/" />
</paths>
```

### 分享 Intent

```kotlin
val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
val intent = Intent(Intent.ACTION_SEND).apply {
    type = getMimeType(fileType)
    putExtra(Intent.EXTRA_STREAM, uri)
    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
}
context.startActivity(Intent.createChooser(intent, "分享文件"))
```

## 6. 数据流

```
1. 用户: "帮我创建一个 Markdown 笔记"
2. Orchestrator 路由到 file_manage_agent
3. Agent 调用 FileTool.createFile(fileName="note.md", content="...", fileType="md")
4. FileTool 写入文件，返回 JSON 元信息
5. Agent 返回结果，包含文件信息
6. ChatViewModel 解析结果，构造 ChatUiMessage(type="FILE", filePath=..., fileName=..., fileType=..., fileSize=...)
7. ChatMessageAdapter 渲染 FileMessageViewHolder（莫兰迪卡片）
8. 用户点击 → showFilePreviewDialog() → WebView 渲染
9. 用户长按 → FileProvider 分享
```

## 7. 不涉及的内容

- 不需要运行时权限（应用私有目录）
- 不需要 Splash 权限引导
- 不标记 DangerousOp
- 不支持二进制文件创建（仅文本类文件）
