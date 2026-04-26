# DialogueOrchestrator 架构设计

## 问题背景

原有的 `ResponseGenerator` 承担了过多职责，导致模块间耦合严重：

```
ResponseGenerator (上帝对象)
├── EmotionContextBuilder
├── UserEmotionState / BotEmotionState
├── IntentResult / IntentType
├── ConversationContext
├── BotRole / Personality
├── PersonalityPromptBuilder
├── MCPManager
├── AndroidToolCenter
├── DoubaoImageService
└── ChatLogger
```

模块间直接调用形成网状依赖：
- `IntentLLMRecognizer` → 直接用 `MCPManager` 获取工具列表
- `ContextManager.rememberWithKG()` → 直接判断 `IntentType`
- `ResponseGenerator` → 直接组装所有模块上下文

## 解决方案：DialogueOrchestrator

引入清晰的**顶层协调层**，各模块只做自己的事，通过 `PipelineContext` 传递数据。

### 架构图

```
                    ┌─────────────────────────────────────────┐
                    │         DialogueOrchestrator             │
                    │  (顶层协调器，对外唯一入口)               │
                    └──────────────────┬──────────────────────┘
                                       │
                                       ▼
                    ┌─────────────────────────────────────────┐
                    │           DialoguePipeline              │
                    │  (定义标准处理流程)                      │
                    └──────────────────┬──────────────────────┘
                                       │
         ┌─────────────┬───────────────┼───────────────┬─────────────┐
         ▼             ▼               ▼               ▼             ▼
   ┌──────────┐ ┌──────────┐ ┌──────────────┐ ┌─────────────┐ ┌──────────────┐
   │Preprocess│→│  Intent  │→│    Emotion    │→│   Context    │→│   Response   │
   │ (预处理) │ │ (意图识别)│ │   (情感分析)  │ │   (上下文)   │ │   (响应生成) │
   └──────────┘ └──────────┘ └──────────────┘ └─────────────┘ └──────────────┘
         │             │               │               │             │
         ▼             ▼               ▼               ▼             ▼
   输入清洗/     IntentRecognizer  EmotionAnalyzer  ContextManager  ResponseGenerator
   ASR处理/                                                        (已简化)
   分句/纠错      只返回 IntentResult  只返回 EmotionResult  只返回 Context  只负责生成
```

### PipelineContext 数据流

```
PipelineContext (不可变，每次阶段处理返回新副本)
├── sessionId / userId / userName / botName
├── rawInput (原始输入)
├── imageData (可选图片)
├── intent: IntentResult?      // 意图识别阶段填充
├── emotionResult: EmotionResult?  // 情感分析阶段填充
├── userEmotion: UserEmotionState?  // 情感分析阶段填充
├── botEmotion: BotEmotionState?    // 情感分析阶段填充
├── context: ConversationContext?   // 上下文检索阶段填充
├── memoryFragments: List<MemoryFragment>  // 上下文检索阶段填充
├── tools: List<ToolDefinition>  // 由 Orchestrator 注入
└── metadata: PipelineMetadata  // 各阶段更新耗时
```

### 阶段职责

| 阶段 | 处理器 | 职责 | 输出 |
|------|--------|------|------|
| 预处理 | `PreprocessStageHandler` | 输入清洗、ASR处理、分句、纠错 | 清洗后的文本 |
| 意图识别 | `IntentRecognitionStageHandler` | 调用 IntentRecognizer | IntentResult |
| 情感分析 | `EmotionAnalysisStageHandler` | 调用 EmotionAnalyzer | EmotionResult, UserEmotionState |
| 上下文检索 | `ContextRetrievalStageHandler` | 获取对话上下文、检索记忆 | ConversationContext, MemoryFragments |
| 响应生成 | `ResponseGenerationStageHandler` | 组装请求、调用 ResponseGenerator | Response |

### 使用示例

```kotlin
// 之前：直接调用 ResponseGenerator（耦合所有模块）
val response = responseGenerator.generate(GenerationRequest(
    intent = intentRecognizer.recognize(input),
    context = contextManager.getContext(sessionId),
    role = roleManager.getActiveRole(),
    emotionAnalyzer.analyze(input),
    // ... 更多依赖
))

// 现在：只需调用 Orchestrator
val orchestrator = DialogueOrchestrator(...)
val result = orchestrator.process(
    sessionId = "session_123",
    userId = "user_456",
    rawInput = "今天天气怎么样？"
)

when (result) {
    is DialogueResult.Success -> {
        showResponse(result.response)
        log("Total time: ${result.metadata.totalTimeMs}ms")
    }
    is DialogueResult.Error -> {
        showError(result.message)
        log("Failed at stage: ${result.stage}")
    }
}
```

## 依赖方向（箭头指向依赖方）

```
Orchestrator ──→ Pipeline ──→ 各 StageHandler
                              │
                              ├──→ IntentRecognizer (独立)
                              ├──→ EmotionAnalyzer (独立)
                              ├──→ ContextManager (独立)
                              └──→ ResponseGenerator (独立)
```

所有 Handler 只依赖 `PipelineContext`，不直接依赖其他 Handler 或具体实现。

## 演进路径

### Phase 1: 引入 Orchestrator（当前）
- 创建 `DialogueOrchestrator` 和 `DialoguePipeline`
- 各 Handler 作为独立阶段
- 逐步迁移现有逻辑

### Phase 2: 简化 ResponseGenerator
- ResponseGenerator 只负责 LLM 调用和工具执行
- Prompt 组装委托给专门的 `PromptBuilder`
- 移除对 Emotion、Intent 等的直接依赖

### Phase 3: 插件化阶段
- 阶段可配置、可插拔
- 支持按需跳过某些阶段（如不需要情感分析时）
- 支持自定义阶段

## 扩展点

1. **自定义阶段**: 实现 `PipelineStageHandler` 接口
2. **阶段拦截器**: 在阶段前后添加日志、监控
3. **条件执行**: 根据配置跳过某些阶段
4. **并行执行**: 独立的阶段可以并行处理（如 ContextRetrieval 和 EmotionAnalysis）
