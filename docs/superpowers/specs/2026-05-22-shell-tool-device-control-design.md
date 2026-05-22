# ShellTool + 设备控制 Skill 设计文档

## 概述

通过 Shizuku 实现 Shell 命令执行能力，并结合现有的截图/视觉识别工具，通过 Skill 驱动 ReActAgent 完成设备控制任务（打开应用、搜索、点击等）。

## 架构决策

- **ShellTool** 作为普通 LocalTool 注册，与 ScreenshotTool、VisionTool 同级
- **不新建 DeviceControlAgent 类**，复用现有 ReActAgent
- 通过 `assets/skills/device_control.md` 定义设备控制的 ReAct 执行流程
- ReActAgent 的 Planner 加载 Skill 后自动按"截图→识别→操作→验证"循环执行

## 模块设计

### 1. ShellTool

**位置**: `infra/localtool/tools/ShellTool.kt`

**依赖**: Shizuku API (`dev.rikka.shizuku:api` + `dev.rikka.shizuku:provider`)

#### 安全机制

**黑名单（永久禁用）**:
```kotlin
private val BASE_BLOCKED_COMMANDS = listOf(
    "rm -rf", "rm -r /", "format", "mkfs",
    "dd if=", "reboot", "shutdown",
    "> /dev", "chmod 777 /"
)
```

**白名单（直接执行）**:
```kotlin
private val ALLOWED_PREFIXES = listOf(
    "input ",    // 输入操作（tap, swipe, text, keyevent）
    "am ",       // Activity Manager
    "pm ",       // Package Manager
    "wm ",       // Window Manager
    "screencap ", // 截图
    "monkey ",   // 启动应用
    "dumpsys ",  // 系统信息
    "getprop ",  // 系统属性
    "settings ", // 系统设置
    "content ",  // Content Provider
    "cmd ",      // 通用命令
    "ls ",       // 文件列表
    "cat ",      // 读文件
    "echo "      // 输出
)
```

**安全流程**:
```
命令输入
  → 黑名单检查（命中 → 直接拒绝，返回错误）
  → 白名单检查（命中 → 直接通过 Shizuku 执行）
  → 未命中 → 返回 PendingAuthorization → 用户弹窗确认后执行
```

#### 对外方法

```kotlin
class ShellTool(private val context: Context) {

    // 通用命令执行（非白名单命令触发授权）
    @DangerousOp(DangerousOperation.EXECUTE_SHELL)
    suspend fun executeCommand(
        @ToolParam("command") command: String
    ): String

    // 便捷方法（白名单内，无需授权）
    suspend fun tap(
        @ToolParam("x") x: Int,
        @ToolParam("y") y: Int
    ): String

    suspend fun swipe(
        @ToolParam("x1") x1: Int,
        @ToolParam("y1") y1: Int,
        @ToolParam("x2") x2: Int,
        @ToolParam("y2") y2: Int,
        @ToolParam("duration", defaultValue = "300") duration: Int
    ): String

    suspend fun inputText(
        @ToolParam("text") text: String
    ): String

    suspend fun keyEvent(
        @ToolParam("keyCode") keyCode: Int
    ): String

    suspend fun startActivity(
        @ToolParam("component") component: String
    ): String

    suspend fun longPress(
        @ToolParam("x") x: Int,
        @ToolParam("y") y: Int,
        @ToolParam("duration", defaultValue = "1000") duration: Int
    ): String
}
```

#### Shizuku 集成

```kotlin
private suspend fun executeViaShizuku(command: String): String =
    withContext(Dispatchers.IO) {
        // 1. 检查 Shizuku 是否可用 + 已授权
        // 2. 通过 Shizuku.newProcess(arrayOf("sh", "-c", command), null, null) 执行
        // 3. 读取 stdout/stderr，返回结果
        // 4. 超时控制（默认 10s）
    }
```

### 2. DangerousOperation 扩展

**位置**: `infra/localtool/anno/DangerousOp.kt`

```kotlin
enum class DangerousOperation {
    UNINSTALL_APP,
    LAUNCH_APP,
    OPEN_APP_SETTINGS,
    INSTALL_APP,
    QUERY_APP_INFO,
    EXECUTE_SHELL        // 新增
}
```

同步更新 `DANGEROUS_METHODS` 映射：
```kotlin
"executeCommand" to DangerousOperation.EXECUTE_SHELL
```

### 3. SecurityValidator 扩展

**位置**: `infra/localtool/security/SecurityValidator.kt`

新增方法：
```kotlin
fun validateShellCommand(command: String): ValidationResult {
    // 1. 空命令检查
    // 2. 黑名单检查 → isValid=false, errorMessage="命令被禁止"
    // 3. 白名单检查 → isValid=true
    // 4. 其他 → isValid=true, warningMessage="需要用户授权"
}
```

### 4. 注册集成

**LocalToolRegistry**: 新增 `ShellTool` 注册
```kotlin
register("ShellTool", ShellTool(context))
```

**LocalToolCenter**: 新增方法名→工具类映射
```kotlin
"executeCommand" -> "ShellTool"
"tap" -> "ShellTool"
"swipe" -> "ShellTool"
"inputText" -> "ShellTool"
"keyEvent" -> "ShellTool"
"startActivity" -> "ShellTool"  // 注意与 AppTool.launchApp 区分
"longPress" -> "ShellTool"
```

**device_control_tools.json**: 新增工具定义供 LLM 理解参数格式

### 5. Skill 定义

**位置**: `assets/skills/device_control.md`

```markdown
# 设备控制技能

你是一个设备控制智能体，通过"截图→识别→操作→验证"循环控制 Android 设备完成用户任务。

## 可用工具

- captureScreen: 截取当前屏幕，返回图片路径
- analyzeImage: 分析截图，识别 UI 元素及其坐标位置
- tap(x, y): 点击屏幕指定坐标
- longPress(x, y, duration): 长按
- swipe(x1, y1, x2, y2, duration): 滑动
- inputText(text): 输入文本（需先点击输入框获取焦点）
- keyEvent(keyCode): 按键事件（如 BACK=4, HOME=3, ENTER=66）
- startActivity(component): 启动 Activity

## 执行流程

### 第一步：理解意图
分析用户请求，确定操作目标（打开哪个应用、搜索什么内容、点击什么按钮）。

### 第二步：截图观察
调用 captureScreen 获取当前屏幕截图。

### 第三步：识别分析
调用 analyzeImage 分析截图，明确要求识别：
- 目标按钮/输入框/图标的屏幕坐标 (x, y)
- 当前页面状态（是否已在目标应用、是否有弹窗遮挡）

Prompt 示例："请识别屏幕上所有可交互元素的位置坐标，特别是[目标元素描述]"

### 第四步：执行操作
根据识别结果调用对应工具：
- 点击按钮 → tap(x, y)
- 输入文本 → 先 tap 输入框，再 inputText(text)
- 滑动列表 → swipe(x1, y1, x2, y2, duration)
- 返回 → keyEvent(4)

### 第五步：验证结果
再次调用 captureScreen + analyzeImage 确认操作是否生效。

### 第六步：循环或结束
- 未达目标 → 回到第二步继续
- 已完成 → 汇报结果给用户

## 安全约束

1. 禁止执行任何破坏性 Shell 命令
2. 每次操作后必须截图验证
3. 最大循环次数：10 次，超过则汇报当前状态并停止
4. 遇到权限弹窗或系统确认框时，暂停并询问用户
5. 不主动进行支付、删除、卸载等不可逆操作

## 常见场景

### 打开应用并搜索
1. startActivity 启动目标应用
2. 截图确认应用已打开
3. 识别搜索框位置 → tap → inputText → keyEvent(66) 回车
4. 截图确认搜索结果

### 导航到指定页面
1. 截图识别当前页面
2. 识别目标入口 → tap
3. 等待页面加载 → 截图验证
4. 重复直到到达目标页面
```

## 依赖变更

**build.gradle (app)**:
```groovy
implementation 'dev.rikka.shizuku:api:13.1.5'
implementation 'dev.rikka.shizuku:provider:13.1.5'
```

**AndroidManifest.xml**:
```xml
<provider
    android:name="rikka.shizuku.ShizukuProvider"
    android:authorities="${applicationId}.shizuku"
    android:multiprocess="false"
    android:enabled="true"
    android:exported="true"
    android:permission="android.permission.INTERACT_ACROSS_USERS_FULL" />
```

## 修改文件清单

| 文件 | 操作 | 说明 |
|------|------|------|
| `build.gradle` (app) | 修改 | 添加 Shizuku 依赖 |
| `AndroidManifest.xml` | 修改 | 添加 ShizukuProvider |
| `anno/DangerousOp.kt` | 修改 | 新增 EXECUTE_SHELL 枚举值 |
| `tools/ShellTool.kt` | **新建** | Shell 执行工具 |
| `security/SecurityValidator.kt` | 修改 | 新增 validateShellCommand |
| `core/registry/LocalToolRegistry.kt` | 修改 | 注册 ShellTool |
| `core/LocalToolCenter.kt` | 修改 | 添加方法名映射 |
| `assets/prompts/device_control_tools.json` | **新建** | ShellTool 方法的 JSON 定义 |
| `assets/skills/device_control.md` | **新建** | 设备控制 Skill |
| `security/ToolAuthorization.kt` | 修改 | 添加 EXECUTE_SHELL 的弹窗描述 |
