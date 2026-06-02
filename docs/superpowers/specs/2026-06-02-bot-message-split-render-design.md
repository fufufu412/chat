# Bot 消息分句与 Markdown 渲染层重构设计

**日期**: 2026-06-02
**状态**: 已确认
**范围**: 分句层 + 渲染层模块化

---

## 1. 问题背景

当前 `ReActChatCoordinator.processBotResponse` 中，分句逻辑与 markdown 渲染逻辑分散在多处，职责不清：

- **分句层**：`SentenceSplitter.split()` 仅识别中文标点边界，对 markdown 块结构（fenced code、块级公式、列表、标题）无感知，导致代码块/公式被切断，渲染后格式破碎
- **消息构造**：分句后每句构造 `ChatUiMessage` 的逻辑内联在 coordinator 中，包含 timestamp 推进、logMessageId 共享、intent 透传等细节
- **渲染层**：`MarkdownRenderer.setMarkdown()` 承担清理换行、LaTeX 预处理、Markwon 渲染三步，全部耦合在一个函数内，无法独立测试

---

## 2. 设计目标

1. **保护 markdown 块完整性**：fenced code、块级公式、列表项、标题行作为原子单位不被切分
2. **分句策略可扩展**：为后续支持英文/中英混排预留接口
3. **渲染层可单测**：三步处理拆为纯函数，脱离 Android Context
4. **最小改动原则**：ViewHolder 层零改动，公开 API 签名不变

---

## 3. 架构总览

```
ReActChatCoordinator.processBotResponse(text)
        │
        ▼
BotMessageBuilder.buildSentences(text, ctx)  ◄── 注入 SentenceSplitStrategy
        │
        ├── MarkdownAwareSplitStrategy.split(text)  ◄── 默认策略
        │     ├── 1) 提取 md 原子块（fenced code / 块级公式 / 列表项 / 标题行）
        │     │     → 每个原子块作为一个不可切分单位
        │     ├── 2) 剩余纯文本按标点 + 配对符号分句
        │     ├── 3) 超长原子块（> N 字符）按代码行 / 公式段落二次拆
        │     └── 4) 按出现顺序还原
        │
        └── 为每个 unit 构造 ChatUiMessage
              (共享 logMessageId / timestamp 顺序递增 / intent 透传)

BotMessageViewHolder.bind(message)
        │
        ▼
MarkdownRenderer.setMarkdown(textView, content)
        │
        ├── normalizeNewlines(content)            [纯函数]
        ├── upgradeInlineLatex(content)          [纯函数]
        └── markwon.setMarkdown(textView, ...)   [全局复用 Markwon]
```

**关键边界**：
- `SentenceSplitStrategy` 与 `MarkdownPreprocessor` 共享"md 原子块识别"正则常量
- `BotMessageBuilder` 是 coordinator 唯一接触的新类型
- `MarkdownRenderer` 公开签名不变，ViewHolder 端零改动

---

## 4. 分句层设计

### 4.1 接口定义

```kotlin
// core/chat/split/SentenceSplitStrategy.kt
fun interface SentenceSplitStrategy {
    /** 将文本拆分为分句单元（每个单元 = 一个气泡的渲染内容） */
    fun split(text: String): List<SentenceUnit>
}

sealed class SentenceUnit {
    data class Text(val content: String) : SentenceUnit()
    data class MarkdownBlock(val content: String, val kind: BlockKind) : SentenceUnit()
    enum class BlockKind { FENCED_CODE, BLOCK_LATEX, HEADING, LIST_ITEM, BLOCKQUOTE, TABLE }
}
```

### 4.2 默认实现 MarkdownAwareSplitStrategy

**处理流程**：

1. **占位阶段**：用 sentinel 把所有 md 原子块整段抽出（不切分），其余部分送入标点切句
   - fenced code ` ```...``` `（含跨行）
   - 块级公式 `$$...$$`（含跨行）
   - 标题行（`^#{1,6} ` 起到下一个空行/标题）
   - 列表项（`^(\s*)([-*+]|\d+\.)\s` 起的行块，到下一个空行）
   - 引用块 / 表格块 同理

2. **标点切句阶段**：仅对占位剥离后的纯文本调用现有 `SentenceSplitter` 逻辑（中文标点 + 配对符号 + 省略号），原样复用

3. **重组阶段**：按出现顺序把占位回填到 `List<SentenceUnit>`

4. **超长保护**：单个 `MarkdownBlock` > `MAX_ATOMIC_CHARS`（默认 2000）时按行/段二次拆为多个同 kind 块

### 4.3 与现有代码的关系

- `SentenceSplitter` 不删除，作为内部标点切句器继续使用
- 公开 API 加 `@Deprecated("Use SentenceSplitStrategy")` 引导新调用方

### 4.4 单元测试用例

| 用例 | 预期结果 |
|------|---------|
| 普通中文多句 | 切为 N 个 `Text` |
| 含 ```代码块（跨多个标点）``` | 整块作为 1 个 `MarkdownBlock(FENCED_CODE)` |
| 块级 `$$公式$$` 跨句 | 整块 1 个 `MarkdownBlock(BLOCK_LATEX)` |
| 列表项含句号 | 整个列表项作为 1 个 `MarkdownBlock(LIST_ITEM)` |
| 代码块内含中英标点 | 内部不被切 |
| 超长代码块（>2000 字符） | 拆为 N 个同 kind 块，按行边界 |
| 顺序保持：句子A + 代码块 + 句子B | `[Text(A), MarkdownBlock, Text(B)]` |

---

## 5. 消息构造层设计

### 5.1 BotMessageBuilder

```kotlin
// core/chat/BotMessageBuilder.kt
class BotMessageBuilder(
    private val splitStrategy: SentenceSplitStrategy =
        MarkdownAwareSplitStrategy(),
) {
    data class Context(
        val messageId: String,          // 共享 logMessageId
        val sessionId: String,
        val baseTimestamp: Long,
        val startIndex: Int,            // MCP App 消息之后开始计数
        val intent: String?,
    )

    fun buildSentences(text: String, ctx: Context): List<ChatUiMessage> {
        val units = splitStrategy.split(text)
        return units.mapIndexed { index, unit ->
            ChatUiMessage(
                id = if (index == 0 && ctx.startIndex == 0) ctx.messageId
                     else UUID.randomUUID().toString(),
                sender = Sender.BOT,
                type = "TEXT",
                content = unit.content,
                timestamp = ctx.baseTimestamp + ctx.startIndex + index,
                intent = ctx.intent,
                logMessageId = ctx.messageId,
            )
        }
    }
}
```

### 5.2 Coordinator 改动

原 ~50 行内联逻辑替换为：

```kotlin
if (response.text.isNotBlank()) {
    val textStartIndex = mcpAppMessages.size
    val newSentences = botMessageBuilder.buildSentences(
        text = response.text,
        ctx = BotMessageBuilder.Context(
            messageId = messageId,
            sessionId = sessionId,
            baseTimestamp = baseTimestamp,
            startIndex = textStartIndex,
            intent = response.metadata.intent,
        ),
    )
    Log.d(TAG, "Split response into ${newSentences.size} sentence units")
    messages.addAll(newSentences)

    if (sessionId.isNotEmpty() && newSentences.isNotEmpty()) {
        val fullContent = newSentences.joinToString("") { it.content }
        // ... vision metadata + remember + postprocess 不变
    }
}
```

### 5.3 注入方式

`ChatOrchestrator` 构造时 `BotMessageBuilder` 作为默认字段，与现有 strategy 注入方式一致。Hilt 模块无需新增绑定。

---

## 6. 渲染层设计

### 6.1 MarkdownPreprocessor（新文件）

```kotlin
// ui/chat/adapter/MarkdownPreprocessor.kt
internal object MarkdownPreprocessor {

    /** 步骤 1：清理意外换行（围栏代码块占位保护 → 清空空白行 → 折叠空行 → trim） */
    fun normalizeNewlines(input: String): String = ...

    /** 步骤 2：行内 $..$ 升级为 $$..$$（块级 $$..$$ 占位保护 → 转换 → 回填） */
    fun upgradeInlineLatex(input: String): String = ...

    /**
     * 提取围栏代码块区间（供分句层复用 md 原子块识别）
     * 返回占位符列表 + 掩码文本
     */
    fun extractFencedCodeBlocks(input: String): ExtractedBlocks = ...

    data class ExtractedBlocks(val placeholders: List<String>, val masked: String)
}
```

### 6.2 共享正则常量

`FENCED_CODE`、`BLOCK_LATEX`、`INLINE_LATEX` 三个正则从 `MarkdownRenderer` 移到 `MarkdownPreprocessor` 顶层 `internal val`，同时供 `MarkdownAwareSplitStrategy` 复用。

### 6.3 MarkdownRenderer 改写

```kotlin
object MarkdownRenderer {

    fun setMarkdown(textView: TextView, raw: String) {
        val markwon = forContext(textView.context)
        val prepared = MarkdownPreprocessor.upgradeInlineLatex(
            MarkdownPreprocessor.normalizeNewlines(raw)
        )
        markwon.setMarkdown(textView, prepared)
    }

    // forContext / build 保持不变
}
```

### 6.4 单元测试用例

| 函数 | 用例 |
|------|------|
| `normalizeNewlines` | 多余空行折叠、纯空白行清空、首尾 trim、围栏代码块内空行/缩进原样保留 |
| `upgradeInlineLatex` | `$x$` → `$$x$$`、已成对 `$$x$$` 不重复包裹、块级占位保护、跨行 `$x\ny$` 不识别 |
| `extractFencedCodeBlocks` | 多个代码块按顺序提取、掩码文本可回填 |

---

## 7. 迁移步骤

| 步骤 | 内容 | 验证 |
|------|------|------|
| 1 | 新增 `MarkdownPreprocessor`，把三步函数抽为 `internal` 纯函数 | 编译通过 |
| 2 | 共享正则外提到 `MarkdownPreprocessor` 顶层 | 编译通过 |
| 3 | 新增 `SentenceSplitStrategy` 接口 + `MarkdownAwareSplitStrategy` 实现，`SentenceSplitter` 标 `@Deprecated` | 新单测通过 |
| 4 | 新增 `BotMessageBuilder`，注入 `ChatOrchestrator` | 编译通过 |
| 5 | 替换 coordinator 调用点 | 全量构建 + 测试通过 |

每步独立可编译、可回滚。

---

## 8. 风险与对策

| 风险 | 缓解 |
|------|------|
| 标点切句行为偏移 | 步骤 3 只对剥离后纯文本调 `SentenceSplitter`，原行为 1:1 保留 |
| 围栏代码块识别与分句/渲染不一致 | 两层共享同一组正则常量 |
| `SentenceSplitter` 删除的兼容担忧 | 显式不删，标 `@Deprecated` |
| 超长原子块拆分边界误判 | 默认阈值 2000 字符，按行拆最稳 |

---

## 9. 不做的事

- 不接 LLM 流式输出（接口留口子，不实现）
- 不引入英文分句策略（接口支持，实现延后）
- 不动 `BotMessageViewHolder` 任何代码
- 不动 TTS / 引用 / 日志关联逻辑
- 不重构 `ChatUiMessage` 数据类
- 不引入新依赖

---

## 10. 验收标准

1. `MarkdownRenderer.setMarkdown` 公开签名不变 → ViewHolder 端零改动编译通过
2. 给定固定 LLM 回复文本，分句产生的 `List<ChatUiMessage>` 与重构前逐字段相等（id/timestamp 之外）
3. 三组新单测全部通过
4. 现有中文标点切句相关测试继续通过
5. 一个含 ```代码块 + 句子 + 公式 + 句子``` 的 fixture 串，分句结果顺序与人工拆分一致
