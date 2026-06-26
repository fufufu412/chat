# 脚本执行结果注入上下文流程说明

本文说明当前架构下,`executeScript` 执行 Python/Shell 脚本后,脚本输出如何从 Termux 回到 Android,再被转换成 LLM 可见的 observation,并进入 ReAct 上下文。

## 总览

完整链路如下:

```text
LLM tool_call: executeScript(skillId, script, args)
  ↓
ReactRunner
  ↓ ToolDispatcher.dispatch(...)
ToolExecutor.execute(...)
  ↓
LocalToolCenter.callByMethodNameSuspend("executeScript", args)
  ↓
TermuxTool.executeScript(skillId, script, args)
  ↓
TermuxExecutor.execute(command, workDir)
  ↓
Termux RunCommandService 执行脚本
  ↓ stdout/stderr/exitCode 回调
TermuxTool.formatOutcome(outcome)
  ↓ String
ToolExecutor 包装为 ToolExecuteResult(text=String)
  ↓
ReactRunner 收到 ToolExecuteResult
  ↓
ObservationEnricher.enrich(...)
  ↓
sanitizeObservation(...)
  ↓
appendToolResponse(role="tool", content=observation, toolCallId=...)
  ↓
下一轮 LLM messages 中携带 tool observation
```

---

## 1. LLM 发起脚本调用

LLM 通过工具调用形式请求执行脚本:

```text
executeScript(
  skillId="weather",
  script="weather.py",
  args="31.23 121.47 --hours 24"
)
```

工具定义由 `ReactRunner.buildToolDefinitions()` 动态生成。当某个 skill 被 `load_skill` 激活后,`executeScript` 的 schema 会被增强,限制 `skillId` 和 `script` 从当前已知列表中选择。

相关位置:

- `ReactRunner.buildToolDefinitions(...)`
- `TermuxTool.executeScript(...)`

---

## 2. `TermuxTool.executeScript` 如何运行脚本

`TermuxTool.executeScript` 是脚本执行入口。核心流程:

### 2.1 校验 skillId 和 script

先做运行时校验,防止 LLM 幻觉不存在的 skill/script:

1. `skillId` 必须存在于 `AgentSkillLoader.loadAvailableSkillEntries()`
2. `script` 必须在对应 skill 的 `scripts` 列表里
3. 脚本路径必须在 `filesDir/skills/{skillId}/scripts/` 下,防止路径穿越

若失败,直接返回 `错误: ...` 字符串。

### 2.2 读取 Android 端脚本

脚本源文件在 Android 端:

```text
context.filesDir/skills/{skillId}/scripts/{script}
```

这些文件由 `AgentSkillLoader.extractScripts()` 从 APK assets 提取。

### 2.3 同步脚本到 Termux

Termux 端目标路径:

```text
/data/data/com.termux/files/home/.chatapp_skills/{skillId}/{script}
```

同步方式:

```bash
echo '<base64>' | base64 -d > '<termuxScriptPath>'
```

同步前通过 `TermuxExecutor.isScriptUpToDate(termuxPath, bytes)` 做内存 hash 缓存判断,避免重复传输。

### 2.4 同步共享 Python helper

当前架构提供统一输出 helper:

```python
from output import emit, emit_error
```

脚本作者不需要手写 `sys.path.insert`。

执行器会把 APK 内共享库:

```text
assets/skills/lib/output.py
```

同步到 Termux:

```text
/data/data/com.termux/files/home/.chatapp_skills/lib/output.py
```

并在执行 Python 脚本时注入:

```bash
PYTHONPATH=/data/data/com.termux/files/home/.chatapp_skills/lib:$PYTHONPATH python3 <script.py> ...
```

因此新脚本只需要:

```python
from output import emit, emit_error
```

### 2.5 执行脚本

最后组装命令:

```bash
mkdir -p '<termuxScriptDir>' &&
# 可选:同步脚本
# 可选:同步 lib/output.py
# 可选:同步 .env
[ -f '<TERMUX_ENV_FILE>' ] && set -a && . '<TERMUX_ENV_FILE>' && set +a; true &&
PYTHONPATH='<TERMUX_SKILLS_ROOT>/lib':$PYTHONPATH python3 '<termuxScriptPath>' <args>
```

通过 `TermuxExecutor.execute(...)` 调用 Termux RunCommandService。

---

## 3. Python 脚本的标准输出协议

### 3.1 成功输出

推荐脚本写法:

```python
from output import emit, emit_error

payload = {
    "city": "上海",
    "temperature": 18,
    "hourly": [...]
}
summary = "上海当前多云 18°C,未来 24 小时预报见产物文件"
emit(summary, payload)
```

`emit(summary, payload)` 会做两件事:

1. 将完整 `payload` 写入产物文件
2. 向 stdout 打印 `<output ...>` 协议标签

stdout 示例:

```xml
<output status="ok" truncate="false" total="3200B" path="files://scripts-output/script_weather_20260625_130000_123456.json" format="json">
上海当前多云 18°C,未来 24 小时预报见产物文件
</output>
```

### 3.2 失败输出

推荐脚本写法:

```python
emit_error("API 返回 429: rate limit")
sys.exit(1)
```

stdout 示例:

```xml
<output status="error" truncate="false" total="0B" error="API 返回 429: rate limit">
API 返回 429: rate limit
</output>
```

### 3.3 为什么不再直接 `print(json.dumps(...))`

旧模式把完整 JSON 直接塞入 stdout,再进入 LLM 上下文,会导致:

- JSON 很长,被 `sanitizeObservation` 头尾截断
- 旧历史中间 observation 超过 200 字符后被 `ContextCompressor` 占位
- JSON 里出现 `"error"` 字段时可能被误判为工具失败
- LLM 看不清完整内容,容易反复重试

新模式把完整数据外置为产物文件,stdout 只保留摘要 + 文件 path。

---

## 4. Termux 输出如何回到 Android

Termux RunCommandService 通过 PendingIntent 回调返回:

```text
stdout
stderr
exitCode
errmsg
```

`TermuxTool.formatOutcome(outcome)` 会合并 stdout/stderr:

- exitCode = 0 → 返回 stdout/stderr 合并文本
- exitCode != 0 → 返回 `错误: 退出码 X\n...`
- timeout → 返回 `错误: 执行超时...`

返回值类型是 `String`。

随后 `ToolExecutor.executeLocal(...)` 将这个字符串包装为:

```kotlin
ToolExecuteResult(
    text = resultString,
    isError = hasError,
    structured = emptyMap(),
    extra = emptyMap()
)
```

其中 `text` 是 LLM 可见的 observation 主通道。

---

## 5. `ObservationEnricher` 如何处理脚本结果

`ReactRunner` 收到工具结果后,先调用:

```kotlin
val enrichedResult = observationEnricher.enrich(
    toolName = dispatchResult.toolName,
    skillId = null,
    result = rawResult
)
```

`ObservationEnricher` 的处理规则:

| 输入 | 处理 |
|---|---|
| `result.isError == true` | 不富化,原样返回 |
| 空字符串 | 原样返回 |
| 已经是 `<output ...>` 协议标签 | 信任,原样返回 |
| 短文本(`< heavyMaxChars`) | 原样返回 |
| 长文本 / 旧 JSON 透传 | 写入 `filesDir/scripts-output/...` 并生成 `<output>` 标签 |

也就是说:

1. **新脚本**如果已经用 `emit()` 输出 `<output>` 标签,`ObservationEnricher` 不会二次处理。
2. **旧脚本**如果仍然直接输出很长 JSON,`ObservationEnricher` 会自动兜底,把它落盘并协议化。

### 5.1 产物文件路径

完整数据落盘到 Android 端:

```text
context.filesDir/scripts-output/script_{skillId}_{yyyyMMdd_HHmmss}_{nano}.json
```

`ObservationEnricher.writeArtifact()` 返回两种路径:

- `absolutePath`: UI 直接打开用
- `relativePath`: `<output path="files://...">` 给 LLM 看

示例:

```text
absolutePath = /data/data/com.example.chatapp/files/scripts-output/script_weather_20260625_130000_123456.json
relativePath = scripts-output/script_weather_20260625_130000_123456.json
```

### 5.2 `ToolExecuteResult` 的扩展字段

富化后会返回:

```kotlin
ToolExecuteResult(
    text = "<output ...>summary</output>",
    isStructured = true,
    outputArtifact = ToolArtifact.ScriptOutputArtifact(...)
)
```

其中:

- `text`: 进入 LLM 上下文
- `outputArtifact`: 给 UI 产物卡片使用

---

## 6. `sanitizeObservation` 如何避免破坏协议标签

`ReactRunner.sanitizeObservation(toolName, text)` 负责把工具输出转成最终 observation。

新规则:

```kotlin
if (ObservationUtils.isStructuredObservation(stripped)) {
    return stripped
}
```

也就是说,如果文本是完整 `<output ...>...</output>` 标签,直接保留,不做头尾截断。

非结构化自由文本仍走旧逻辑:

- 普通工具: `defaultMaxChars`
- 重工具: `heavyMaxChars`
- 超限后保留 head + tail,并加 `<observation truncated />`

---

## 7. 工具结果如何进入 ReAct 上下文

最终 observation 通过:

```kotlin
appendToolResponse(state, toolCall, sanitizedObservation)
```

追加到 `state.messages`:

```kotlin
APIMessage(
    role = "tool",
    content = sanitizedObservation,
    toolCallId = toolCall.id
)
```

这条 message 会在下一轮 LLM 调用中作为工具结果出现。

因此 LLM 下一轮看到的是:

```text
role=tool
content=<output status="ok" truncate="false" total="..." path="files://..." format="json">
摘要...
</output>
toolCallId=call_xxx
```

LLM 可以根据摘要继续推理;如果需要完整数据,可以调用 `readFile` 读取 path 对应文件。

**`readFile` 支持 `files://` 协议路径** —— 直接把 `<output path="files://...">` 标签里的 path
原样传给 readFile 即可,`FileTool.resolveLocalFile()` 会把它解析为 `File(filesDir, <relative>)`,
并沿用现有 filesRoot 白名单校验。无需 LLM 拼绝对路径。

---

## 8. 工具结果如何进入历史记录与压缩器

同时,`ReactRunner` 会构造 `ToolCallRecord`:

```kotlin
ToolCallRecord(
    toolCallId = toolCall.id,
    toolName = dispatchResult.toolName,
    observation = sanitizedObservation,
    partialOutputs = rawResult.structured,
    artifact = enrichedResult.outputArtifact
)
```

它会进入:

```kotlin
state.toolCallHistory
```

这个历史用于:

- 失败检测
- 终止检测
- ContextCompressor 压缩历史工具调用
- 后续 UI / artifact 追踪

---

## 9. `ContextCompressor` 如何处理协议化 observation

旧逻辑中,中间历史里的长 observation 超过 200 字符会被替换为:

```text
[旧工具输出已清除以节省上下文空间]
```

新逻辑增加了结构化豁免:

```kotlin
!ObservationUtils.isStructuredObservation(record.observation)
```

因此 `<output ...>` 标签不会被阶段 1 直接占位清除。

这样可以保留:

- `status`
- `truncate`
- `path`
- `format`
- 摘要文本

避免 LLM 后续丢失完整数据入口。

---

## 10. Artifact 如何进入聊天界面

富化后的 `ToolExecuteResult.outputArtifact` 会被传给:

```kotlin
toolInterceptorChain.interceptAll(..., result = enrichedResult)
```

`ScriptOutputInterceptor` 检测到:

```kotlin
result.outputArtifact is ToolArtifact.ScriptOutputArtifact
```

就发布到:

```kotlin
ToolArtifactBus
```

`ChatViewModel.observeToolArtifacts()` 收到后,将它转换为 `FileArtifact`,复用已有文件卡片渲染路径:

```kotlin
handleFileArtifact(
    ToolArtifact.FileArtifact(
        filePath = artifact.artifactPath, // absolute path
        fileName = artifact.fileName,
        fileType = artifact.format,
        fileSize = artifact.sizeBytes,
        skillId = artifact.skillId
    )
)
```

因此聊天界面会出现一个可点击文件卡片。

注意:

- UI 打开文件使用 `absolutePath`
- LLM 看到的是 `files://relativePath`

这是故意分离的:

| 用途 | 路径类型 | 消费方 |
|---|---|---|
| UI 点击预览 | Android 绝对路径 | `FileMessageViewHolder` / `MessageActionHandler` |
| LLM 上下文描述 | `files://scripts-output/...` 相对路径 | `FileTool.readFile`(`resolveLocalFile` 解析回绝对路径) |

---

## 11. 产物清理

`ArtifactJanitor` 在启动时清理:

```text
filesDir/scripts-output/
```

策略:

1. 默认保留 7 天
2. `artifactRetentionDays = 0` 表示永久保留
3. 单 skill 最多保留最近 50 个产物(超出按 mtime 删旧)

> 历史说明:曾有"超过 `artifactMaxBytes` 的单产物会被删除"策略,实际只在清理阶段按 size 删除,
> 跟"是否落盘"无关,且会破坏"大文件落盘 → LLM 按需 readFile"链路(LLM 还没来得及读就被清掉)。
> 已移除该规则,大文件落盘是按需读链路的关键一环,统一由 TTL 兜底。

---

## 12. 标准脚本模板

新脚本应写成:

```python
#!/usr/bin/env python3
import argparse
import sys
from output import emit, emit_error


def main():
    parser = argparse.ArgumentParser(description="示例脚本")
    parser.add_argument("query", help="查询内容")
    args = parser.parse_args()

    try:
        payload = {
            "query": args.query,
            "result": "..."
        }
        summary = f"查询 {args.query} 完成"
        emit(summary, payload)
    except Exception as e:
        emit_error(f"执行失败: {e}")
        sys.exit(1)


if __name__ == "__main__":
    main()
```

禁止:

```python
sys.path.insert(...)
print(json.dumps(...))
```

---

## 13. 关键设计原则

### 13.1 工具结果与长数据分离

LLM 不直接吃完整 JSON,只吃:

```xml
<output ...>摘要</output>
```

完整 JSON 落盘。

### 13.2 协议化文本不截断

`<output>` 标签是上下文契约,不参与普通 head/tail 截断。

### 13.3 旧脚本兼容

旧脚本直接输出长文本/JSON 时,`ObservationEnricher` 会自动兜底协议化。

### 13.4 UI 与 LLM 路径分离

- UI 用绝对路径(直接 `File()` 打开)
- LLM 用 `files://` 相对路径(`FileTool.readFile` 入口处的 `resolveLocalFile()` 解析回 `File(filesDir, <relative>)`,沿用现有 filesRoot 白名单)

### 13.5 执行器提供基础设施

脚本作者只关注业务逻辑,不需要知道 Termux 目录结构,不需要手写 `PYTHONPATH` 或 `sys.path.insert`。

---

## 14. 排障检查点

### 14.1 `No module named output`

检查 APK 是否包含:

```text
assets/skills/lib/output.py
```

检查 log 是否有:

```text
TermuxTool D syncSharedLibs: 推到 /data/data/com.termux/files/home/.chatapp_skills/lib/output.py
```

检查 Python 执行命令是否包含:

```text
PYTHONPATH=/data/data/com.termux/files/home/.chatapp_skills/lib:$PYTHONPATH
```

### 14.2 聊天界面文件卡片点击不存在

确认 `ScriptOutputArtifact.artifactPath` 是 Android 绝对路径:

```text
/data/data/com.example.chatapp/files/scripts-output/...
```

不要把 `files://scripts-output/...` 直接给 UI 打开。

### 14.3 LLM 反复重试

检查 tool observation 是否是完整 `<output>` 标签:

```xml
<output status="ok" ... path="files://...">
...
</output>
```

如果仍然是大段 JSON,说明脚本未使用 `emit()` 或 enricher 没触发。

### 14.4 LLM 用 readFile 读不到产物

如果 LLM 调 `readFile(files://scripts-output/script_xxx.json)` 报"files:// 路径非法":

- 检查 `path` 是否含 `..`(会被 `resolveLocalFile` 拒绝)
- 检查 `path` 是否以 `/` 开头(被拒绝,防止越界)
- 确认文件确实落盘在 `filesDir/scripts-output/` 下(检查 ArtifactJanitor 清理策略)
