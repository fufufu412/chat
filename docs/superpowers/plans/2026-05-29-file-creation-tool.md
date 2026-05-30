# 文件创建工具 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 实现 FileTool 让 Agent 创建文件，在聊天界面以莫兰迪色系卡片展示，点击 WebView 弹窗预览，长按分享。

**Architecture:** FileTool 写文件到 `context.filesDir/created_files/`，通过 `ToolExecutionCallback.onFileCreated` 回调即时推送 FILE 类型消息到 UI。ChatMessageAdapter 新增 FileMessageViewHolder 渲染卡片。预览弹窗使用 WebView + marked.js/highlight.js 渲染。

**Tech Stack:** Kotlin, Android View Binding, WebView, FileProvider, marked.js, highlight.js

**Spec:** `docs/superpowers/specs/2026-05-29-file-creation-tool-design.md`

---

## File Structure

### 新建文件
| 文件 | 职责 |
|------|------|
| `app/src/main/java/com/example/chat/infra/cli/tools/FileTool.kt` | 文件创建工具，写文件到私有目录 |
| `app/src/main/assets/skills/file_manage_agent.md` | Skill 声明 |
| `app/src/main/res/layout/item_message_file.xml` | 文件卡片消息布局 |
| `app/src/main/java/com/example/chat/ui/chat/adapter/FileMessageViewHolder.kt` | 文件卡片 ViewHolder |
| `app/src/main/res/layout/dialog_file_preview.xml` | 文件预览弹窗布局 |
| `app/src/main/res/drawable/bg_file_card_md.xml` | MD 文件卡片背景 |
| `app/src/main/res/drawable/bg_file_card_txt.xml` | TXT 文件卡片背景 |
| `app/src/main/res/drawable/bg_file_card_json.xml` | JSON 文件卡片背景 |
| `app/src/main/res/drawable/bg_file_card_csv.xml` | CSV 文件卡片背景 |
| `app/src/main/res/drawable/bg_file_card_code.xml` | 代码文件卡片背景 |
| `app/src/main/res/drawable/bg_file_card_markup.xml` | XML/HTML 文件卡片背景 |
| `app/src/main/res/drawable/bg_file_card_default.xml` | 默认文件卡片背景 |
| `app/src/main/res/drawable/ic_file_md.xml` | MD 图标 |
| `app/src/main/res/drawable/ic_file_txt.xml` | TXT 图标 |
| `app/src/main/res/drawable/ic_file_json.xml` | JSON 图标 |
| `app/src/main/res/drawable/ic_file_csv.xml` | CSV 图标 |
| `app/src/main/res/drawable/ic_file_code.xml` | 代码图标 |
| `app/src/main/res/drawable/ic_file_markup.xml` | XML/HTML 图标 |
| `app/src/main/assets/file_preview/preview.html` | WebView 预览模板 |
| `app/src/main/assets/file_preview/marked.min.js` | Markdown 渲染库 |
| `app/src/main/assets/file_preview/highlight.min.js` | 代码高亮库 |
| `app/src/main/assets/file_preview/highlight.css` | 莫兰迪风格高亮主题 |

### 修改文件
| 文件 | 修改内容 |
|------|---------|
| `app/src/main/java/com/example/chat/infra/cli/core/registry/LocalToolRegistry.kt:59` | 注册 FileTool |
| `app/src/main/java/com/example/chat/ui/chat/ChatUiState.kt:93-119` | ChatUiMessage 新增文件字段 |
| `app/src/main/java/com/example/chat/core/response/DefaultResponseGenerator.kt:20-29` | ToolExecutionCallback 新增 onFileCreated |
| `app/src/main/java/com/example/chat/core/chat/ReActChatCoordinator.kt:248` | 检测 createFile 工具结果，触发回调 |
| `app/src/main/java/com/example/chat/ui/chat/ChatViewModel.kt:419` | 实现 onFileCreated 回调，创建 FILE 消息 |
| `app/src/main/java/com/example/chat/ui/chat/adapter/ChatMessageAdapter.kt:109-228` | 新增 VIEW_TYPE_FILE，创建/绑定 FileMessageViewHolder |
| `app/src/main/java/com/example/chat/ui/chat/ChatActivity.kt:179` | 新增 onFileClick/onFileLongPress 回调 + showFilePreviewDialog 方法 |
| `app/src/main/res/values/themes.xml:89` | 新增 FilePreviewDialog 主题 |

---

### Task 1: FileTool — 文件创建工具

**Files:**
- Create: `app/src/main/java/com/example/chat/infra/cli/tools/FileTool.kt`
- Modify: `app/src/main/java/com/example/chat/infra/cli/core/registry/LocalToolRegistry.kt:46-60`

- [ ] **Step 1: 创建 FileTool.kt**

```kotlin
package com.example.chat.infra.cli.tools

import android.content.Context
import com.example.chat.annotations.Tool
import com.example.chat.annotations.ToolMethod
import com.example.chat.annotations.ToolParam
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * 文件创建工具
 * 创建文本文件并保存到应用私有目录
 */
@Tool(name = "FileTool", category = "文件管理")
class FileTool(private val context: Context) {

    companion object {
        private const val MAX_FILE_SIZE = 5 * 1024 * 1024 // 5MB
        private const val DIR_NAME = "created_files"
    }

    @ToolMethod(
        title = "创建文件",
        description = "创建指定格式的文本文件并保存到设备本地。支持 txt/md/json/csv/xml/html/kt/java/py 等格式。返回文件路径和元信息 JSON。"
    )
    suspend fun createFile(
        @ToolParam("fileName", description = "文件名，需包含扩展名，如 note.md、data.json") fileName: String,
        @ToolParam("content", description = "文件内容") content: String,
        @ToolParam("fileType", defaultValue = "txt", description = "文件类型：txt/md/json/csv/xml/html/kt/java/py 等") fileType: String = "txt"
    ): String = withContext(Dispatchers.IO) {
        // 安全校验：文件名 sanitize
        val sanitized = sanitizeFileName(fileName)
        if (sanitized.isBlank()) {
            return@withContext "错误：文件名无效"
        }

        // 大小校验
        val contentBytes = content.toByteArray(Charsets.UTF_8)
        if (contentBytes.size > MAX_FILE_SIZE) {
            return@withContext "错误：文件内容超过 5MB 限制（当前 ${contentBytes.size / 1024}KB）"
        }

        // 创建目录
        val dir = File(context.filesDir, DIR_NAME)
        if (!dir.exists()) dir.mkdirs()

        // 写入文件
        val timestamp = System.currentTimeMillis()
        val targetFile = File(dir, "${timestamp}_${sanitized}")
        targetFile.writeBytes(contentBytes)

        // 返回 JSON 元信息
        JSONObject().apply {
            put("filePath", targetFile.absolutePath)
            put("fileName", sanitized)
            put("fileType", fileType.lowercase())
            put("size", targetFile.length())
        }.toString()
    }

    /**
     * 清理文件名，移除路径穿越和特殊字符
     */
    private fun sanitizeFileName(name: String): String {
        return name
            .replace("..", "")
            .replace("/", "")
            .replace("\\", "")
            .replace("\u0000", "")
            .trim()
    }
}
```

- [ ] **Step 2: 注册 FileTool**

修改 `app/src/main/java/com/example/chat/infra/cli/core/registry/LocalToolRegistry.kt`。

在 `registerDefaultTools()` 方法中，在 `register("ImageGenerateTool", ImageGenerateTool(context))` 行（line 59）后添加：

```kotlin
register("FileTool", FileTool(context))
```

在文件顶部添加 import：

```kotlin
import com.example.chat.infra.cli.tools.FileTool
```

- [ ] **Step 3: 验证编译通过**

Run: `cd D:/APP/chat && ./gradlew :app:compileDebugKotlin 2>&1 | tail -5`
Expected: BUILD SUCCESSFUL

- [ ] **Step 4: Commit**

```bash
git add app/src/main/java/com/example/chat/infra/cli/tools/FileTool.kt app/src/main/java/com/example/chat/infra/cli/core/registry/LocalToolRegistry.kt
git commit -m "feat: add FileTool for creating text files to app private directory"
```

---

### Task 2: Skill 声明

**Files:**
- Create: `app/src/main/assets/skills/file_manage_agent.md`

- [ ] **Step 1: 创建 skill 文件**

```markdown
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
- fileType 根据文件扩展名自动推断（如 note.md → fileType="md"）
- 文件内容应完整、格式正确

### 错误处理
- 文件名非法时，返回明确提示
- 内容超过 5MB 时，提示用户精简内容
```

- [ ] **Step 2: Commit**

```bash
git add app/src/main/assets/skills/file_manage_agent.md
git commit -m "feat: add file_manage_agent skill declaration"
```

---

### Task 3: ChatUiMessage 扩展 + ToolExecutionCallback

**Files:**
- Modify: `app/src/main/java/com/example/chat/ui/chat/ChatUiState.kt:93-119`
- Modify: `app/src/main/java/com/example/chat/core/response/DefaultResponseGenerator.kt:20-29`

- [ ] **Step 1: 扩展 ChatUiMessage**

修改 `app/src/main/java/com/example/chat/ui/chat/ChatUiState.kt`。

在 `ChatUiMessage` data class 中，在 `mcpAppTtlExpiresAt` 字段（line 118）后添加逗号，然后添加：

```kotlin
    // 文件信息
    val filePath: String? = null,        // 文件本地路径
    val fileName: String? = null,        // 文件名
    val fileType: String? = null,        // 文件类型 (md, json, txt...)
    val fileSize: Long = 0L              // 文件大小（字节）
```

- [ ] **Step 2: 扩展 ToolExecutionCallback**

修改 `app/src/main/java/com/example/chat/core/response/DefaultResponseGenerator.kt`。

在 `ToolExecutionCallback` 接口中，在 `fun onImageGenerated(imagePath: String) {}` （line 28）后添加：

```kotlin
        /** 文件创建完成后即时回调，供 UI 层即时显示文件卡片消息 */
        fun onFileCreated(filePath: String, fileName: String, fileType: String, fileSize: Long) {}
```

- [ ] **Step 3: 验证编译通过**

Run: `cd D:/APP/chat && ./gradlew :app:compileDebugKotlin 2>&1 | tail -5`
Expected: BUILD SUCCESSFUL

- [ ] **Step 4: Commit**

```bash
git add app/src/main/java/com/example/chat/ui/chat/ChatUiState.kt app/src/main/java/com/example/chat/core/response/DefaultResponseGenerator.kt
git commit -m "feat: extend ChatUiMessage with file fields and add onFileCreated callback"
```

---

### Task 4: 回调管道 — ReActChatCoordinator + ChatViewModel

**Files:**
- Modify: `app/src/main/java/com/example/chat/core/chat/ReActChatCoordinator.kt:248-260`
- Modify: `app/src/main/java/com/example/chat/ui/chat/ChatViewModel.kt:419-434`

- [ ] **Step 1: ReActChatCoordinator 检测 createFile 结果**

修改 `app/src/main/java/com/example/chat/core/chat/ReActChatCoordinator.kt`。

在 `onToolResult` 的 wrapped callback 中，找到这段代码（约 line 248）：

```kotlin
                        // 图片生成完成后即时通知 UI
                        if (toolName == "generateImage" && result.isNotBlank() && result != "图片生成失败") {
                            original.onImageGenerated(result)
                        }
```

在其后添加：

```kotlin
                        // 文件创建完成后即时通知 UI
                        if (toolName == "createFile" && result.isNotBlank() && !result.startsWith("错误")) {
                            try {
                                val json = org.json.JSONObject(result)
                                original.onFileCreated(
                                    filePath = json.getString("filePath"),
                                    fileName = json.getString("fileName"),
                                    fileType = json.getString("fileType"),
                                    fileSize = json.getLong("size")
                                )
                            } catch (_: Exception) { }
                        }
```

找到 `override fun onImageGenerated` 转发方法（约 line 258），在其后添加：

```kotlin
                override fun onFileCreated(filePath: String, fileName: String, fileType: String, fileSize: Long) {
                    original.onFileCreated(filePath, fileName, fileType, fileSize)
                }
```

- [ ] **Step 2: ChatViewModel 实现 onFileCreated 回调**

修改 `app/src/main/java/com/example/chat/ui/chat/ChatViewModel.kt`。

找到 `override fun onImageGenerated(imagePath: String)` 回调实现（约 line 419-434），在该方法的闭括号 `}` 后添加：

```kotlin
            override fun onFileCreated(filePath: String, fileName: String, fileType: String, fileSize: Long) {
                Log.d(TAG, "File created: path=$filePath, name=$fileName, type=$fileType, size=$fileSize")
                val fileMessage = ChatUiMessage(
                    id = java.util.UUID.randomUUID().toString(),
                    sender = com.example.chat.core.memory.Sender.BOT,
                    type = "FILE",
                    content = "文件: $fileName",
                    timestamp = System.currentTimeMillis(),
                    filePath = filePath,
                    fileName = fileName,
                    fileType = fileType,
                    fileSize = fileSize
                )
                viewModelScope.launch {
                    orchestrator.saveMessage(fileMessage, sessionId)
                }
            }
```

- [ ] **Step 3: 验证编译通过**

Run: `cd D:/APP/chat && ./gradlew :app:compileDebugKotlin 2>&1 | tail -5`
Expected: BUILD SUCCESSFUL

- [ ] **Step 4: Commit**

```bash
git add app/src/main/java/com/example/chat/core/chat/ReActChatCoordinator.kt app/src/main/java/com/example/chat/ui/chat/ChatViewModel.kt
git commit -m "feat: wire onFileCreated callback through ReActChatCoordinator to ChatViewModel"
```

---

### Task 5: 文件类型图标 drawable（Vector）

**Files:**
- Create: `app/src/main/res/drawable/ic_file_md.xml`
- Create: `app/src/main/res/drawable/ic_file_txt.xml`
- Create: `app/src/main/res/drawable/ic_file_json.xml`
- Create: `app/src/main/res/drawable/ic_file_csv.xml`
- Create: `app/src/main/res/drawable/ic_file_code.xml`
- Create: `app/src/main/res/drawable/ic_file_markup.xml`

- [ ] **Step 1: 创建 ic_file_md.xml（文档图标 — 暖粉灰 #C4A69A）**

```xml
<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="24dp"
    android:height="24dp"
    android:viewportWidth="24"
    android:viewportHeight="24">
    <path
        android:fillColor="#C4A69A"
        android:pathData="M14,2H6C4.9,2 4,2.9 4,4v16c0,1.1 0.9,2 2,2h12c1.1,0 2,-0.9 2,-2V8L14,2zM6,20V4h7v5h5v11H6z" />
    <path
        android:fillColor="#C4A69A"
        android:pathData="M8,14h1.5l1.5,2 1.5,-2H14v5h-1.5v-2.5L11,16.5l-1.5,-2V19H8z" />
</vector>
```

- [ ] **Step 2: 创建 ic_file_txt.xml（文本图标 — 灰绿 #9AB09A）**

```xml
<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="24dp"
    android:height="24dp"
    android:viewportWidth="24"
    android:viewportHeight="24">
    <path
        android:fillColor="#9AB09A"
        android:pathData="M14,2H6C4.9,2 4,2.9 4,4v16c0,1.1 0.9,2 2,2h12c1.1,0 2,-0.9 2,-2V8L14,2zM6,20V4h7v5h5v11H6z" />
    <path
        android:fillColor="#9AB09A"
        android:pathData="M8,12h8v1.5H8zM8,15h5v1.5H8z" />
</vector>
```

- [ ] **Step 3: 创建 ic_file_json.xml（花括号图标 — 灰蓝 #9AA4C4）**

```xml
<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="24dp"
    android:height="24dp"
    android:viewportWidth="24"
    android:viewportHeight="24">
    <path
        android:fillColor="#9AA4C4"
        android:pathData="M14,2H6C4.9,2 4,2.9 4,4v16c0,1.1 0.9,2 2,2h12c1.1,0 2,-0.9 2,-2V8L14,2zM6,20V4h7v5h5v11H6z" />
    <path
        android:fillColor="#9AA4C4"
        android:pathData="M9.5,13.5c0,-0.5 -0.2,-0.8 -0.7,-1L9.5,12c0,-1 -0.5,-1.5 -1.5,-1.5v1c0.4,0 0.5,0.2 0.5,0.5v1c0,0.5 0.3,0.9 0.8,1 -0.5,0.1 -0.8,0.5 -0.8,1v1c0,0.3 -0.1,0.5 -0.5,0.5v1c1,0 1.5,-0.5 1.5,-1.5z" />
    <path
        android:fillColor="#9AA4C4"
        android:pathData="M14.5,12.5c0,0.5 0.2,0.8 0.7,1l-0.7,0.5c0,1 0.5,1.5 1.5,1.5v-1c-0.4,0 -0.5,-0.2 -0.5,-0.5v-1c0,-0.5 -0.3,-0.9 -0.8,-1 0.5,-0.1 0.8,-0.5 0.8,-1v-1c0,-0.3 0.1,-0.5 0.5,-0.5v-1c-1,0 -1.5,0.5 -1.5,1.5z" />
</vector>
```

- [ ] **Step 4: 创建 ic_file_csv.xml（表格图标 — 暖黄灰 #B8B09A）**

```xml
<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="24dp"
    android:height="24dp"
    android:viewportWidth="24"
    android:viewportHeight="24">
    <path
        android:fillColor="#B8B09A"
        android:pathData="M14,2H6C4.9,2 4,2.9 4,4v16c0,1.1 0.9,2 2,2h12c1.1,0 2,-0.9 2,-2V8L14,2zM6,20V4h7v5h5v11H6z" />
    <path
        android:fillColor="#B8B09A"
        android:pathData="M8,12h8v1H8zM8,14.5h8v1H8zM8,17h8v1H8zM11,11v8h1v-8z" />
</vector>
```

- [ ] **Step 5: 创建 ic_file_code.xml（代码图标 — 灰青 #9AB4B8，kt/java/py 共用）**

```xml
<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="24dp"
    android:height="24dp"
    android:viewportWidth="24"
    android:viewportHeight="24">
    <path
        android:fillColor="#9AB4B8"
        android:pathData="M14,2H6C4.9,2 4,2.9 4,4v16c0,1.1 0.9,2 2,2h12c1.1,0 2,-0.9 2,-2V8L14,2zM6,20V4h7v5h5v11H6z" />
    <path
        android:fillColor="#9AB4B8"
        android:pathData="M9.5,17L7,14.5 9.5,12l1,1 -1.5,1.5L10.5,16zM14.5,12L17,14.5 14.5,17l-1,-1 1.5,-1.5L13.5,13z" />
</vector>
```

- [ ] **Step 6: 创建 ic_file_markup.xml（标签图标 — 灰紫 #A49AC4）**

```xml
<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="24dp"
    android:height="24dp"
    android:viewportWidth="24"
    android:viewportHeight="24">
    <path
        android:fillColor="#A49AC4"
        android:pathData="M14,2H6C4.9,2 4,2.9 4,4v16c0,1.1 0.9,2 2,2h12c1.1,0 2,-0.9 2,-2V8L14,2zM6,20V4h7v5h5v11H6z" />
    <path
        android:fillColor="#A49AC4"
        android:pathData="M9,17L7,14.5 9,12l0.8,0.8 -1.3,1.7 1.3,1.7zM15,12l2,2.5 -2,2.5 -0.8,-0.8 1.3,-1.7 -1.3,-1.7zM11,18l1.5,-7h1L12,18z" />
</vector>
```

- [ ] **Step 7: Commit**

```bash
git add app/src/main/res/drawable/ic_file_md.xml app/src/main/res/drawable/ic_file_txt.xml app/src/main/res/drawable/ic_file_json.xml app/src/main/res/drawable/ic_file_csv.xml app/src/main/res/drawable/ic_file_code.xml app/src/main/res/drawable/ic_file_markup.xml
git commit -m "feat: add morandi-colored file type vector icons"
```

---

### Task 6: 文件卡片背景 drawable

**Files:**
- Create: `app/src/main/res/drawable/bg_file_card_md.xml`
- Create: `app/src/main/res/drawable/bg_file_card_txt.xml`
- Create: `app/src/main/res/drawable/bg_file_card_json.xml`
- Create: `app/src/main/res/drawable/bg_file_card_csv.xml`
- Create: `app/src/main/res/drawable/bg_file_card_code.xml`
- Create: `app/src/main/res/drawable/bg_file_card_markup.xml`
- Create: `app/src/main/res/drawable/bg_file_card_default.xml`

- [ ] **Step 1: 创建 bg_file_card_md.xml（暖粉灰 #F2E8E4）**

```xml
<?xml version="1.0" encoding="utf-8"?>
<shape xmlns:android="http://schemas.android.com/apk/res/android"
    android:shape="rectangle">
    <solid android:color="#F2E8E4" />
    <corners android:radius="12dp" />
</shape>
```

- [ ] **Step 2: 创建 bg_file_card_txt.xml（灰绿 #E8EDE4）**

```xml
<?xml version="1.0" encoding="utf-8"?>
<shape xmlns:android="http://schemas.android.com/apk/res/android"
    android:shape="rectangle">
    <solid android:color="#E8EDE4" />
    <corners android:radius="12dp" />
</shape>
```

- [ ] **Step 3: 创建 bg_file_card_json.xml（灰蓝 #E4E8F2）**

```xml
<?xml version="1.0" encoding="utf-8"?>
<shape xmlns:android="http://schemas.android.com/apk/res/android"
    android:shape="rectangle">
    <solid android:color="#E4E8F2" />
    <corners android:radius="12dp" />
</shape>
```

- [ ] **Step 4: 创建 bg_file_card_csv.xml（暖黄灰 #F2F0E4）**

```xml
<?xml version="1.0" encoding="utf-8"?>
<shape xmlns:android="http://schemas.android.com/apk/res/android"
    android:shape="rectangle">
    <solid android:color="#F2F0E4" />
    <corners android:radius="12dp" />
</shape>
```

- [ ] **Step 5: 创建 bg_file_card_code.xml（灰青 #E4F0F2）**

```xml
<?xml version="1.0" encoding="utf-8"?>
<shape xmlns:android="http://schemas.android.com/apk/res/android"
    android:shape="rectangle">
    <solid android:color="#E4F0F2" />
    <corners android:radius="12dp" />
</shape>
```

- [ ] **Step 6: 创建 bg_file_card_markup.xml（灰紫 #E8E4F2）**

```xml
<?xml version="1.0" encoding="utf-8"?>
<shape xmlns:android="http://schemas.android.com/apk/res/android"
    android:shape="rectangle">
    <solid android:color="#E8E4F2" />
    <corners android:radius="12dp" />
</shape>
```

- [ ] **Step 7: 创建 bg_file_card_default.xml（中性灰 #EBEBEB）**

```xml
<?xml version="1.0" encoding="utf-8"?>
<shape xmlns:android="http://schemas.android.com/apk/res/android"
    android:shape="rectangle">
    <solid android:color="#EBEBEB" />
    <corners android:radius="12dp" />
</shape>
```

- [ ] **Step 8: Commit**

```bash
git add app/src/main/res/drawable/bg_file_card_*.xml
git commit -m "feat: add morandi-colored file card background drawables"
```

---

### Task 7: 文件卡片布局 + ViewHolder

**Files:**
- Create: `app/src/main/res/layout/item_message_file.xml`
- Create: `app/src/main/java/com/example/chat/ui/chat/adapter/FileMessageViewHolder.kt`

- [ ] **Step 1: 创建 item_message_file.xml**

```xml
<?xml version="1.0" encoding="utf-8"?>
<androidx.constraintlayout.widget.ConstraintLayout xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:app="http://schemas.android.com/apk/res-auto"
    xmlns:tools="http://schemas.android.com/tools"
    android:layout_width="match_parent"
    android:layout_height="wrap_content"
    android:paddingHorizontal="8dp"
    android:paddingVertical="4dp">

    <!-- 时间戳 -->
    <TextView
        android:id="@+id/textTime"
        android:layout_width="wrap_content"
        android:layout_height="wrap_content"
        android:layout_marginBottom="4dp"
        android:background="@drawable/bg_timestamp"
        android:fontFamily="sans-serif-medium"
        android:paddingHorizontal="12dp"
        android:paddingVertical="4dp"
        android:textColor="#819387"
        android:textSize="11sp"
        android:visibility="gone"
        app:layout_constraintEnd_toEndOf="parent"
        app:layout_constraintStart_toStartOf="parent"
        app:layout_constraintTop_toTopOf="parent"
        tools:text="12:34"
        tools:visibility="visible" />

    <!-- 头像 -->
    <FrameLayout
        android:id="@+id/avatarContainer"
        android:layout_width="44dp"
        android:layout_height="44dp"
        android:layout_marginTop="4dp"
        android:background="@drawable/miku_avatar_modern"
        app:layout_constraintStart_toStartOf="parent"
        app:layout_constraintTop_toBottomOf="@id/textTime">

        <ImageView
            android:id="@+id/imageAvatar"
            android:layout_width="40dp"
            android:layout_height="40dp"
            android:layout_gravity="center"
            android:scaleType="centerCrop"
            android:src="@drawable/icon"
            tools:ignore="ContentDescription" />
    </FrameLayout>

    <!-- 文件卡片 -->
    <LinearLayout
        android:id="@+id/fileCard"
        android:layout_width="wrap_content"
        android:layout_height="wrap_content"
        android:layout_marginStart="6dp"
        android:layout_marginTop="4dp"
        android:background="@drawable/bg_file_card_default"
        android:gravity="center_vertical"
        android:minWidth="200dp"
        android:orientation="horizontal"
        android:padding="12dp"
        app:layout_constraintEnd_toEndOf="parent"
        app:layout_constraintHorizontal_bias="0"
        app:layout_constraintStart_toEndOf="@id/avatarContainer"
        app:layout_constraintTop_toBottomOf="@id/textTime"
        app:layout_constraintWidth_max="280dp">

        <!-- 文件类型图标 -->
        <ImageView
            android:id="@+id/imageFileIcon"
            android:layout_width="36dp"
            android:layout_height="36dp"
            android:src="@drawable/ic_file"
            tools:ignore="ContentDescription" />

        <!-- 文件信息 -->
        <LinearLayout
            android:layout_width="0dp"
            android:layout_height="wrap_content"
            android:layout_marginStart="10dp"
            android:layout_weight="1"
            android:orientation="vertical">

            <TextView
                android:id="@+id/textFileName"
                android:layout_width="wrap_content"
                android:layout_height="wrap_content"
                android:ellipsize="middle"
                android:fontFamily="sans-serif-medium"
                android:maxLines="1"
                android:textColor="#4A4A4A"
                android:textSize="14sp"
                tools:text="note.md" />

            <TextView
                android:id="@+id/textFileInfo"
                android:layout_width="wrap_content"
                android:layout_height="wrap_content"
                android:layout_marginTop="2dp"
                android:textColor="#8A8A8A"
                android:textSize="12sp"
                tools:text="1.2 KB · MD" />
        </LinearLayout>

    </LinearLayout>

</androidx.constraintlayout.widget.ConstraintLayout>
```

- [ ] **Step 2: 创建 FileMessageViewHolder.kt**

```kotlin
package com.example.chat.ui.chat.adapter

import android.view.View
import androidx.recyclerview.widget.RecyclerView
import coil.load
import coil.transform.CircleCropTransformation
import com.example.chat.R
import com.example.chat.databinding.ItemMessageFileBinding
import com.example.chat.ui.chat.ChatUiMessage
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class FileMessageViewHolder(
    private val binding: ItemMessageFileBinding,
    private val onFileClick: ((String, String, String) -> Unit)?,   // filePath, fileName, fileType
    private val onFileLongPress: ((String, String, String) -> Unit)? // filePath, fileName, fileType
) : RecyclerView.ViewHolder(binding.root) {

    fun bind(message: ChatUiMessage, showTimestamp: Boolean, botAvatarPath: String?) {
        // 时间戳
        if (showTimestamp) {
            binding.textTime.visibility = View.VISIBLE
            binding.textTime.text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(message.timestamp))
        } else {
            binding.textTime.visibility = View.GONE
        }

        // 头像
        if (!botAvatarPath.isNullOrBlank() && File(botAvatarPath).exists()) {
            binding.imageAvatar.load(File(botAvatarPath)) {
                transformations(CircleCropTransformation())
            }
        }

        val fileType = message.fileType?.lowercase() ?: "txt"
        val fileName = message.fileName ?: "file"
        val filePath = message.filePath ?: ""

        // 文件名
        binding.textFileName.text = fileName

        // 文件信息（大小 + 类型）
        binding.textFileInfo.text = "${formatFileSize(message.fileSize)} · ${fileType.uppercase()}"

        // 根据文件类型设置图标和背景色
        val (iconRes, bgRes) = getFileTypeVisuals(fileType)
        binding.imageFileIcon.setImageResource(iconRes)
        binding.fileCard.setBackgroundResource(bgRes)

        // 点击 → 预览
        binding.fileCard.setOnClickListener {
            onFileClick?.invoke(filePath, fileName, fileType)
        }

        // 长按 → 分享
        binding.fileCard.setOnLongClickListener {
            onFileLongPress?.invoke(filePath, fileName, fileType)
            true
        }
    }

    companion object {
        fun getFileTypeVisuals(fileType: String): Pair<Int, Int> {
            return when (fileType.lowercase()) {
                "md", "markdown" -> R.drawable.ic_file_md to R.drawable.bg_file_card_md
                "txt", "text" -> R.drawable.ic_file_txt to R.drawable.bg_file_card_txt
                "json" -> R.drawable.ic_file_json to R.drawable.bg_file_card_json
                "csv" -> R.drawable.ic_file_csv to R.drawable.bg_file_card_csv
                "xml", "html", "htm" -> R.drawable.ic_file_markup to R.drawable.bg_file_card_markup
                "kt", "java", "py", "js", "ts", "c", "cpp", "go", "rs", "swift" ->
                    R.drawable.ic_file_code to R.drawable.bg_file_card_code
                else -> R.drawable.ic_file to R.drawable.bg_file_card_default
            }
        }

        fun formatFileSize(bytes: Long): String {
            return when {
                bytes < 1024 -> "$bytes B"
                bytes < 1024 * 1024 -> "${bytes / 1024} KB"
                else -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
            }
        }
    }
}
```

- [ ] **Step 3: 验证编译通过**

Run: `cd D:/APP/chat && ./gradlew :app:compileDebugKotlin 2>&1 | tail -5`
Expected: BUILD SUCCESSFUL

- [ ] **Step 4: Commit**

```bash
git add app/src/main/res/layout/item_message_file.xml app/src/main/java/com/example/chat/ui/chat/adapter/FileMessageViewHolder.kt
git commit -m "feat: add FileMessageViewHolder with morandi card layout"
```

---

### Task 8: ChatMessageAdapter 集成

**Files:**
- Modify: `app/src/main/java/com/example/chat/ui/chat/adapter/ChatMessageAdapter.kt:1-36,109-228`

- [ ] **Step 1: 添加 import**

在文件顶部 import 区域添加：

```kotlin
import com.example.chat.databinding.ItemMessageFileBinding
```

- [ ] **Step 2: 添加构造参数**

在 `ChatMessageAdapter` 构造函数中，在 `onMCPAppTtlRenew` 参数（line 35）后添加：

```kotlin
    private val onFileClick: ((String, String, String) -> Unit)? = null,       // filePath, fileName, fileType
    private val onFileLongPress: ((String, String, String) -> Unit)? = null    // filePath, fileName, fileType
```

- [ ] **Step 3: 添加 VIEW_TYPE 常量**

在 `companion object` 中，在 `VIEW_TYPE_MCP_APP = 8` （line 118）后添加：

```kotlin
        private const val VIEW_TYPE_FILE = 9  // 文件消息
```

- [ ] **Step 4: 修改 getItemViewType**

在 `getItemViewType` 方法中，在 `message.type == "MCP_APP" -> VIEW_TYPE_MCP_APP` （line 129）后添加：

```kotlin
            message.type == "FILE" -> VIEW_TYPE_FILE
```

- [ ] **Step 5: 修改 onCreateViewHolder**

在 `onCreateViewHolder` 方法中，在 `VIEW_TYPE_MCP_APP -> { ... }` 分支（line 196-203）后添加：

```kotlin
            VIEW_TYPE_FILE -> {
                val binding = ItemMessageFileBinding.inflate(
                    LayoutInflater.from(parent.context),
                    parent,
                    false
                )
                FileMessageViewHolder(binding, onFileClick, onFileLongPress)
            }
```

- [ ] **Step 6: 修改 onBindViewHolder**

在 `onBindViewHolder` 方法中（无 payloads 的版本），在 `is MCPAppMessageViewHolder ->` 行（line 226）后添加：

```kotlin
            is FileMessageViewHolder -> holder.bind(message, showTimestamp, botAvatarPath)
```

- [ ] **Step 7: 验证编译通过**

Run: `cd D:/APP/chat && ./gradlew :app:compileDebugKotlin 2>&1 | tail -5`
Expected: BUILD SUCCESSFUL

- [ ] **Step 8: Commit**

```bash
git add app/src/main/java/com/example/chat/ui/chat/adapter/ChatMessageAdapter.kt
git commit -m "feat: integrate FileMessageViewHolder into ChatMessageAdapter"
```

---

### Task 9: WebView 预览模板（assets）

**Files:**
- Create: `app/src/main/assets/file_preview/preview.html`
- Create: `app/src/main/assets/file_preview/marked.min.js` (从 CDN 下载)
- Create: `app/src/main/assets/file_preview/highlight.min.js` (从 CDN 下载)
- Create: `app/src/main/assets/file_preview/highlight.css`

- [ ] **Step 1: 下载 marked.min.js**

Run: `mkdir -p D:/APP/chat/app/src/main/assets/file_preview && curl -L -o D:/APP/chat/app/src/main/assets/file_preview/marked.min.js https://cdn.jsdelivr.net/npm/marked@12.0.0/marked.min.js`

如果 curl 失败，手动从 https://cdn.jsdelivr.net/npm/marked/marked.min.js 下载到 `app/src/main/assets/file_preview/marked.min.js`

- [ ] **Step 2: 下载 highlight.min.js**

Run: `curl -L -o D:/APP/chat/app/src/main/assets/file_preview/highlight.min.js https://cdn.jsdelivr.net/gh/highlightjs/cdn-release/build/highlight.min.js`

如果 curl 失败，手动从同一 URL 下载

- [ ] **Step 3: 创建莫兰迪风格 highlight.css**

```css
/* 莫兰迪风格代码高亮主题 */
.hljs {
    background: #F5F2EF;
    color: #4A4A4A;
    padding: 16px;
    border-radius: 8px;
    overflow-x: auto;
    font-size: 13px;
    line-height: 1.6;
}
.hljs-keyword { color: #A49AC4; font-weight: 500; }
.hljs-string { color: #9AB09A; }
.hljs-number { color: #C4A69A; }
.hljs-comment { color: #B0B0B0; font-style: italic; }
.hljs-function { color: #9AA4C4; }
.hljs-title { color: #9AB4B8; }
.hljs-params { color: #B8B09A; }
.hljs-built_in { color: #A49AC4; }
.hljs-literal { color: #C4A69A; }
.hljs-type { color: #9AB4B8; }
.hljs-attr { color: #B0A49A; }
.hljs-selector-tag { color: #A49AC4; }
.hljs-selector-class { color: #9AB09A; }
.hljs-selector-id { color: #C4A69A; }
.hljs-meta { color: #B8B09A; }
.hljs-tag { color: #A49AC4; }
.hljs-name { color: #9AA4C4; }
.hljs-attribute { color: #9AB09A; }
```

- [ ] **Step 4: 创建 preview.html**

```html
<!DOCTYPE html>
<html>
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=3.0">
<script src="file:///android_asset/file_preview/marked.min.js"></script>
<script src="file:///android_asset/file_preview/highlight.min.js"></script>
<link rel="stylesheet" href="file:///android_asset/file_preview/highlight.css">
<style>
* { margin: 0; padding: 0; box-sizing: border-box; }
body {
    font-family: -apple-system, 'Noto Sans SC', sans-serif;
    color: #4A4A4A;
    background: #FAFAFA;
    padding: 16px;
    line-height: 1.7;
    font-size: 14px;
    word-wrap: break-word;
}
h1, h2, h3, h4 { color: #3A3A3A; margin: 16px 0 8px; }
h1 { font-size: 22px; border-bottom: 1px solid #E0DCD8; padding-bottom: 8px; }
h2 { font-size: 18px; }
h3 { font-size: 16px; }
p { margin: 8px 0; }
code {
    background: #F0EDE9;
    padding: 2px 6px;
    border-radius: 4px;
    font-size: 13px;
    font-family: 'JetBrains Mono', 'Fira Code', monospace;
}
pre { margin: 12px 0; }
pre code { display: block; padding: 16px; background: #F5F2EF; border-radius: 8px; overflow-x: auto; }
blockquote {
    border-left: 3px solid #C4A69A;
    padding: 8px 16px;
    margin: 12px 0;
    background: #F9F6F3;
    color: #6A6A6A;
}
ul, ol { padding-left: 24px; margin: 8px 0; }
li { margin: 4px 0; }
table { border-collapse: collapse; width: 100%; margin: 12px 0; }
th, td { border: 1px solid #DDD8D3; padding: 8px 12px; text-align: left; font-size: 13px; }
th { background: #F2EDE8; font-weight: 500; }
a { color: #9AA4C4; text-decoration: none; }
hr { border: none; border-top: 1px solid #E0DCD8; margin: 16px 0; }
img { max-width: 100%; border-radius: 8px; }
.plain-text {
    font-family: 'JetBrains Mono', 'Fira Code', monospace;
    font-size: 13px;
    line-height: 1.6;
    white-space: pre-wrap;
    word-break: break-all;
    background: #F5F2EF;
    padding: 16px;
    border-radius: 8px;
}
</style>
</head>
<body>
<div id="content"></div>
<script>
function renderContent(content, fileType) {
    var el = document.getElementById('content');
    switch (fileType) {
        case 'md':
        case 'markdown':
            el.innerHTML = marked.parse(content);
            el.querySelectorAll('pre code').forEach(function(block) {
                hljs.highlightElement(block);
            });
            break;
        case 'json':
            try {
                var formatted = JSON.stringify(JSON.parse(content), null, 2);
                el.innerHTML = '<pre><code class="language-json">' + escapeHtml(formatted) + '</code></pre>';
            } catch(e) {
                el.innerHTML = '<pre><code class="language-json">' + escapeHtml(content) + '</code></pre>';
            }
            el.querySelectorAll('pre code').forEach(function(block) {
                hljs.highlightElement(block);
            });
            break;
        case 'txt':
        case 'csv':
        case 'text':
            el.innerHTML = '<div class="plain-text">' + escapeHtml(content) + '</div>';
            break;
        default:
            var langMap = {
                'kt': 'kotlin', 'java': 'java', 'py': 'python',
                'js': 'javascript', 'ts': 'typescript', 'xml': 'xml',
                'html': 'html', 'htm': 'html', 'css': 'css',
                'c': 'c', 'cpp': 'cpp', 'go': 'go', 'rs': 'rust',
                'swift': 'swift', 'sh': 'bash', 'yaml': 'yaml', 'yml': 'yaml'
            };
            var lang = langMap[fileType] || '';
            var langClass = lang ? 'language-' + lang : '';
            el.innerHTML = '<pre><code class="' + langClass + '">' + escapeHtml(content) + '</code></pre>';
            el.querySelectorAll('pre code').forEach(function(block) {
                hljs.highlightElement(block);
            });
            break;
    }
}

function escapeHtml(text) {
    var div = document.createElement('div');
    div.textContent = text;
    return div.innerHTML;
}
</script>
</body>
</html>
```

- [ ] **Step 5: Commit**

```bash
git add app/src/main/assets/file_preview/
git commit -m "feat: add WebView preview template with marked.js and highlight.js"
```

---

### Task 10: 文件预览弹窗 + 分享（ChatActivity）

**Files:**
- Create: `app/src/main/res/layout/dialog_file_preview.xml`
- Modify: `app/src/main/res/values/themes.xml:97`
- Modify: `app/src/main/java/com/example/chat/ui/chat/ChatActivity.kt:179-204,1199`

- [ ] **Step 1: 创建 dialog_file_preview.xml**

```xml
<?xml version="1.0" encoding="utf-8"?>
<LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
    android:id="@+id/filePreviewRoot"
    android:layout_width="match_parent"
    android:layout_height="match_parent"
    android:background="#FAFAFA"
    android:orientation="vertical">

    <!-- 顶部栏 -->
    <LinearLayout
        android:layout_width="match_parent"
        android:layout_height="48dp"
        android:background="#F2EDE8"
        android:gravity="center_vertical"
        android:orientation="horizontal"
        android:paddingHorizontal="16dp">

        <TextView
            android:id="@+id/textPreviewFileName"
            android:layout_width="0dp"
            android:layout_height="wrap_content"
            android:layout_weight="1"
            android:ellipsize="middle"
            android:fontFamily="sans-serif-medium"
            android:maxLines="1"
            android:textColor="#4A4A4A"
            android:textSize="15sp" />

        <ImageButton
            android:id="@+id/btnClosePreview"
            android:layout_width="32dp"
            android:layout_height="32dp"
            android:background="?attr/selectableItemBackgroundBorderless"
            android:contentDescription="关闭"
            android:src="@drawable/ic_close"
            android:padding="4dp" />
    </LinearLayout>

    <View
        android:layout_width="match_parent"
        android:layout_height="0.5dp"
        android:background="#E0DCD8" />

    <!-- WebView -->
    <WebView
        android:id="@+id/webViewPreview"
        android:layout_width="match_parent"
        android:layout_height="match_parent" />

</LinearLayout>
```

- [ ] **Step 2: 添加 FilePreviewDialog 主题**

修改 `app/src/main/res/values/themes.xml`。在 `ImagePreviewDialog` style 定义（line 89-97）后添加：

```xml
    <!-- 文件预览 Dialog 主题 -->
    <style name="FilePreviewDialog" parent="Theme.Material3.Light.Dialog">
        <item name="android:windowBackground">@android:color/transparent</item>
        <item name="android:windowNoTitle">true</item>
        <item name="android:windowIsFloating">false</item>
        <item name="android:windowContentOverlay">@null</item>
        <item name="android:backgroundDimEnabled">true</item>
        <item name="android:colorBackgroundCacheHint">@null</item>
        <item name="android:windowAnimationStyle">@style/ImagePreviewDialogAnimation</item>
    </style>
```

- [ ] **Step 3: 修改 ChatActivity — adapter 添加回调**

修改 `app/src/main/java/com/example/chat/ui/chat/ChatActivity.kt`。

在 adapter 构造中（约 line 179），在 `onMCPAppTtlRenew = { messageId -> ... }` 参数后添加逗号，然后添加：

```kotlin
            onFileClick = { filePath, fileName, fileType ->
                showFilePreviewDialog(filePath, fileName, fileType)
            },
            onFileLongPress = { filePath, fileName, fileType ->
                shareFile(filePath, fileName, fileType)
            }
```

- [ ] **Step 4: 添加 showFilePreviewDialog 和 shareFile 方法**

在 `showImagePreviewDialog` 方法（line 1199-1227）后添加：

```kotlin
    private fun showFilePreviewDialog(filePath: String, fileName: String, fileType: String) {
        val file = java.io.File(filePath)
        if (!file.exists()) {
            com.google.android.material.snackbar.Snackbar.make(binding.root, "文件不存在", com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            return
        }

        val content = file.readText(Charsets.UTF_8)
        val dialog = android.app.Dialog(this, R.style.FilePreviewDialog)
        dialog.setContentView(R.layout.dialog_file_preview)
        dialog.setCancelable(true)

        val textFileName = dialog.findViewById<android.widget.TextView>(R.id.textPreviewFileName)
        val btnClose = dialog.findViewById<android.widget.ImageButton>(R.id.btnClosePreview)
        val webView = dialog.findViewById<android.webkit.WebView>(R.id.webViewPreview)

        textFileName.text = fileName
        btnClose.setOnClickListener { dialog.dismiss() }

        // 配置 WebView
        webView.settings.apply {
            javaScriptEnabled = true
            allowFileAccess = true
            defaultTextEncodingName = "UTF-8"
        }

        // 加载预览模板
        webView.loadUrl("file:///android_asset/file_preview/preview.html")
        webView.webViewClient = object : android.webkit.WebViewClient() {
            override fun onPageFinished(view: android.webkit.WebView?, url: String?) {
                // 转义内容中的特殊字符
                val escaped = content
                    .replace("\\", "\\\\")
                    .replace("\"", "\\\"")
                    .replace("\n", "\\n")
                    .replace("\r", "\\r")
                    .replace("\t", "\\t")
                webView.evaluateJavascript("renderContent(\"$escaped\", \"$fileType\")", null)
            }
        }

        dialog.window?.setDimAmount(0.85f)
        dialog.show()
        dialog.window?.setLayout(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            android.view.ViewGroup.LayoutParams.MATCH_PARENT
        )
    }

    private fun shareFile(filePath: String, fileName: String, fileType: String) {
        val file = java.io.File(filePath)
        if (!file.exists()) {
            com.google.android.material.snackbar.Snackbar.make(binding.root, "文件不存在", com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
            return
        }

        val uri = androidx.core.content.FileProvider.getUriForFile(
            this, "${packageName}.fileprovider", file
        )
        val mimeType = when (fileType.lowercase()) {
            "json" -> "application/json"
            "xml" -> "application/xml"
            "html", "htm" -> "text/html"
            "csv" -> "text/csv"
            "md", "markdown" -> "text/markdown"
            else -> "text/plain"
        }
        val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(android.content.Intent.EXTRA_STREAM, uri)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(android.content.Intent.createChooser(intent, "分享文件"))
    }
```

- [ ] **Step 5: 验证编译通过**

Run: `cd D:/APP/chat && ./gradlew :app:compileDebugKotlin 2>&1 | tail -5`
Expected: BUILD SUCCESSFUL

- [ ] **Step 6: Commit**

```bash
git add app/src/main/res/layout/dialog_file_preview.xml app/src/main/res/values/themes.xml app/src/main/java/com/example/chat/ui/chat/ChatActivity.kt
git commit -m "feat: add file preview dialog with WebView and share via FileProvider"
```

---

### Task 11: 端到端验证

- [ ] **Step 1: 完整构建验证**

Run: `cd D:/APP/chat && ./gradlew :app:assembleDebug 2>&1 | tail -10`
Expected: BUILD SUCCESSFUL

- [ ] **Step 2: 手动测试清单**

在设备上安装 debug APK 后验证：
1. 对话中输入"帮我创建一个 Markdown 笔记"
2. Agent 应调用 FileTool.createFile，返回文件元信息
3. 聊天界面应出现莫兰迪色系文件卡片（暖粉灰背景 + MD 图标）
4. 点击卡片 → 弹出全屏 WebView 预览，Markdown 正确渲染
5. 长按卡片 → 弹出系统分享菜单
6. 测试其他格式：JSON（格式化+高亮）、TXT（等宽字体）、代码文件（语法高亮）

- [ ] **Step 3: Final commit（如有修复）**

```bash
git add -A
git commit -m "fix: address integration issues found during testing"
```
