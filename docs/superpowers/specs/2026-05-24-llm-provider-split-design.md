# LLM Provider 文件拆分设计

## 问题

`LLMConnector.kt` 单文件 1133 行，包含接口、6 个 Provider 实现、工厂类、以及约 20 个 Doubao 专属数据类。违反单一职责原则，新增或修改 Provider 时影响面过大。

## 目标

1. 每个 Provider 独立文件，互不干扰
2. 消除 OpenAI 兼容 Provider 之间的重复代码
3. 保持 `LLMConnector` 接口不变，外部消费方零修改
4. 为未来各 Provider 差异化扩展留出空间

## 设计方案：按 Provider 拆文件 + OpenAI 兼容基类

### 目标目录结构

```
infra/llm/
  LLMConnector.kt              # 接口 + 公共数据类
  LLMProviderFactory.kt        # 工厂类
  DefaultLLMConnector.kt       # 基础 HTTP 调用实现
  OpenAICompatibleProvider.kt  # 抽象基类
  OpenAIProvider.kt            # OpenAI (继承基类)
  QwenProvider.kt              # Qwen (继承基类)
  DeepSeekProvider.kt          # DeepSeek (继承基类)
  LocalProvider.kt             # Local (继承基类)
  DoubaoProvider.kt            # Doubao (独立实现) + Doubao 专属数据类
  AnthropicProvider.kt         # Anthropic (独立实现)
```

### 各文件内容

#### 1. `LLMConnector.kt` — 接口与公共数据类

保留内容：
- `LLMConnector` 接口（含 `complete`, `streamComplete`, `completeWithToolResults`, `completeWithImage`）
- `ChatCompletionRequest` 数据类
- `ToolResult` 数据类
- `ProviderInfo` 数据类

移除：所有 Provider 类、工厂类、DefaultLLMConnector、Doubao 数据类

#### 2. `DefaultLLMConnector.kt` — 基础 HTTP 实现

从原文件中提取 `DefaultLLMConnector` 类。提供基础的 OpenAI 兼容 HTTP 请求/响应处理，被 `OpenAICompatibleProvider` 复用。

#### 3. `OpenAICompatibleProvider.kt` — 抽象基类

```kotlin
abstract class OpenAICompatibleProvider(
    protected val config: ModelConfig
) : LLMConnector {
    protected open val endpointPath: String = "/chat/completions"
    protected val baseUrl: String get() = config.baseUrl.trimEnd('/') + endpointPath
    protected val connector = DefaultLLMConnector(Gson())

    override suspend fun complete(request: ChatCompletionRequest): Result<ChatCompletionResponse> {
        val extRequest = request.copy(apiKey = config.apiKey ?: "", url = baseUrl)
        return connector.complete(extRequest)
    }

    override suspend fun streamComplete(
        request: ChatCompletionRequest,
        callback: (String) -> Unit
    ): Result<Unit> {
        val extRequest = request.copy(apiKey = config.apiKey ?: "", url = baseUrl, stream = true)
        return connector.streamComplete(extRequest, callback)
    }
}
```

设计要点：
- `endpointPath` 可被子类 override，支持不同 API 路径
- `config` 对子类可见（protected），方便未来差异化

#### 4. OpenAI 兼容 Provider（各一个文件）

```kotlin
// OpenAIProvider.kt
class OpenAIProvider(config: ModelConfig) : OpenAICompatibleProvider(config)

// QwenProvider.kt
class QwenProvider(config: ModelConfig) : OpenAICompatibleProvider(config)

// DeepSeekProvider.kt
class DeepSeekProvider(config: ModelConfig) : OpenAICompatibleProvider(config)

// LocalProvider.kt
class LocalProvider(config: ModelConfig) : OpenAICompatibleProvider(config)
```

目前只需继承基类。未来差异化时在各自文件中 override 对应方法即可。

#### 5. `DoubaoProvider.kt` — 独立实现

直接实现 `LLMConnector` 接口，保持现有全部逻辑不变：
- `complete()` — 使用 /responses 端点 + Doubao 格式
- `streamComplete()` — SSE 流式
- `completeWithToolResults()` — 工具调用二次请求
- `completeWithImage()` — 图片分析

所有 Doubao 专属数据类放在同一个文件中（它们只被 DoubaoProvider 使用）：
- `DoubaoRequest`, `DoubaoToolResultRequest`, `DoubaoToolResultInput`
- `DoubaoTool`, `DoubaoParameters`, `DoubaoProperty`
- `DoubaoInput`, `DoubaoContent`
- `DoubaoResponse`, `DoubaoOutput`, `DoubaoOutputContent`, `DoubaoSummaryContent`, `DoubaoUsage`
- `DoubaoFileResponse`, `DoubaoPreprocessConfigs`, `DoubaoVideoConfig`

#### 6. `AnthropicProvider.kt` — 独立实现

直接实现 `LLMConnector` 接口，保持现有 placeholder 逻辑（返回 NotImplemented）。

#### 7. `LLMProviderFactory.kt` — 工厂类

从原文件中提取 `LLMProviderFactory` 对象，包含：
- `create()` 方法 — 根据 provider 名称创建对应 Provider
- `supportedProviders()` 方法 — 返回 ProviderInfo 列表

### 外部影响

所有消费方通过 `LLMConnector` 接口交互，import 路径（`com.example.chat.infra.llm.*`）不变。以下 12 个文件**无需任何修改**：
- `ToolExecutionHandler.kt`
- `IntentLLMRecognizer.kt`
- `AgentLLMCaller.kt`
- `AppModule.kt`
- `AIAgentItineraryGenerator.kt`
- `ItineraryParser.kt`
- `ModelConfigHelper.kt`
- `ImageGenerateStrategy.kt`
- `EmotionAnalyzer.kt`
- `ImagePromptEnhancer.kt`
- `ChatStrategy.kt`

### 实现步骤

1. 创建 `DefaultLLMConnector.kt`，提取 `DefaultLLMConnector` 类
2. 创建 `OpenAICompatibleProvider.kt`，编写抽象基类
3. 创建 `OpenAIProvider.kt` / `QwenProvider.kt` / `DeepSeekProvider.kt` / `LocalProvider.kt`，改为继承基类
4. 创建 `DoubaoProvider.kt`，移入 DoubaoProvider + 所有 Doubao 数据类
5. 创建 `AnthropicProvider.kt`，移入 AnthropicProvider
6. 创建 `LLMProviderFactory.kt`，移入工厂类
7. 清理 `LLMConnector.kt`，只保留接口和公共数据类
8. 编译验证，确保所有引用正常
