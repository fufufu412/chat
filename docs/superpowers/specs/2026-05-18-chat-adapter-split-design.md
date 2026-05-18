# ChatMessageAdapter 上帝类拆分设计

## 背景

`ChatMessageAdapter.kt` 约 1849 行，包含 7 个内部 ViewHolder 类、1 个内部 Adapter、多个工具函数。这是一个典型的上帝类，职责过多，维护困难。

## 目标

将 ChatMessageAdapter 拆分为独立文件，每个文件职责单一，所有交互逻辑不变。

## 拆分方案

### 新文件结构（同一 `adapter` 包，扁平结构）

| 文件 | 内容 | 预估行数 |
|------|------|----------|
| `ChatMessageAdapter.kt` | 仅保留 Adapter 协调逻辑（构造、submitList、getItemViewType、onCreateViewHolder、onBindViewHolder、onViewRecycled、shouldShowTimestamp） | ~200 |
| `UserMessageViewHolder.kt` | UserMessageViewHolder + UserImageAdapter | ~200 |
| `BotMessageViewHolder.kt` | BotMessageViewHolder（含 downloadAndLoadImage） | ~230 |
| `TypingMessageViewHolder.kt` | TypingMessageViewHolder | ~20 |
| `ImageGenLoadingViewHolder.kt` | ImageGenLoadingViewHolder | ~20 |
| `VoiceCallMessageViewHolder.kt` | VoiceCallMessageViewHolder | ~140 |
| `VoiceMessageViewHolder.kt` | VoiceMessageViewHolder | ~250 |
| `MCPAppMessageViewHolder.kt` | MCPAppMessageViewHolder | ~660 |
| `ViewHolderUtils.kt` | formatTimestampStatic、findActivity、DiffCallback、Payload 常量 | ~80 |

### 关键设计决策

1. **DiffCallback** → 移到 `ViewHolderUtils.kt` 作为顶层类
2. **formatTimestampStatic** → 移到 `ViewHolderUtils.kt` 作为顶层函数
3. **findActivity** → 移到 `ViewHolderUtils.kt` 作为顶层扩展函数
4. **UserImageAdapter** → 随 UserMessageViewHolder 移到同一文件
5. **Payload 常量**（PAYLOAD_CACHE_EXPIRED、PAYLOAD_CACHE_REFRESHED）→ 移到 `ViewHolderUtils.kt`
6. **shouldShowTimestamp** → 保留在 ChatMessageAdapter 中（Adapter 级别逻辑）
7. **splitUserMessages** → 保留在 ChatMessageAdapter 中（Adapter 级别逻辑）

### 交互逻辑不变保证

- 所有回调接口签名不变
- ViewHolder 的 bind/unbind/destroy 方法签名不变
- ChatActivity 中对 Adapter 的调用方式不变
- 仅 `VoiceMessageViewHolder.hideCurrentTextOverlay()` 的导入路径变化（从 `ChatMessageAdapter.VoiceMessageViewHolder` 变为直接导入 `VoiceMessageViewHolder`）

### 不做的事

- 不重构任何已有逻辑
- 不改变命名
- 不提取共享基类
- 不修改布局文件

## 验证标准

- 编译通过，无错误
- 所有消息类型（TEXT、IMAGE、EMOJI、VOICE_CALL、TTS_AUDIO、MCP_APP、TYPING、IMAGE_GEN_LOADING）正常显示
- 所有交互（点击图片、双击头像、长按引用、播放语音、MCP App WebView）正常工作
- ChatActivity 中对 VoiceMessageViewHolder.hideCurrentTextOverlay() 的调用正常